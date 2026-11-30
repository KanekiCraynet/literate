package com.literate.novel.data

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object ProfileMusicPlayer {
    private var webView: WebView? = null
    private var mediaPlayer: MediaPlayer? = null
    private var playbackJob: Job? = null
    private var timerJob: Job? = null
    private var currentSupportsFullSeek: Boolean = false
    private var currentTrack: ProfileMusicTrack? = null
    private var loadedWebVideoId: String? = null
    private var currentErrorCallback: (String) -> Unit = {}
    private var usingWebView: Boolean = false
    private var pendingStartSec: Int = 0

    /**
     * True while a WebView should exist. The host composable ([ProfileMusicPlayerHost])
     * only creates the WebView while this is true. The WebView is created lazily
     * on demand (when the MediaPlayer path cannot play a track) and destroyed on
     * stop — it must never be created eagerly: its native init
     * (WebViewChromiumFactoryProvider.<init>) aborted the process once with
     * SIGABRT 'Unknown descriptor: e' on Galaxy A10s, and a native abort
     * cannot be caught in Kotlin.
     */
    var webViewRequested by mutableStateOf(false)
        private set
    private var pendingWebViewAction: ((WebView) -> Unit)? = null

    /**
     * Run [onReady] with a WebView, creating it on demand if needed.
     * If no WebView exists yet, the host composable is asked to create one
     * and [onReady] runs from [attachWebView] once it is ready.
     */
    fun requestWebView(onReady: (WebView) -> Unit) {
        val wv = webView
        if (wv != null) {
            onReady(wv)
            return
        }
        pendingWebViewAction = onReady
        webViewRequested = true
    }

    /** Destroy the WebView (if any) and drop any pending creation request. */
    private fun destroyWebView() {
        pendingWebViewAction = null
        webViewRequested = false
        loadedWebVideoId = null
        val wv = webView ?: return
        webView = null
        try {
            wv.stopLoading()
            wv.removeJavascriptInterface("AndroidBridge")
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.loadUrl("about:blank")
            wv.onPause()
            wv.destroy()
        } catch (_: Exception) {
        }
    }
    @Volatile
    private var isProfileActive: Boolean = false
    private val scope = CoroutineScope(Dispatchers.Main)

    fun setProfileActive(active: Boolean) {
        isProfileActive = active
        if (!active) {
            stop()
        } else {
            try { webView?.onResume() } catch (_: Exception) {}
        }
    }

    var currentVideoId by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isAudioOutputting by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var progressFraction by mutableFloatStateOf(0f)
        private set
    var currentPositionSeconds by mutableFloatStateOf(0f)
        private set
    var actualDurationSeconds by mutableIntStateOf(0)
        private set

    @SuppressLint("SetJavaScriptEnabled")
    fun attachWebView(wv: WebView) {
        if (webView === wv) return
        webView = wv
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.allowFileAccess = false
        wv.settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        wv.settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        wv.settings.allowUniversalAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        wv.settings.setGeolocationEnabled(false)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            wv.settings.safeBrowsingEnabled = true
        }
        wv.settings.mediaPlaybackRequiresUserGesture = false
        wv.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        wv.settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        wv.webChromeClient = WebChromeClient()
        wv.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun onPlaying(actualSec: Double, durationSec: Double) {
                    Log.d("ProfileMusic", "YT WebView onPlaying actualSec=$actualSec duration=$durationSec")
                    scope.launch {
                        if (!isProfileActive) {
                            stop()
                            return@launch
                        }
                        if (usingWebView && currentVideoId != null) {
                            if (durationSec > 10.0) {
                                actualDurationSeconds = durationSec.toInt()
                            }
                            isLoading = false
                            isPlaying = true
                            start30sTimer(actualSec.toFloat())
                        }
                    }
                }

                @JavascriptInterface
                fun onEnded() {
                    scope.launch {
                        if (usingWebView) stop()
                    }
                }
            },
            "AndroidBridge"
        )
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest?): Boolean {
                val uri = request?.url ?: return true
                val host = uri.host?.lowercase() ?: return true
                val allowed = uri.scheme == "https" && (
                    host == "youtube.com" || host.endsWith(".youtube.com") ||
                        host == "youtu.be" || host.endsWith(".googlevideo.com") || host.endsWith(".ytimg.com")
                    )
                return !allowed
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url == null || url == "about:blank") return
                if (usingWebView) {
                    injectPlayAndSeekJs(view, pendingStartSec)
                }
            }
        }
        // A play request may be waiting for this WebView (see requestWebView).
        pendingWebViewAction?.let { action ->
            pendingWebViewAction = null
            action(wv)
        }
    }

    private fun injectPlayAndSeekJs(view: WebView?, targetSec: Int) {
        val js = """
            (function() {
              if (window.__litPoll) clearInterval(window.__litPoll);
              var target = $targetSec;
              var tries = 0;
              var notified = false;
              function tick() {
                tries++;
                var v = document.querySelector('video');
                if (v) {
                  var adShowing = document.querySelector('.ad-showing');
                  if (adShowing) {
                    v.muted = true;
                    var skip = document.querySelector('.ytp-skip-ad-button, .ytp-ad-skip-button');
                    if (skip) skip.click();
                    return;
                  }
                  v.muted = false;
                  v.removeAttribute('muted');
                  v.volume = 0.75;
                  var mp = document.getElementById('movie_player');
                  if (mp) {
                    if (mp.isMuted && mp.isMuted() && mp.unMute) mp.unMute();
                    if (mp.setVolume) mp.setVolume(75);
                  }
                  var unmuteBtn = document.querySelector('.ytp-unmute');
                  if (unmuteBtn) unmuteBtn.click();
                  if (v.readyState >= 1) {
                    if (Math.abs(v.currentTime - target) > 1.5) {
                      v.currentTime = target;
                    }
                    if (v.paused && !v.ended) {
                      var p = v.play();
                      if (p && p.catch) {
                        p.catch(function() {
                          v.muted = true;
                          v.play().then(function() {
                            v.muted = false;
                            v.volume = 0.75;
                            if (mp) {
                              if (mp.unMute) mp.unMute();
                              if (mp.setVolume) mp.setVolume(75);
                            }
                          }).catch(function(){});
                        });
                      }
                    }
                    if (!notified && !v.paused && v.readyState >= 2 && Math.abs(v.currentTime - target) <= 3.5) {
                      notified = true;
                      AndroidBridge.onPlaying(v.currentTime, v.duration || 0);
                      clearInterval(window.__litPoll);
                      return;
                    }
                  }
                }
                if (tries > 200) clearInterval(window.__litPoll);
              }
              tick();
              if (!notified) {
                window.__litPoll = setInterval(tick, 50);
              }
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun start30sTimer(initialSec: Float = pendingStartSec.toFloat()) {
        timerJob?.cancel()
        progressFraction = ((initialSec - pendingStartSec).coerceAtLeast(0f) / 30f).coerceIn(0f, 1f)
        currentPositionSeconds = initialSec
        timerJob = scope.launch {
            val baseMediaPosMs = mediaPlayer?.let { runCatching { it.currentPosition }.getOrNull() } ?: 0
            while (isPlaying) {
                if (!isProfileActive) {
                    stop()
                    break
                }
                delay(80)
                if (usingWebView && webView != null) {
                    val pollJs = """
                        (function(){
                          var v=document.querySelector('video');
                          if(!v)return -1;
                          if(!document.querySelector('.ad-showing')){
                            if(v.muted){v.muted=false;v.removeAttribute('muted');v.volume=0.85;}
                            var mp=document.getElementById('movie_player');
                            if(mp&&mp.isMuted&&mp.isMuted()&&mp.unMute){mp.unMute();}
                            var u=document.querySelector('.ytp-unmute');
                            if(u)u.click();
                          }
                          var active=(!v.paused&&!v.muted&&v.readyState>=3&&!document.querySelector('.ad-showing'))?1:0;
                          return v.currentTime+'|'+active;
                        })();
                    """.trimIndent()
                    webView?.evaluateJavascript(pollJs) { raw ->
                        val cleaned = raw?.trim()?.trim('"') ?: ""
                        val parts = cleaned.split("|")
                        val sec = parts.getOrNull(0)?.toFloatOrNull() ?: -1f
                        val active = parts.getOrNull(1) == "1"
                        if (isPlaying) {
                            isAudioOutputting = active
                        }
                        if (sec >= 0f && isPlaying && active) {
                            val rel = (sec - pendingStartSec).coerceAtLeast(0f)
                            progressFraction = (rel / 30f).coerceIn(0f, 1f)
                            currentPositionSeconds = sec
                            if (rel >= 30f) {
                                stop()
                            }
                        }
                    }
                } else {
                    val mp = mediaPlayer
                    val posMs = mp?.let { runCatching { it.currentPosition }.getOrNull() } ?: baseMediaPosMs
                    val mpPlaying = mp?.let { runCatching { it.isPlaying }.getOrNull() } ?: false
                    isAudioOutputting = isPlaying && mpPlaying
                    if (isPlaying && mpPlaying) {
                        val relSec = ((posMs - baseMediaPosMs).coerceAtLeast(0)) / 1000f
                        progressFraction = (relSec / 30f).coerceIn(0f, 1f)
                        currentPositionSeconds = pendingStartSec + relSec
                        if (relSec >= 30f) {
                            stop()
                            break
                        }
                    }
                }
            }
        }
    }

    fun togglePlay30s(track: ProfileMusicTrack, startSeconds: Int = track.startSeconds, onError: (String) -> Unit = {}) {
        if (currentVideoId == track.videoId && (isPlaying || isLoading)) {
            stop()
            return
        }
        play30s(track, startSeconds, onError)
    }

    fun seekOrPlay30s(track: ProfileMusicTrack, startSeconds: Int, onError: (String) -> Unit = {}) {
        val safeSec = startSeconds.coerceAtLeast(0)
        val updatedTrack = track.copy(startSeconds = safeSec)
        currentTrack = updatedTrack
        currentErrorCallback = onError
        pendingStartSec = safeSec

        if (usingWebView && webView != null && currentVideoId == track.videoId && (isPlaying || isLoading)) {
            Log.d("ProfileMusic", "YT WebView seekToSec=$safeSec")
            injectPlayAndSeekJs(webView, safeSec)
            start30sTimer()
            return
        }

        val mp = mediaPlayer
        if (!usingWebView && mp != null && currentVideoId == track.videoId && isPlaying) {
            try {
                val targetMs = computeTargetMs(mp, updatedTrack, safeSec, currentSupportsFullSeek)
                mp.seekTo(targetMs)
                start30sTimer()
                return
            } catch (_: Exception) {
            }
        }
        play30s(updatedTrack, safeSec, onError)
    }

    fun play30s(track: ProfileMusicTrack, startSeconds: Int = track.startSeconds, onError: (String) -> Unit = {}) {
        stop()
        val safeSec = startSeconds.coerceAtLeast(0)
        val updatedTrack = track.copy(startSeconds = safeSec)
        currentTrack = updatedTrack
        currentErrorCallback = onError
        currentVideoId = track.videoId
        pendingStartSec = safeSec
        isLoading = true
        progressFraction = 0f

        // MediaPlayer first. The WebView is only created on demand when the
        // MediaPlayer path cannot play the track (see playViaWebView).
        playViaMediaPlayer(updatedTrack, safeSec, onError, onMediaPlayerFailed = {
            playViaWebView(updatedTrack, safeSec, onError)
        })
    }

    /**
     * WebView playback path, used only when the MediaPlayer path cannot play
     * the track. The WebView is created lazily here via [requestWebView] —
     * never at startup — and destroyed again on [stop].
     */
    private fun playViaWebView(track: ProfileMusicTrack, startSeconds: Int, onError: (String) -> Unit) {
        val safeSec = startSeconds.coerceAtLeast(0)
        val updatedTrack = track.copy(startSeconds = safeSec)
        currentTrack = updatedTrack
        currentErrorCallback = onError
        currentVideoId = track.videoId
        pendingStartSec = safeSec
        isLoading = true
        progressFraction = 0f
        usingWebView = true
        requestWebView { wv ->
            if (loadedWebVideoId == track.videoId) {
                Log.d("ProfileMusic", "Instant play cached YT WebView videoId=${track.videoId} at $safeSec")
                injectPlayAndSeekJs(wv, safeSec)
            } else {
                loadedWebVideoId = track.videoId
                val url = "https://m.youtube.com/watch?v=${track.videoId}&t=${safeSec}s"
                Log.d("ProfileMusic", "Loading YT WebView: $url")
                wv.loadUrl(url)
            }
            playbackJob = scope.launch {
                delay(5500)
                if (usingWebView && isLoading && currentVideoId == track.videoId) {
                    Log.w("ProfileMusic", "YT WebView timeout, falling back to MediaPlayer")
                    usingWebView = false
                    loadedWebVideoId = null
                    destroyWebView()
                    // One last MediaPlayer attempt, without WebView fallback:
                    // a second failure reports the error instead of looping.
                    playViaMediaPlayer(updatedTrack, safeSec, onError, onMediaPlayerFailed = null)
                }
            }
        }
    }

    private fun playViaMediaPlayer(
        track: ProfileMusicTrack,
        startSeconds: Int,
        onError: (String) -> Unit,
        onMediaPlayerFailed: (() -> Unit)? = null
    ) {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            val resolved = YouTubeMusicApi.resolvePlayableAudioUrl(track)
            if (resolved == null) {
                // No direct audio: fall back to the WebView player (if the
                // caller allows it), otherwise report the error.
                if (onMediaPlayerFailed != null) {
                    onMediaPlayerFailed()
                } else {
                    isLoading = false
                    currentVideoId = null
                    onError("Audio pratinjau tidak tersedia untuk lagu ini.")
                }
                return@launch
            }
            val (audioUrl, supportsFullSeek) = resolved
            currentSupportsFullSeek = supportsFullSeek
            try {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build()
                    )
                    setDataSource(audioUrl)
                    setOnPreparedListener { mp ->
                        mp.isLooping = !supportsFullSeek
                        mp.setVolume(0.75f, 0.75f)
                        val targetMs = computeTargetMs(mp, track, startSeconds, supportsFullSeek)
                        if (targetMs > 0) {
                            mp.setOnSeekCompleteListener { seekedMp ->
                                seekedMp.setOnSeekCompleteListener(null)
                                seekedMp.start()
                                this@ProfileMusicPlayer.isLoading = false
                                this@ProfileMusicPlayer.isPlaying = true
                                start30sTimer()
                            }
                            mp.seekTo(targetMs)
                        } else {
                            mp.start()
                            this@ProfileMusicPlayer.isLoading = false
                            this@ProfileMusicPlayer.isPlaying = true
                            start30sTimer()
                        }
                    }
                    setOnCompletionListener {
                        stop()
                    }
                    setOnErrorListener { _, _, _ ->
                        stop()
                        if (onMediaPlayerFailed != null) {
                            onMediaPlayerFailed()
                        } else {
                            onError("Gagal memutar audio.")
                        }
                        true
                    }
                    prepareAsync()
                }
                mediaPlayer = player
            } catch (_: Exception) {
                stop()
                if (onMediaPlayerFailed != null) {
                    onMediaPlayerFailed()
                } else {
                    onError("Gagal memutar audio.")
                }
            }
        }
    }

    private fun computeTargetMs(mp: MediaPlayer, track: ProfileMusicTrack, startSeconds: Int, supportsFullSeek: Boolean): Int {
        if (startSeconds <= 0) return 0
        if (supportsFullSeek) return startSeconds * 1000
        val totalPreviewMs = mp.duration.coerceAtLeast(1000)
        val maxStart = (track.durationSeconds - 30).coerceAtLeast(1)
        val ratio = (startSeconds.toFloat() / maxStart.toFloat()).coerceIn(0f, 0.90f)
        return (ratio * totalPreviewMs * 0.78f).toInt().coerceIn(0, (totalPreviewMs - 2000).coerceAtLeast(0))
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        timerJob?.cancel()
        timerJob = null
        // The WebView is destroyed on every stop (never just parked on
        // about:blank): it is recreated lazily only if a later track needs
        // it, so it never sits in memory while nothing plays.
        destroyWebView()
        usingWebView = false
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        isPlaying = false
        isAudioOutputting = false
        isLoading = false
        currentVideoId = null
        currentTrack = null
        actualDurationSeconds = 0
        progressFraction = 0f
        currentPositionSeconds = 0f
    }
}

@Composable
fun ProfileMusicPlayerHost() {
    // The WebView is created only on demand: this host composes nothing
    // until ProfileMusicPlayer requests one (see requestWebView). Creating
    // it eagerly aborted the process once (native SIGABRT in
    // WebViewChromiumFactoryProvider.<init> on Galaxy A10s), and a native
    // abort cannot be caught in Kotlin — so it must not exist until needed.
    if (ProfileMusicPlayer.webViewRequested) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).also { ProfileMusicPlayer.attachWebView(it) }
            },
            modifier = Modifier
                .size(2.dp)
                .alpha(0.01f)
        )
    }
}
