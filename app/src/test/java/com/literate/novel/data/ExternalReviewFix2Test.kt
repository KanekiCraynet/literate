package com.literate.novel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.literate.novel.ui.viewmodel.combineJelajahNovels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Calendar
import java.util.TimeZone

/** Regression tests for the external-review findings batch. */
@RunWith(RobolectricTestRunner::class)
class ExternalReviewFix2Test {

    @Test
    fun `landing meta parses unseparated fields`() {
        val meta = parseLandingMeta(
            "Author: Penulis Kaori Genre: Komedi, Aksi " +
                "Status: Ongoing Year: 2023"
        )
        assertEquals("Penulis Kaori", meta.author)
        assertEquals(listOf("Comedy", "Action"), meta.genres)
        assertEquals("Ongoing", meta.status)
        assertEquals(2023, meta.year)
    }

    @Test
    fun `kaori landing without genre keeps other metadata`() {
        val entry = KaoriTranslationApi.FeedEntry(
            title = "Judul [LN] Bahasa Indonesia",
            link = "https://kaoritranslation.blogspot.com/x",
            labels = listOf("Judul"),
            thumbnail = null,
            summary = "Author: Seseorang Status: Completed " +
                "Year: 2020"
        )
        val meta = KaoriTranslationApi.landingMetaOf(listOf(entry))
        assertEquals("Seseorang", meta.author)
        assertEquals("Completed", meta.status)
        assertEquals(2020, meta.year)
        assertTrue(meta.genres.isEmpty())
    }

    @Test
    fun `indowebnovel priority tag survives six stated genres`() {
        val genres = listOf(
            "Action", "Adventure", "Comedy", "Drama",
            "Fantasy", "Romance"
        ).joinToString("") {
            "<a href=\"https://indowebnovel.id/genre/x/\">$it</a>"
        }
        val html = """
          <div class="series-titlex"><h2>Judul</h2></div>
          <div class="series-genres">$genres</div>
          <b>Tags</b> <span>
            <a href="https://indowebnovel.id/tag/system/">System</a>
          </span>
          <a href="https://indowebnovel.id/judul-chapter-1-x/">
            <span>Judul Chapter 1</span></a>
        """
        val detail = IndoWebNovelApi.parseDetail("judul", html)!!
        assertTrue(detail.genres.contains("System"))
        assertEquals(6, detail.genres.size)
    }

    @Test
    fun `syosetsu rating halves the 2 to 10 point average`() {
        val json = """[{"allcount":1},
          {"ncode":"N1","title":"T","writer":"A","story":"s",
           "general_all_no":3,"end":1,"novel_type":1,
           "genre":201,"keyword":"","all_point":800,
           "all_hyoka_cnt":100}]"""
        val novel = SyosetsuApi.parseNovelList(json).single()
        assertEquals(4.0, novel.rating, 0.001)
    }

    @Test
    fun `age gate lock covers another owners date`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences(
            "literate_age_gate", Context.MODE_PRIVATE
        )
        prefs.edit().clear().commit()
        AgeGate.init(ctx)
        // A date locked by another identity is invisible to
        // birthDate() but must still block setBirthDate.
        prefs.edit()
            .putString("birth_date", "2015-01-01")
            .putString("birth_date_owner", "someone-else")
            .commit()
        val adult = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            .apply { add(Calendar.YEAR, -30) }.timeInMillis
        assertFalse(AgeGate.setBirthDate(adult))
        assertFalse(AgeGate.isAdult())
        // Impossible/future server dates never become the lock.
        assertFalse(
            AgeGate.applyServerBirthDate("2000-02-31", "user-a")
        )
        assertFalse(
            AgeGate.applyServerBirthDate("2999-01-01", "user-a")
        )
        prefs.edit().clear().commit()
    }

    @Test
    fun `progressive publish does not strand pagination`() {
        val rules = ComicCatalogRules()
        fun comic(id: String) = ComicItem(
            id = id, title = id, type = ComicType.MANGA,
            path = "/$id", coverUrl = "", status = "Ongoing",
            genres = emptyList()
        )
        val preFetch = setOf("a", "b")
        // Page already appended by onProgress: still has more.
        assertTrue(
            rules.hasMoreAfterProgressive(
                preFetch, listOf(comic("c"), comic("d"))
            )
        )
        // Duplicate-only page stops.
        assertFalse(
            rules.hasMoreAfterProgressive(
                preFetch, listOf(comic("a"), comic("b"))
            )
        )
        assertFalse(
            rules.hasMoreAfterProgressive(preFetch, emptyList())
        )
    }

    @Test
    fun `jelajah combine preserves remote provider matches`() {
        fun novel(id: String, title: String) = Novel(
            id = id, title = title, coverUrl = "", rating = 0.0,
            totalVotes = 0, status = "Ongoing", chapters = 1,
            genres = listOf("Fantasy"), author = "",
            originalLanguage = "", releaseYear = 0, synopsis = ""
        )
        val local = novel("1", "Solo Leveling")
        // Provider matched this by author/alias; its title does
        // not score against the query locally.
        val remote = novel("2", "Judul Terjemahan Lain")
        val combined = combineJelajahNovels(
            listOf(local), listOf(remote), "solo leveling"
        )
        assertTrue(combined.contains(local))
        assertTrue(combined.contains(remote))
    }

    @Test
    fun `webtoons episodes parse and refuse foreign hosts`() {
        val json = """{"result":{"episodeList":[
          {"episodeNo":1,"episodeTitle":"Ep 1",
           "viewerLink":"/id/x/y/viewer?title_no=1&episode_no=1"},
          {"episodeNo":2,"episodeTitle":"Ep 2",
           "viewerLink":"https://evil.example/x"}
        ]}}"""
        val episodes = WebtoonsIdApi.parseEpisodes(json)
        assertEquals(listOf(1), episodes.map { it.number })
        assertTrue(WebtoonsIdApi.parseEpisodes(null).isEmpty())
        assertTrue(WebtoonsIdApi.parseEpisodes("bukan json").isEmpty())
    }

    @Test
    fun `ensure novel row resolves unknown and refuses gated`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        AgeGate.init(ctx)
        ctx.getSharedPreferences(
            "literate_age_gate", Context.MODE_PRIVATE
        ).edit().clear().commit()
        assertTrue(
            NovelRepository.ensureNovelRow("rue_deep-link-target")
        )
        assertTrue(
            NovelRepository.getNovelById("rue_deep-link-target") != null
        )
        // Whole-gated provider while locked: no row, no open.
        assertFalse(NovelRepository.ensureNovelRow("lnai_999999"))
        assertFalse(NovelRepository.ensureNovelRow("ng_removed"))
    }

    @Test
    fun `restored MONO font is not overridden by serif default`() {
        val ctx = ApplicationProvider
            .getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences(
            "pr152-font", Context.MODE_PRIVATE
        )
        prefs.edit().clear()
            .putString("app_reader_font_style", "MONO").commit()
        val store = GuestSettingsStore { prefs }
        assertFalse(store.loadReaderPrefs().useSerifFont)
        prefs.edit().clear()
            .putString("app_reader_font_style", "SANS").commit()
        assertFalse(store.loadReaderPrefs().useSerifFont)
        // No saved choice at all: serif default stays.
        prefs.edit().clear().commit()
        assertTrue(store.loadReaderPrefs().useSerifFont)
        // Explicit reader-dialog choice still wins.
        prefs.edit()
            .putString("app_reader_font_style", "MONO")
            .putBoolean("reader_serif", true).commit()
        assertTrue(store.loadReaderPrefs().useSerifFont)
    }

    @Test
    fun `placeholder local copy does not suppress remote row`() {
        fun novel(id: String, genres: List<String>) = Novel(
            id = id, title = "Judul Sama", coverUrl = "",
            rating = 0.0, totalVotes = 0, status = "Ongoing",
            chapters = 10, genres = genres, author = "Author",
            originalLanguage = "id", releaseYear = 2024,
            synopsis = ""
        )
        val placeholder = novel("local", listOf("Novel"))
        val eligible = novel("local2", listOf("Fantasy"))
        assertTrue(
            eligibleLocalTitles(
                listOf(placeholder), "", "Fantasy", "Semua"
            ).isEmpty()
        )
        // Author-only local match is dropped by the render
        // score gate, so it is not eligible to suppress.
        assertTrue(
            eligibleLocalTitles(
                listOf(eligible), "Author", "Fantasy", "Semua"
            ).isEmpty()
        )
        assertEquals(
            listOf(eligible),
            eligibleLocalTitles(
                listOf(eligible), "", "Fantasy", "Semua"
            )
        )
        // UI merge: ineligible local must not claim the title
        // key and discard its remote twin.
        val remoteTwin = novel("remote", listOf("Fantasy"))
        assertEquals(
            listOf(remoteTwin),
            combineJelajahNovels(
                listOf(eligible), listOf(remoteTwin), "Author"
            )
        )
    }
}
