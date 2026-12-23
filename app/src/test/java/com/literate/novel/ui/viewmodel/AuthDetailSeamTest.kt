package com.literate.novel.ui.viewmodel

import com.literate.novel.data.AuthOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seam tests for the last direct singleton references in the UI
 * layer (auth dialogs + comic detail, 23 Dec 2026): the
 * ViewModels must forward to the injected seams unchanged, so
 * the dialogs/screen keep their exact pre-seam behaviour.
 */
class AuthDetailSeamTest {

    @Test
    fun `auth viewmodel forwards to seams`() = runBlocking {
        val calls = mutableListOf<String>()
        val viewModel = AuthViewModel(
            configured = { true },
            sessionPresent = { false },
            googleIdTokenSignIn = { idToken, _ ->
                calls += "google:$idToken"
                Result.success(true)
            },
            usernameAvailable = { username, excludeSelf ->
                calls += "avail:$username:$excludeSelf"
                Result.success(false)
            },
            oauthUrl = { "https://example.test/$it" },
            passwordReset = { Result.success("reset:$it") },
            cloudSignUp = { _, username, _, _ ->
                calls += "cloudUp:$username"
                Result.success(AuthOutcome.Success("cek email"))
            },
            cloudSignIn = { identifier, _ ->
                calls += "cloudIn:$identifier"
                Result.success(AuthOutcome.Success("masuk"))
            },
            localSignUp = { username, _, _ ->
                calls += "localUp:$username"
            },
            localSignIn = { calls += "localIn:$it" },
            localUsernameTaken = { it == "taken" },
            profileName = { "Dzakri" },
            usernameSetup = { username, _ ->
                calls += "setup:$username"
                Result.success(Unit)
            }
        )

        assertTrue(viewModel.isConfigured)
        assertFalse(viewModel.hasSession)
        assertEquals(
            true,
            viewModel.signInWithGoogleIdToken("tok").getOrNull()
        )
        assertEquals(
            false,
            viewModel.checkUsernameAvailable("abc", true).getOrNull()
        )
        assertEquals(
            "https://example.test/google",
            viewModel.buildOAuthUrl("google")
        )
        assertEquals(
            "reset:a@b.c",
            viewModel.sendPasswordReset("a@b.c").getOrNull()
        )
        assertTrue(
            viewModel.signUp("A", "abc", "a@b.c", "pw")
                .getOrNull() is AuthOutcome.Success("cek email")
        )
        assertTrue(
            viewModel.signIn("a@b.c", "pw")
                .getOrNull() is AuthOutcome.Success("masuk")
        )
        viewModel.signUpLocal("abc", "a@b.c", "A")
        viewModel.signInLocal("a@b.c")
        assertTrue(viewModel.isLocalUsernameTaken("taken"))
        assertFalse(viewModel.isLocalUsernameTaken("free"))
        assertEquals("Dzakri", viewModel.currentProfileName())
        assertTrue(
            viewModel.completeUsernameSetup("abc", "A").isSuccess
        )
        assertEquals(
            listOf(
                "google:tok", "avail:abc:true", "cloudUp:abc",
                "cloudIn:a@b.c", "localUp:abc", "localIn:a@b.c",
                "setup:abc"
            ),
            calls
        )
    }

    @Test
    fun `detail komik viewmodel forwards and retry reloads first`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val viewModel = DetailKomikViewModel(
                loadDetail = {
                    calls += "detail:$it"
                    null
                },
                comicById = { null },
                detailErrorFor = { "err:$it" },
                loadingDetail = { it == "loading" },
                bookshelfFor = { null },
                genreLabel = { it.uppercase() },
                scrollPosition = { null },
                reloadCatalog = { calls += "catalog" }
            )

            assertNull(viewModel.getComicById("x"))
            assertEquals("err:x", viewModel.detailError("x"))
            assertTrue(viewModel.isLoadingDetail("loading"))
            assertFalse(viewModel.isLoadingDetail("x"))
            assertNull(viewModel.getComicBookshelf("x"))
            assertEquals("ACTION", viewModel.normalizeGenreLabel("action"))
            assertNull(viewModel.loadComicScrollPosition("x"))
            viewModel.loadDetailIfNeeded("x")
            viewModel.retryLoad("x")
            assertEquals(
                listOf("detail:x", "catalog", "detail:x"),
                calls
            )
        }
}
