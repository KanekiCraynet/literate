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
import com.literate.novel.data.NovelRepository
import com.literate.novel.ui.theme.*

@Composable
fun AuthDialog(
    isSignUp: Boolean,
    onDismiss: () -> Unit,
    onSuccess: (message: String) -> Unit = {}
) {
    var signUpMode by remember(isSignUp) { mutableStateOf(isSignUp) }
    var firstName by remember { mutableStateOf("") }
    var lastName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var agreedTerms by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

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
                        text = if (signUpMode) "Create an account" else "Welcome back",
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
                        text = if (signUpMode) "Already have an account? " else "Don't have an account? ",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    Text(
                        text = if (signUpMode) "Log in" else "Sign up",
                        color = MintSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        textDecoration = TextDecoration.Underline,
                        modifier = Modifier.clickable {
                            signUpMode = !signUpMode
                            errorMsg = null
                        }
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                if (signUpMode) {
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
                }

                AuthInputField(
                    value = email,
                    onValueChange = { email = it; errorMsg = null },
                    placeholder = "Email",
                    modifier = Modifier.fillMaxWidth()
                )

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

                if (signUpMode) {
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

                if (errorMsg != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = errorMsg!!,
                        color = Color(0xFFF87171),
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                val canSubmit = !signUpMode || agreedTerms
                Button(
                    onClick = {
                        if (signUpMode && firstName.isBlank()) {
                            errorMsg = "First name is required."
                            return@Button
                        }
                        if (email.isBlank() || !email.contains("@")) {
                            errorMsg = "Please enter a valid email address."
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
                        if (signUpMode) {
                            val fullName = listOf(firstName.trim(), lastName.trim())
                                .filter { it.isNotBlank() }
                                .joinToString(" ")
                            NovelRepository.signUp(fullName, email)
                            onSuccess("Akun berhasil dibuat.")
                        } else {
                            NovelRepository.signIn(email)
                            onSuccess("Berhasil masuk.")
                        }
                        onDismiss()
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
                        text = if (signUpMode) "Create account" else "Log in",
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val targetEmail = if (email.contains("@")) email.trim() else "google.user@literate.app"
                            NovelRepository.signIn(targetEmail)
                            onSuccess("Berhasil masuk dengan Google.")
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ButtonDarkBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.Transparent,
                            contentColor = TextPrimary
                        )
                    ) {
                        GoogleLogo()
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Google", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    OutlinedButton(
                        onClick = {
                            val targetEmail = if (email.contains("@")) email.trim() else "facebook.user@literate.app"
                            NovelRepository.signIn(targetEmail)
                            onSuccess("Berhasil masuk dengan Facebook.")
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, ButtonDarkBorder),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color.Transparent,
                            contentColor = TextPrimary
                        )
                    ) {
                        FacebookLogo()
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Facebook", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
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
