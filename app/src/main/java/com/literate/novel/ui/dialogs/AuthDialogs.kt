package com.literate.novel.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.literate.novel.data.AuthOutcome
import com.literate.novel.data.NovelRepository
import com.literate.novel.data.SupabaseSync
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AuthDialog(
    isSignUp: Boolean,
    onDismiss: () -> Unit,
    onSuccess: (message: String) -> Unit = {}
) {
    var signUpMode by remember(isSignUp) { mutableStateOf(isSignUp) }
    var forgotPasswordMode by remember { mutableStateOf(false) }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var agreedTerms by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var infoMsg by remember { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
    var mfaChallenge by remember { mutableStateOf<AuthOutcome.EmailMfaRequired?>(null) }
    var securityCodeInput by remember { mutableStateOf("") }
    var isCheckingUsername by remember { mutableStateOf(false) }
    var isUsernameAvailable by remember { mutableStateOf<Boolean?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val googleSignInLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { activityResult ->
        val task = com.google.android.gms.auth.api.signin.GoogleSignIn.getSignedInAccountFromIntent(activityResult.data)
        try {
            val account = task.getResult(com.google.android.gms.common.api.ApiException::class.java)
            val idToken = account?.idToken
            if (idToken.isNullOrBlank()) {
                isSubmitting = false
                errorMsg = "ID Token Google kosong. Pastikan GOOGLE_WEB_CLIENT_ID benar."
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val authRes = SupabaseSync.signInWithGoogleIdToken(idToken, null)
                isSubmitting = false
                authRes.onSuccess { needsUser ->
                    onDismiss()
                    if (!needsUser) onSuccess("Berhasil masuk dengan Google!")
                }.onFailure { err ->
                    errorMsg = err.message ?: "Gagal masuk dengan Google."
                }
            }
        } catch (e: com.google.android.gms.common.api.ApiException) {
            isSubmitting = false
            errorMsg = when (e.statusCode) {
                com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes.SIGN_IN_CANCELLED ->
                    "Login Google dibatalkan."
                10 -> {
                    val runtimeSha1 = try {
                        val pm = context.packageManager
                        @Suppress("DEPRECATION")
                        val sig = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                            pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                                .signingInfo?.apkContentsSigners?.firstOrNull()
                        } else {
                            pm.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNATURES)
                                .signatures?.firstOrNull()
                        }
                        sig?.let {
                            java.security.MessageDigest.getInstance("SHA-1")
                                .digest(it.toByteArray())
                                .joinToString(":") { b -> "%02X".format(b) }
                        } ?: "unknown"
                    } catch (_: Exception) {
                        "unknown"
                    }
                    "Login Google gagal (Code 10). Pkg: ${context.packageName} | SHA-1 APK: $runtimeSha1"
                }
                12500 ->
                    "Login Google gagal (Code 12500: Periksa OAuth Consent Screen / Support Email di Google Cloud Console)."
                else ->
                    "Login Google gagal (Code ${e.statusCode}: ${e.localizedMessage ?: "Play Services error"})."
            }
        } catch (e: Exception) {
            isSubmitting = false
            errorMsg = e.message ?: "Gagal memuat akun Google."
        }
    }

    LaunchedEffect(username, signUpMode) {
        if (!signUpMode) return@LaunchedEffect
        val clean = username.trim().removePrefix("@").lowercase()
        if (clean.length < 3) {
            isCheckingUsername = false
            isUsernameAvailable = null
            return@LaunchedEffect
        }
        isCheckingUsername = true
        isUsernameAvailable = null
        delay(350)
        val res = SupabaseSync.checkUsernameAvailable(clean, excludeSelf = false)
        isCheckingUsername = false
        isUsernameAvailable = res.getOrNull()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(16.dp),
            color = CardDark,
            border = BorderStroke(1.dp, CardBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 24.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = when {
                            forgotPasswordMode -> "Reset password"
                            signUpMode -> "Create an account"
                            else -> "Welcome back"
                        },
                        color = TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.3).sp
                    )
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Tutup",
                        tint = TextSecondary,
                        modifier = Modifier
                            .size(22.dp)
                            .clickable(onClick = onDismiss)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            forgotPasswordMode -> "Remember your password? "
                            signUpMode -> "Already have an account? "
                            else -> "Don't have an account? "
                        },
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    Text(
                        text = when {
                            forgotPasswordMode -> "Back to log in"
                            signUpMode -> "Log in"
                            else -> "Sign up"
                        },
                        color = MintSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable {
                            if (forgotPasswordMode) {
                                forgotPasswordMode = false
                            } else {
                                signUpMode = !signUpMode
                            }
                            errorMsg = null
                            infoMsg = null
                        }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                if (signUpMode && !forgotPasswordMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AuthInputField(
                            value = firstName,
                            onValueChange = { firstName = it; errorMsg = null },
                            placeholder = "First name",
                            modifier = Modifier.weight(1f)
                        )
                        AuthInputField(
                            value = lastName,
                            onValueChange = { lastName = it; errorMsg = null },
                            placeholder = "Last name",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    AuthInputField(
                        value = username,
                        onValueChange = { username = it.replace(" ", "").removePrefix("@").lowercase(); errorMsg = null },
                        placeholder = "Username",
                        trailingIcon = {
                            UsernameCheckTrailingIcon(
                                isChecking = isCheckingUsername,
                                isAvailable = isUsernameAvailable
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                AuthInputField(
                    value = email,
                    onValueChange = { email = it; errorMsg = null; infoMsg = null },
                    placeholder = when {
                        forgotPasswordMode -> "Enter your registered email"
                        signUpMode -> "Email"
                        else -> "Email atau Username"
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (!forgotPasswordMode) {
                    Spacer(modifier = Modifier.height(12.dp))

                    AuthInputField(
                        value = password,
                        onValueChange = { password = it; errorMsg = null },
                        placeholder = "Enter your password",
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 12.dp)
                                    .size(24.dp)
                                    .clickable { showPassword = !showPassword },
                                contentAlignment = Alignment.Center
                            ) {
                                EyeIcon(visible = showPassword, tint = TextMuted)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!signUpMode) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            Text(
                                text = "Lupa kata sandi?",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                textDecoration = TextDecoration.Underline,
                                modifier = Modifier.clickable {
                                    forgotPasswordMode = true
                                    errorMsg = null
                                    infoMsg = null
                                }
                            )
                        }
                    }
                }

                if (signUpMode && !forgotPasswordMode) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable {
                            agreedTerms = !agreedTerms
                            errorMsg = null
                        }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (agreedTerms) MintPrimary else Color.Transparent)
                                .border(
                                    width = 1.5.dp,
                                    color = if (agreedTerms) MintPrimary else ButtonDarkBorder,
                                    shape = RoundedCornerShape(4.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (agreedTerms) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = Color.Black,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = TextSecondary)) {
                                    append("I agree to the ")
                                }
                                withStyle(
                                    SpanStyle(
                                        color = MintSecondary,
                                        textDecoration = TextDecoration.Underline
                                    )
                                ) {
                                    append("Terms & Conditions")
                                }
                            },
                            fontSize = 12.sp
                        )
                    }
                }

                if (infoMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = infoMsg!!,
                        color = MintPrimary,
                        fontSize = 12.sp
                    )
                }

                if (errorMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = errorMsg!!,
                        color = Color(0xFFF87171),
                        fontSize = 12.sp
                    )
                    if (errorMsg!!.contains("Login Google", ignoreCase = true)) {
                        TextButton(
                            onClick = {
                                val oauthUri = android.net.Uri.parse(SupabaseSync.buildOAuthUrl("google"))
                                try {
                                    val customTabs = androidx.browser.customtabs.CustomTabsIntent.Builder()
                                        .setShowTitle(true)
                                        .build()
                                    customTabs.launchUrl(context, oauthUri)
                                } catch (_: Exception) {
                                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, oauthUri))
                                }
                                onDismiss()
                            },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "Login Google via Browser →",
                                color = MintSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                val canSubmit = (!signUpMode || forgotPasswordMode || agreedTerms) && !isSubmitting
                Button(
                    onClick = {
                        if (forgotPasswordMode) {
                            if (email.isBlank() || !email.contains("@")) {
                                errorMsg = "Masukkan alamat email yang valid."
                                return@Button
                            }
                            if (SupabaseSync.isConfigured) {
                                isSubmitting = true
                                scope.launch {
                                    val res = SupabaseSync.sendPasswordReset(email)
                                    isSubmitting = false
                                    res.onSuccess { msg ->
                                        infoMsg = msg
                                        errorMsg = null
                                    }.onFailure { err ->
                                        errorMsg = err.message ?: "Gagal mengirim link reset."
                                    }
                                }
                            } else {
                                infoMsg = "Link reset password siap dikirim ke ${email.trim()} setelah Supabase dihubungkan."
                            }
                            return@Button
                        }
                        if (signUpMode && firstName.isBlank()) {
                            errorMsg = "First name is required."
                            return@Button
                        }
                        if (signUpMode && username.trim().removePrefix("@").length < 3) {
                            errorMsg = "Username minimal 3 karakter."
                            return@Button
                        }
                        if (signUpMode && (email.isBlank() || !email.contains("@"))) {
                            errorMsg = "Please enter a valid email address."
                            return@Button
                        }
                        if (!signUpMode && email.isBlank()) {
                            errorMsg = "Masukkan email atau username."
                            return@Button
                        }
                        if (password.length < 6) {
                            errorMsg = "Password must be at least 6 characters."
                            return@Button
                        }
                        if (signUpMode && !agreedTerms) {
                            errorMsg = "Please agree to the Terms & Conditions."
                            return@Button
                        }
                        val cleanUser = username.trim().removePrefix("@").lowercase()
                        if (SupabaseSync.isConfigured) {
                            isSubmitting = true
                            scope.launch {
                                val res = if (signUpMode) {
                                    val fullName = listOf(firstName.trim(), lastName.trim())
                                        .filter { it.isNotBlank() }
                                        .joinToString(" ")
                                    SupabaseSync.signUp(fullName, cleanUser, email, password)
                                } else {
                                    SupabaseSync.signIn(email, password)
                                }
                                isSubmitting = false
                                res.onSuccess { outcome ->
                                    when (outcome) {
                                        is AuthOutcome.Success -> {
                                            if (signUpMode) {
                                                if (SupabaseSync.hasSession) {
                                                    NovelRepository.signUp(cleanUser, email, listOf(firstName.trim(), lastName.trim()).filter { it.isNotBlank() }.joinToString(" "))
                                                    onSuccess(outcome.message)
                                                    onDismiss()
                                                } else {
                                                    infoMsg = outcome.message
                                                    errorMsg = null
                                                    signUpMode = false
                                                }
                                            } else {
                                                NovelRepository.signIn(email)
                                                onSuccess(outcome.message)
                                                onDismiss()
                                            }
                                        }
                                        is AuthOutcome.EmailMfaRequired -> {
                                            mfaChallenge = outcome
                                            securityCodeInput = ""
                                            errorMsg = null
                                            infoMsg = "Kode OTP 6 digit telah dikirim ke ${outcome.email}"
                                        }
                                    }
                                }.onFailure { err ->
                                    errorMsg = err.message ?: "Autentikasi gagal."
                                }
                            }
                        } else {
                            if (signUpMode) {
                                if (com.literate.novel.data.GuestStorage.isLocalUsernameTaken(cleanUser, "")) {
                                    errorMsg = "Username sudah dipakai, pilih username lain."
                                    return@Button
                                }
                                val fullName = listOf(firstName.trim(), lastName.trim())
                                    .filter { it.isNotBlank() }
                                    .joinToString(" ")
                                NovelRepository.signUp(cleanUser, email, fullName)
                                onSuccess("Akun berhasil dibuat.")
                            } else {
                                NovelRepository.signIn(email)
                                onSuccess("Berhasil masuk.")
                            }
                            onDismiss()
                        }
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                        disabledContainerColor = Color.White.copy(alpha = 0.25f),
                        disabledContentColor = Color.White.copy(alpha = 0.45f)
                    )
                ) {
                    Text(
                        text = when {
                            isSubmitting -> "Memproses..."
                            forgotPasswordMode -> "Kirim Link Reset"
                            signUpMode -> "Create account"
                            else -> "Log in"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        thickness = 1.dp,
                        color = DividerDark
                    )
                    Text(
                        text = if (signUpMode) "Or register with" else "Or log in with",
                        color = TextMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    HorizontalDivider(
                        modifier = Modifier.weight(1f),
                        thickness = 1.dp,
                        color = DividerDark
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedButton(
                    onClick = {
                        if (!SupabaseSync.isConfigured) {
                            errorMsg = "Hubungkan SUPABASE_URL & aktifkan Google OAuth di Supabase untuk login Google."
                        } else if (com.literate.novel.BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
                            isSubmitting = true
                            errorMsg = null
                            try {
                                val gso = com.google.android.gms.auth.api.signin.GoogleSignInOptions.Builder(
                                    com.google.android.gms.auth.api.signin.GoogleSignInOptions.DEFAULT_SIGN_IN
                                )
                                    .requestIdToken(com.literate.novel.BuildConfig.GOOGLE_WEB_CLIENT_ID)
                                    .requestEmail()
                                    .build()
                                val client = com.google.android.gms.auth.api.signin.GoogleSignIn.getClient(context, gso)
                                client.signOut().addOnCompleteListener {
                                    googleSignInLauncher.launch(client.signInIntent)
                                }
                            } catch (e: Exception) {
                                isSubmitting = false
                                errorMsg = e.message ?: "Gagal membuka Google Sign-In."
                            }
                        } else {
                            val oauthUri = android.net.Uri.parse(SupabaseSync.buildOAuthUrl("google"))
                            try {
                                val customTabs = androidx.browser.customtabs.CustomTabsIntent.Builder()
                                    .setShowTitle(true)
                                    .build()
                                customTabs.launchUrl(context, oauthUri)
                            } catch (_: Exception) {
                                context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, oauthUri))
                            }
                            onDismiss()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, ButtonDarkBorder),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = TextPrimary
                    )
                ) {
                    GoogleLogo()
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Continue with Google",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }

    if (mfaChallenge != null) {
        val challenge = mfaChallenge!!
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) mfaChallenge = null },
            containerColor = CardDark,
            title = { Text("Verifikasi OTP Email", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Masukkan 6 digit kode OTP yang dikirim ke ${challenge.email}.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    AuthInputField(
                        value = securityCodeInput,
                        onValueChange = { securityCodeInput = it.filter { ch -> ch.isDigit() }.take(6); errorMsg = null },
                        placeholder = "000000",
                        modifier = Modifier.fillMaxWidth()
                    )
                    TextButton(
                        enabled = !isSubmitting,
                        onClick = {
                            isSubmitting = true
                            scope.launch {
                                val res = SupabaseSync.sendEmailOtp(challenge.email)
                                isSubmitting = false
                                res.onSuccess { msg -> infoMsg = msg; errorMsg = null }
                                    .onFailure { err -> errorMsg = err.message }
                            }
                        }
                    ) {
                        Text("Kirim Ulang Kode OTP", color = MintSecondary, fontSize = 12.sp)
                    }
                    if (infoMsg != null) {
                        Text(infoMsg!!, color = MintPrimary, fontSize = 12.sp)
                    }
                    if (errorMsg != null) {
                        Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSubmitting && securityCodeInput.length == 6,
                    onClick = {
                        isSubmitting = true
                        scope.launch {
                            val res = SupabaseSync.verifyEmailOtpAndCompleteLogin(
                                email = challenge.email,
                                otpCode = securityCodeInput
                            )
                            isSubmitting = false
                            res.onSuccess { outcome ->
                                mfaChallenge = null
                                if (outcome is AuthOutcome.Success) {
                                    NovelRepository.signIn(challenge.email)
                                    onSuccess(outcome.message)
                                    onDismiss()
                                }
                            }.onFailure { err ->
                                errorMsg = err.message ?: "Kode OTP salah."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
                ) {
                    Text(if (isSubmitting) "Memeriksa..." else "Verifikasi", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { mfaChallenge = null }) { Text("Batal", color = TextSecondary) }
            }
        )
    }
}

@Composable
fun UsernameCheckTrailingIcon(
    isChecking: Boolean,
    isAvailable: Boolean?
) {
    when {
        isChecking -> {
            Box(
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(20.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            }
        }
        isAvailable == true -> {
            Box(
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Username tersedia",
                    tint = MintPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
        isAvailable == false -> {
            Box(
                modifier = Modifier
                    .padding(end = 12.dp)
                    .size(20.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Username sudah dipakai",
                    tint = Color(0xFFF87171),
                    modifier = Modifier.size(17.dp)
                )
            }
        }
    }
}

@Composable
fun PostLoginUsernameDialog(
    onSuccess: (String) -> Unit
) {
    var displayName by remember { mutableStateOf(NovelRepository.userProfile.name) }
    var usernameInput by remember { mutableStateOf("") }
    var isChecking by remember { mutableStateOf(false) }
    var isAvailable by remember { mutableStateOf<Boolean?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(usernameInput) {
        val clean = usernameInput.trim().removePrefix("@").lowercase()
        if (clean.length < 3) {
            isChecking = false
            isAvailable = null
            return@LaunchedEffect
        }
        isChecking = true
        isAvailable = null
        delay(350)
        val res = SupabaseSync.checkUsernameAvailable(clean, excludeSelf = true)
        isChecking = false
        isAvailable = res.getOrNull()
        if (isAvailable == false) {
            errorMsg = "Username sudah dipakai, pilih username lain."
        }
    }

    AlertDialog(
        onDismissRequest = {},
        containerColor = CardDark,
        title = {
            Text("Buat Username", color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Login berhasil! Silakan tentukan username unik kamu sebelum melanjutkan.",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                AuthInputField(
                    value = displayName,
                    onValueChange = { displayName = it; errorMsg = null },
                    placeholder = "Nama tampilan",
                    modifier = Modifier.fillMaxWidth()
                )
                AuthInputField(
                    value = usernameInput,
                    onValueChange = {
                        usernameInput = it.replace(" ", "").removePrefix("@").lowercase()
                        errorMsg = null
                    },
                    placeholder = "Username",
                    trailingIcon = {
                        UsernameCheckTrailingIcon(
                            isChecking = isChecking,
                            isAvailable = isAvailable
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, color = Color(0xFFF87171), fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting && !isChecking && isAvailable == true,
                onClick = {
                    isSubmitting = true
                    scope.launch {
                        val res = SupabaseSync.completeUsernameSetup(usernameInput, displayName)
                        isSubmitting = false
                        res.onSuccess {
                            onSuccess("Username berhasil dibuat!")
                        }.onFailure { err ->
                            errorMsg = err.message ?: "Gagal menyimpan username."
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)
            ) {
                Text(if (isSubmitting) "Menyimpan..." else "Simpan Username", fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun AuthInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                text = placeholder,
                color = TextMuted,
                fontSize = 13.sp
            )
        },
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        singleLine = true,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = InputBg,
            unfocusedContainerColor = InputBg,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            cursorColor = MintSecondary,
            focusedBorderColor = MintSecondary,
            unfocusedBorderColor = Color.Transparent
        )
    )
}

@Composable
private fun EyeIcon(visible: Boolean, tint: Color) {
    Canvas(modifier = Modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.08f, h * 0.5f)
            quadraticTo(w * 0.5f, h * 0.12f, w * 0.92f, h * 0.5f)
            quadraticTo(w * 0.5f, h * 0.88f, w * 0.08f, h * 0.5f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
        )
        drawCircle(
            color = tint,
            radius = w * 0.14f,
            center = Offset(w * 0.5f, h * 0.5f),
            style = Stroke(width = 1.5.dp.toPx())
        )
        if (!visible) {
            drawLine(
                color = tint,
                start = Offset(w * 0.18f, h * 0.82f),
                end = Offset(w * 0.82f, h * 0.18f),
                strokeWidth = 1.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }

}

@Composable
private fun GoogleLogo() {
    Canvas(modifier = Modifier.size(16.dp)) {
        val stroke = 3.dp.toPx()
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -150f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 150f,
            sweepAngle = 60f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 45f,
            sweepAngle = 105f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -45f,
            sweepAngle = 90f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.52f, size.height * 0.5f),
            end = Offset(size.width * 0.94f, size.height * 0.5f),
            strokeWidth = stroke,
            cap = StrokeCap.Butt
        )
    }
}

@Composable
private fun FacebookLogo() {
    Canvas(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
    ) {
        val w = size.width
        val h = size.height
        drawRect(color = Color(0xFF0866FF))
        val fPath = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.42f, h * 1.02f)
            lineTo(w * 0.42f, h * 0.62f)
            lineTo(w * 0.27f, h * 0.62f)
            lineTo(w * 0.27f, h * 0.46f)
            lineTo(w * 0.42f, h * 0.46f)
            lineTo(w * 0.42f, h * 0.35f)
            cubicTo(w * 0.42f, h * 0.20f, w * 0.51f, h * 0.13f, w * 0.65f, h * 0.13f)
            lineTo(w * 0.77f, h * 0.14f)
            lineTo(w * 0.77f, h * 0.28f)
            lineTo(w * 0.68f, h * 0.28f)
            cubicTo(w * 0.60f, h * 0.28f, w * 0.58f, h * 0.31f, w * 0.58f, h * 0.38f)
            lineTo(w * 0.58f, h * 0.46f)
            lineTo(w * 0.76f, h * 0.46f)
            lineTo(w * 0.72f, h * 0.62f)
            lineTo(w * 0.58f, h * 0.62f)
            lineTo(w * 0.58f, h * 1.02f)
            close()
        }
        drawPath(path = fPath, color = Color.White)
    }
}
