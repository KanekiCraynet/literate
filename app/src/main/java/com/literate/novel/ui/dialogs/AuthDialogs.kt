package com.literate.novel.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.literate.novel.data.AuthOutcome
import androidx.lifecycle.viewmodel.compose.viewModel
import com.literate.novel.ui.viewmodel.AuthViewModel
import com.literate.novel.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AuthDialog(
    isSignUp: Boolean,
    onDismiss: () -> Unit,
    onSuccess: (message: String) -> Unit = {}
) {
    val viewModel: AuthViewModel = viewModel()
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
    // Per-field validation errors, shown as supporting text under
    // the offending field (and announced via semantics error()),
    // instead of one unassociated line at the bottom.
    var fieldErrors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    fun clearFieldError(field: String) {
        if (field in fieldErrors) fieldErrors = fieldErrors - field
        errorMsg = null
    }
    // Browser-OAuth recovery is offered after a configured Google
    // sign-in fails; keyed on state, not on the message wording.
    var googleFailed by remember { mutableStateOf(false) }
    var infoMsg by remember { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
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
                googleFailed = true
                errorMsg = "Masuk dengan Google gagal. Coba lagi."
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val authRes = viewModel.signInWithGoogleIdToken(idToken, null)
                isSubmitting = false
                authRes.onSuccess { needsUser ->
                    onDismiss()
                    if (!needsUser) onSuccess("Berhasil masuk dengan Google!")
                }.onFailure { err ->
                    googleFailed = true
                    errorMsg = err.message ?: "Gagal masuk dengan Google."
                }
            }
        } catch (e: com.google.android.gms.common.api.ApiException) {
            isSubmitting = false
            googleFailed = e.statusCode !=
                com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes.SIGN_IN_CANCELLED
            errorMsg = when (e.statusCode) {
                com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes.SIGN_IN_CANCELLED ->
                    "Login Google dibatalkan."
                10 -> "Masuk dengan Google gagal. Coba lagi nanti."
                12500 ->
                    "Masuk dengan Google gagal. Coba lagi nanti."
                else ->
                    "Masuk dengan Google gagal. Coba lagi."
            }
        } catch (e: Exception) {
            isSubmitting = false
            googleFailed = true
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
        val res = viewModel.checkUsernameAvailable(clean, excludeSelf = false)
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
            shape = MaterialTheme.shapes.large,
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
                    Column(modifier = Modifier.weight(1f)) {
                        // Midnight Library wordmark, same eyebrow as
                        // the guest profile prompt.
                        Text(
                            text = "\u2726 MIDNIGHT LIBRARY",
                            color = MintPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = when {
                                forgotPasswordMode -> "Atur Ulang Kata Sandi"
                                signUpMode -> "Buat Akun"
                                else -> "Selamat Datang Kembali"
                            },
                            color = TextPrimary,
                            fontFamily = FontFamily.Serif,
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = "Tutup"; role = Role.Button }
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = when {
                            forgotPasswordMode -> "Ingat kata sandimu? "
                            signUpMode -> "Sudah punya akun? "
                            else -> "Belum punya akun? "
                        },
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    Text(
                        text = when {
                            forgotPasswordMode -> "Kembali masuk"
                            signUpMode -> "Masuk"
                            else -> "Daftar"
                        },
                        color = MintPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                            .semantics { role = Role.Button }
                            .clickable {
                            if (forgotPasswordMode) {
                                forgotPasswordMode = false
                            } else {
                                signUpMode = !signUpMode
                            }
                            errorMsg = null
                            fieldErrors = emptyMap()
                            googleFailed = false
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
                            onValueChange = { firstName = it; clearFieldError("firstName") },
                            label = "Nama depan",
                            placeholder = "Nama depan",
                            errorText = fieldErrors["firstName"],
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Words,
                                imeAction = ImeAction.Next
                            ),
                            autofillContentType = ContentType.PersonFirstName,
                            modifier = Modifier.weight(1f)
                        )
                        AuthInputField(
                            value = lastName,
                            onValueChange = { lastName = it; clearFieldError("lastName") },
                            label = "Nama belakang",
                            placeholder = "Nama belakang",
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Words,
                                imeAction = ImeAction.Next
                            ),
                            autofillContentType = ContentType.PersonLastName,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    AuthInputField(
                        value = username,
                        onValueChange = {
                            username = it.replace(" ", "").removePrefix("@").lowercase()
                            clearFieldError("username")
                        },
                        label = "Username",
                        placeholder = "username",
                        errorText = fieldErrors["username"] ?: when (isUsernameAvailable) {
                            true -> "Username tersedia."
                            false -> "Username sudah dipakai."
                            null -> null
                        },
                        isError = fieldErrors["username"] != null ||
                            isUsernameAvailable == false,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next
                        ),
                        autofillContentType = ContentType.Username,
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
                    onValueChange = {
                        email = it
                        clearFieldError("email")
                        infoMsg = null
                    },
                    label = when {
                        forgotPasswordMode -> "Email terdaftar"
                        signUpMode -> "Email"
                        else -> "Email atau username"
                    },
                    placeholder = when {
                        forgotPasswordMode -> "nama@email.com"
                        signUpMode -> "nama@email.com"
                        else -> "Email atau username"
                    },
                    errorText = fieldErrors["email"],
                    keyboardOptions = KeyboardOptions(
                        // Sign-in also accepts a username, so the
                        // plain text keyboard there; email keyboard
                        // where only an email is valid.
                        keyboardType = if (signUpMode || forgotPasswordMode) {
                            KeyboardType.Email
                        } else {
                            KeyboardType.Text
                        },
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = if (forgotPasswordMode) ImeAction.Done else ImeAction.Next
                    ),
                    autofillContentType = if (signUpMode || forgotPasswordMode) {
                        ContentType.EmailAddress
                    } else {
                        ContentType.Username
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (!forgotPasswordMode) {
                    Spacer(modifier = Modifier.height(12.dp))

                    AuthInputField(
                        value = password,
                        onValueChange = { password = it; clearFieldError("password") },
                        label = "Kata sandi",
                        placeholder = "Kata sandi",
                        errorText = fieldErrors["password"],
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done
                        ),
                        autofillContentType = if (signUpMode) {
                            ContentType.NewPassword
                        } else {
                            ContentType.Password
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Box(
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .size(48.dp)
                                    .semantics {
                                        contentDescription =
                                            if (showPassword) "Sembunyikan kata sandi" else "Tampilkan kata sandi"
                                        role = Role.Button
                                    }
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
                                color = MintPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .wrapContentHeight(Alignment.CenterVertically)
                                    .padding(horizontal = 8.dp)
                                    .semantics { role = Role.Button }
                                    .clickable {
                                    forgotPasswordMode = true
                                    errorMsg = null
                                    fieldErrors = emptyMap()
                                    googleFailed = false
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
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Setuju dengan syarat dan ketentuan"
                            }
                            .toggleable(
                                value = agreedTerms,
                                role = Role.Checkbox,
                                onValueChange = {
                                    agreedTerms = it
                                    clearFieldError("terms")
                                }
                            )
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
                                    contentDescription = "Terpilih",
                                    tint = Color.Black,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        // Plain consent text: there is no terms
                        // document to link to, so nothing here is
                        // styled or announced as a link.
                        Text(
                            text = "Saya menyetujui syarat dan ketentuan Literate.",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                fieldErrors["terms"]?.let { termsError ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = termsError,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        }
                    )
                }

                if (infoMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = infoMsg!!,
                        color = MintPrimary,
                        fontSize = 12.sp,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        }
                    )
                }

                if (errorMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = errorMsg!!,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        }
                    )
                    if (googleFailed) {
                        TextButton(
                            onClick = {
                                val oauthUri = android.net.Uri.parse(viewModel.buildOAuthUrl("google"))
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
                                text = "Masuk Google via browser",
                                color = MintPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Always tappable (except while submitting) so validation can
                // explain what is missing under its field instead of a
                // silently disabled button.
                val canSubmit = !isSubmitting
                Button(
                    onClick = {
                        googleFailed = false
                        if (forgotPasswordMode) {
                            if (email.isBlank() || !email.contains("@")) {
                                fieldErrors = mapOf(
                                    "email" to "Masukkan alamat email yang valid."
                                )
                                return@Button
                            }
                            if (viewModel.isConfigured) {
                                isSubmitting = true
                                scope.launch {
                                    val res = viewModel.sendPasswordReset(email)
                                    isSubmitting = false
                                    res.onSuccess { msg ->
                                        infoMsg = msg
                                        errorMsg = null
                                    }.onFailure { err ->
                                        errorMsg = err.message ?: "Gagal mengirim link reset."
                                    }
                                }
                            } else {
                                infoMsg = "Pengiriman link reset belum tersedia saat ini. Coba lagi nanti."
                            }
                            return@Button
                        }
                        // Collect every field error at once so each
                        // message lands under its own field.
                        val errors = mutableMapOf<String, String>()
                        if (signUpMode && firstName.isBlank()) {
                            errors["firstName"] = "Nama depan wajib diisi."
                        }
                        if (signUpMode && username.trim().removePrefix("@").length < 3) {
                            errors["username"] = "Username minimal 3 karakter."
                        } else if (signUpMode && isUsernameAvailable == false) {
                            errors["username"] = "Username sudah dipakai."
                        }
                        if (signUpMode && (email.isBlank() || !email.contains("@"))) {
                            errors["email"] = "Masukkan alamat email yang valid."
                        }
                        if (!signUpMode && email.isBlank()) {
                            errors["email"] = "Masukkan email atau username."
                        }
                        if (password.length < 6) {
                            errors["password"] = "Kata sandi minimal 6 karakter."
                        }
                        if (signUpMode && !agreedTerms) {
                            errors["terms"] =
                                "Centang persetujuan untuk melanjutkan."
                        }
                        if (errors.isNotEmpty()) {
                            fieldErrors = errors
                            return@Button
                        }
                        fieldErrors = emptyMap()
                        val cleanUser = username.trim().removePrefix("@").lowercase()
                        if (viewModel.isConfigured) {
                            isSubmitting = true
                            scope.launch {
                                val res = if (signUpMode) {
                                    val fullName = listOf(firstName.trim(), lastName.trim())
                                        .filter { it.isNotBlank() }
                                        .joinToString(" ")
                                    viewModel.signUp(fullName, cleanUser, email, password)
                                } else {
                                    viewModel.signIn(email, password)
                                }
                                isSubmitting = false
                                res.onSuccess { outcome ->
                                    when (outcome) {
                                        is AuthOutcome.Success -> {
                                            if (signUpMode) {
                                                if (viewModel.hasSession) {
                                                    viewModel.signUpLocal(cleanUser, email, listOf(firstName.trim(), lastName.trim()).filter { it.isNotBlank() }.joinToString(" "))
                                                    onSuccess(outcome.message)
                                                    onDismiss()
                                                } else {
                                                    infoMsg = outcome.message
                                                    errorMsg = null
                                                    googleFailed = false
                                                    signUpMode = false
                                                }
                                            } else {
                                                viewModel.signInLocal(email)
                                                onSuccess(outcome.message)
                                                onDismiss()
                                            }
                                        }
                                    }
                                }.onFailure { err ->
                                    errorMsg = err.message ?: "Autentikasi gagal."
                                }
                            }
                        } else {
                            if (signUpMode) {
                                if (viewModel.isLocalUsernameTaken(cleanUser)) {
                                    fieldErrors = mapOf(
                                        "username" to
                                            "Username sudah dipakai, pilih username lain."
                                    )
                                    return@Button
                                }
                                val fullName = listOf(firstName.trim(), lastName.trim())
                                    .filter { it.isNotBlank() }
                                    .joinToString(" ")
                                viewModel.signUpLocal(cleanUser, email, fullName)
                                onSuccess("Akun berhasil dibuat.")
                            } else {
                                viewModel.signInLocal(email)
                                onSuccess("Berhasil masuk.")
                            }
                            onDismiss()
                        }
                    },
                    enabled = canSubmit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MintPrimary,
                        contentColor = BgDark,
                        disabledContainerColor = MintPrimary.copy(alpha = 0.35f),
                        disabledContentColor = BgDark.copy(alpha = 0.6f)
                    )
                ) {
                    Text(
                        text = when {
                            isSubmitting -> "Memproses..."
                            forgotPasswordMode -> "Kirim Tautan Reset"
                            signUpMode -> "Buat Akun"
                            else -> "Masuk"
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
                        text = when {
                            forgotPasswordMode -> "atau masuk dengan"
                            signUpMode -> "atau daftar dengan"
                            else -> "atau masuk dengan"
                        },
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
                        if (!viewModel.isConfigured) {
                            googleFailed = false
                            errorMsg = "Masuk dengan Google belum tersedia saat ini. Gunakan email dan kata sandi."
                        } else if (com.literate.novel.BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()) {
                            isSubmitting = true
                            errorMsg = null
                            googleFailed = false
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
                            val oauthUri = android.net.Uri.parse(viewModel.buildOAuthUrl("google"))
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
                        .heightIn(min = 48.dp),
                    shape = MaterialTheme.shapes.medium,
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
                        text = "Lanjut dengan Google",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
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
                    tint = MaterialTheme.colorScheme.error,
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
    val viewModel: AuthViewModel = viewModel()
    var displayName by remember {
        mutableStateOf(viewModel.currentProfileName())
    }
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
        val res = viewModel.checkUsernameAvailable(clean, excludeSelf = true)
        isChecking = false
        isAvailable = res.getOrNull()
        if (isAvailable == false) {
            errorMsg = "Username sudah dipakai, pilih username lain."
        }
    }

    AlertDialog(
        onDismissRequest = {},
        containerColor = CardDark,
        shape = MaterialTheme.shapes.large,
        title = {
            Column {
                Text(
                    text = "\u2726 MIDNIGHT LIBRARY",
                    color = MintPrimary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "Buat Username",
                    color = TextPrimary,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Berhasil masuk! Tentukan username unik kamu sebelum melanjutkan.",
                    color = TextSecondary,
                    fontSize = 12.sp
                )
                AuthInputField(
                    value = displayName,
                    onValueChange = { displayName = it; errorMsg = null },
                    label = "Nama tampilan",
                    placeholder = "Nama tampilan",
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next
                    ),
                    autofillContentType = ContentType.PersonFullName,
                    modifier = Modifier.fillMaxWidth()
                )
                AuthInputField(
                    value = usernameInput,
                    onValueChange = {
                        usernameInput = it.replace(" ", "").removePrefix("@").lowercase()
                        errorMsg = null
                    },
                    label = "Username",
                    placeholder = "username",
                    errorText = errorMsg ?: when (isAvailable) {
                        true -> "Username tersedia."
                        false -> "Username sudah dipakai."
                        null -> null
                    },
                    isError = errorMsg != null || isAvailable == false,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    autofillContentType = ContentType.Username,
                    trailingIcon = {
                        UsernameCheckTrailingIcon(
                            isChecking = isChecking,
                            isAvailable = isAvailable
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting && !isChecking && isAvailable == true,
                onClick = {
                    isSubmitting = true
                    scope.launch {
                        val res = viewModel.completeUsernameSetup(usernameInput, displayName)
                        isSubmitting = false
                        res.onSuccess {
                            onSuccess("Username berhasil dibuat!")
                        }.onFailure { err ->
                            errorMsg = err.message ?: "Gagal menyimpan username."
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MintPrimary,
                    contentColor = BgDark,
                    disabledContainerColor = MintPrimary.copy(alpha = 0.35f),
                    disabledContentColor = BgDark.copy(alpha = 0.6f)
                )
            ) {
                Text(if (isSubmitting) "Menyimpan..." else "Simpan Username", fontWeight = FontWeight.Bold)
            }
        }
    )
}

/**
 * Midnight Library text field: persistent Indonesian label (not
 * placeholder-only), theme control radius, mint focus, and the
 * error as supporting text tied to the field both visually and
 * via semantics error() for screen readers. Callers pass the
 * keyboard type and autofill content type for their field.
 */
@Composable
private fun AuthInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    errorText: String? = null,
    isError: Boolean = errorText != null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    autofillContentType: ContentType? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = {
            Text(
                text = label,
                fontSize = 13.sp
            )
        },
        placeholder = {
            Text(
                text = placeholder,
                color = TextMuted,
                fontSize = 13.sp
            )
        },
        supportingText = errorText?.let { msg ->
            {
                Text(
                    text = msg,
                    color = if (isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MintPrimary
                    },
                    fontSize = 12.sp
                )
            }
        },
        isError = isError,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.semantics {
            if (autofillContentType != null) {
                contentType = autofillContentType
            }
            if (isError && errorText != null) {
                error(errorText)
            }
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = InputBg,
            unfocusedContainerColor = InputBg,
            errorContainerColor = InputBg,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            errorTextColor = TextPrimary,
            cursorColor = MintPrimary,
            errorCursorColor = MaterialTheme.colorScheme.error,
            focusedBorderColor = MintPrimary,
            unfocusedBorderColor = CardBorder,
            errorBorderColor = MaterialTheme.colorScheme.error,
            focusedLabelColor = MintPrimary,
            unfocusedLabelColor = TextSecondary,
            errorLabelColor = MaterialTheme.colorScheme.error,
            focusedSupportingTextColor = MintPrimary,
            unfocusedSupportingTextColor = TextSecondary,
            errorSupportingTextColor = MaterialTheme.colorScheme.error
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
