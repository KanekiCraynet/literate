package com.literate.novel.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.literate.novel.data.AuthOutcome
import com.literate.novel.data.GuestStorage
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SupabaseSync

/**
 * Seam for the auth dialogs in the singleton-to-ViewModel
 * migration (see docs/architecture.md, "UI state pattern"). The
 * dialogs keep their form state in `remember` (it must reset on
 * every open, exactly as before); this ViewModel only fronts the
 * legacy singleton calls behind injected seams so the dialog file
 * holds no direct repository/sync references. Defaults are the
 * strangler transition, not the target shape. No state is held
 * here, so the Activity-scoped instance is safe to share between
 * the sign-in and post-login username dialogs.
 */
class AuthViewModel(
    private val configured: () -> Boolean = { SupabaseSync.isConfigured },
    private val sessionPresent: () -> Boolean = { SupabaseSync.hasSession },
    private val googleIdTokenSignIn:
        suspend (String, String?) -> Result<Boolean> =
        { idToken, rawNonce ->
            SupabaseSync.signInWithGoogleIdToken(idToken, rawNonce)
        },
    private val usernameAvailable:
        suspend (String, Boolean) -> Result<Boolean> =
        { username, excludeSelf ->
            SupabaseSync.checkUsernameAvailable(username, excludeSelf)
        },
    private val oauthUrl: (String) -> String =
        { SupabaseSync.buildOAuthUrl(it) },
    private val passwordReset: suspend (String) -> Result<String> =
        { SupabaseSync.sendPasswordReset(it) },
    private val cloudSignUp:
        suspend (String, String, String, String) -> Result<AuthOutcome> =
        { fullName, username, email, password ->
            SupabaseSync.signUp(fullName, username, email, password)
        },
    private val cloudSignIn:
        suspend (String, String) -> Result<AuthOutcome> =
        { identifier, password ->
            SupabaseSync.signIn(identifier, password)
        },
    private val localSignUp: (String, String, String) -> Unit =
        { username, email, fullName ->
            NovelRepository.signUp(username, email, fullName)
        },
    private val localSignIn: (String) -> Unit =
        { NovelRepository.signIn(it) },
    private val localUsernameTaken: (String) -> Boolean =
        { GuestStorage.isLocalUsernameTaken(it, "") },
    private val profileName: () -> String =
        { NovelRepository.userProfile.name },
    private val usernameSetup:
        suspend (String, String) -> Result<Unit> =
        { username, displayName ->
            SupabaseSync.completeUsernameSetup(username, displayName)
        }
) : ViewModel() {

    val isConfigured: Boolean
        get() = configured()

    val hasSession: Boolean
        get() = sessionPresent()

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null
    ): Result<Boolean> = googleIdTokenSignIn(idToken, rawNonce)

    suspend fun checkUsernameAvailable(
        username: String,
        excludeSelf: Boolean = false
    ): Result<Boolean> = usernameAvailable(username, excludeSelf)

    fun buildOAuthUrl(provider: String): String = oauthUrl(provider)

    suspend fun sendPasswordReset(email: String): Result<String> =
        passwordReset(email)

    suspend fun signUp(
        fullName: String,
        username: String,
        email: String,
        password: String
    ): Result<AuthOutcome> =
        cloudSignUp(fullName, username, email, password)

    suspend fun signIn(
        identifier: String,
        password: String
    ): Result<AuthOutcome> = cloudSignIn(identifier, password)

    fun signUpLocal(username: String, email: String, fullName: String) =
        localSignUp(username, email, fullName)

    fun signInLocal(identifier: String) = localSignIn(identifier)

    fun isLocalUsernameTaken(username: String): Boolean =
        localUsernameTaken(username)

    fun currentProfileName(): String = profileName()

    suspend fun completeUsernameSetup(
        username: String,
        displayName: String
    ): Result<Unit> = usernameSetup(username, displayName)
}
