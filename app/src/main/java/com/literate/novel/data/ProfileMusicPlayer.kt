package com.literate.novel.data

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.literate.novel.core.AppLog

object ProfileMusicPlayer {
    private var mediaPlayer: MediaPlayer? = null
    private var playbackJob: Job? = null
    private var timerJob: Job? = null
    private var currentTrack: ProfileMusicTrack? = null
    private var isPrepared: Boolean = false
    private var pendingAudioSeekMs: Int = 0

    @Volatile
    private var isProfileActive: Boolean = false
    private val scope = CoroutineScope(Dispatchers.Main)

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
    var currentPositionMs by mutableLongStateOf(0L)
        private set
    var lyricStartOffsetMs by mutableLongStateOf(0L)
        private set
    var actualDurationSeconds by mutableIntStateOf(0)
        private set

    val effectiveLyricPositionMs: Long
        get() = lyricStartOffsetMs + currentPositionMs

    fun setProfileActive(active: Boolean) {
        isProfileActive = active
        if (!active) {
            stop()
        }
    }

    private fun start30sTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (isPlaying) {
                if (!isProfileActive) {
                    stop()
                    break
                }
                delay(80)
                val mp = mediaPlayer
                val mpPlaying = mp?.let { runCatching { it.isPlaying }.getOrNull() } ?: false
                isAudioOutputting = isPlaying && mpPlaying
                if (isPlaying && mpPlaying) {
                    val posMs = mp?.let { runCatching { it.currentPosition.toLong() }.getOrNull() } ?: 0L
                    val durMs = mp?.let { runCatching { it.duration.toLong() }.getOrNull() }?.coerceAtLeast(1000L) ?: 30_000L
                    currentPositionMs = posMs.coerceAtLeast(0L)
                    progressFraction = (currentPositionMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
                    currentPositionSeconds = (lyricStartOffsetMs + currentPositionMs) / 1000f
                    if (currentPositionMs >= 30_000L) {
                        stop()
                        break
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
        val offsetMs = safeSec * 1000L
        lyricStartOffsetMs = offsetMs
        currentTrack = track.copy(startSeconds = safeSec, lyricOffsetMs = offsetMs)
        currentPositionSeconds = (lyricStartOffsetMs + currentPositionMs) / 1000f

        if (currentVideoId == track.videoId && (isPlaying || isLoading)) {
            val mp = mediaPlayer
            if (mp != null && isPrepared && track.durationSeconds <= 35) {
                val targetMs = offsetMs.toInt().coerceIn(0, (mp.duration - 1000).coerceAtLeast(0))
                runCatching { mp.seekTo(targetMs) }
            }
            return
        }
        play30s(currentTrack ?: track, safeSec, onError)
    }

    fun play30s(track: ProfileMusicTrack, startSeconds: Int = track.startSeconds, onError: (String) -> Unit = {}) {
        val safeSec = startSeconds.coerceAtLeast(0)
        val offsetMs = if (track.lyricOffsetMs > 0L && startSeconds == track.startSeconds) {
            track.lyricOffsetMs
        } else {
            safeSec * 1000L
        }
        if (currentVideoId == track.videoId && (isPlaying || isLoading)) {
            lyricStartOffsetMs = offsetMs
            currentPositionSeconds = (lyricStartOffsetMs + currentPositionMs) / 1000f
            return
        }

        stop()
        val updatedTrack = track.copy(startSeconds = safeSec, lyricOffsetMs = offsetMs)
        currentTrack = updatedTrack
        currentVideoId = track.videoId
        lyricStartOffsetMs = offsetMs
        currentPositionMs = 0L
        currentPositionSeconds = offsetMs / 1000f
        pendingAudioSeekMs = if (track.durationSeconds <= 35 && safeSec in 1..29) safeSec * 1000 else 0
        isLoading = true
        progressFraction = 0f

        playViaMediaPlayer(updatedTrack, onError)
    }

    private fun playViaMediaPlayer(
        track: ProfileMusicTrack,
        onError: (String) -> Unit
    ) {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            val audioUrl = MusicCatalogApi.resolvePlayablePreviewUrl(track)
            if (audioUrl.isNullOrBlank()) {
                isLoading = false
                currentVideoId = null
                onError("Audio pratinjau tidak tersedia untuk lagu ini.")
                return@launch
            }
            try {
                isPrepared = false
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .build()
                    )
                    setDataSource(audioUrl)
                    setOnPreparedListener { mp ->
                        isPrepared = true
                        mp.isLooping = false
                        mp.setVolume(0.75f, 0.75f)
                        val durSec = (mp.duration / 1000).coerceAtLeast(0)
                        if (durSec > 0 && track.durationSeconds <= 0) {
                            actualDurationSeconds = durSec
                        }
                        val targetMs = pendingAudioSeekMs.coerceIn(0, (mp.duration - 1000).coerceAtLeast(0))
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
                        onError("Gagal memutar audio.")
                        true
                    }
                    prepareAsync()
                }
                mediaPlayer = player
            } catch (_: Exception) {
                stop()
                onError("Gagal memutar audio.")
            }
        }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        timerJob?.cancel()
        timerJob = null
        isPrepared = false
        pendingAudioSeekMs = 0
        try {
            mediaPlayer?.stop()
        } catch (e: Exception) {
            AppLog.swallowed("ProfileMusicPlayer", e)
        }
        try {
            mediaPlayer?.release()
        } catch (e: Exception) {
            AppLog.swallowed("ProfileMusicPlayer", e)
        }
        mediaPlayer = null
        isPlaying = false
        isAudioOutputting = false
        isLoading = false
        currentVideoId = null
        currentTrack = null
        actualDurationSeconds = 0
        progressFraction = 0f
        currentPositionMs = 0L
        lyricStartOffsetMs = 0L
        currentPositionSeconds = 0f
    }
}

@Composable
fun ProfileMusicPlayerHost() {
    // No-op: official Deezer/iTunes 30s previews stream directly via MediaPlayer without WebView.
}
