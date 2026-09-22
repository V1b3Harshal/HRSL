package com.v1b3.hrsl.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v1b3.hrsl.core.security.AuthManager
import com.v1b3.hrsl.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun ActivationScreen(
    onActivated: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    var email by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var step by remember { mutableIntStateOf(0) } // 0 = Enter Email, 1 = Enter OTP
    var clerkFlowId by remember { mutableStateOf("") }
    var clientAuth by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("sign_up") }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var resendCooldown by remember { mutableIntStateOf(0) }
    var turnstileToken by remember { mutableStateOf<String?>(null) }

    // Resend countdown timer
    LaunchedEffect(resendCooldown) {
        if (resendCooldown > 0) {
            kotlinx.coroutines.delay(1000L)
            resendCooldown -= 1
        }
    }

    val deviceId = remember { AuthManager.getDeviceId(context) }
    val displayDeviceId = remember(deviceId) {
        if (deviceId.length > 16) "${deviceId.take(8)}...${deviceId.takeLast(8)}" else deviceId
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PitchBlack)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(CharcoalSurface)
                .border(1.dp, CharcoalBorder, RoundedCornerShape(20.dp))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Header Icon & Title
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(CharcoalElevated)
                    .border(1.dp, CrimsonRed.copy(alpha = 0.6f), RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (step == 0) Icons.Default.Email else Icons.Default.LockReset,
                    contentDescription = null,
                    tint = CrimsonRed,
                    modifier = Modifier.size(32.dp)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "HRSL",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = TextPrimary
                    )
                )
                Text(
                    text = if (step == 0) "SECURE EMAIL ACCESS" else "ENTER VERIFICATION CODE",
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 1.5.sp,
                        color = CrimsonRed,
                        fontWeight = FontWeight.Bold
                    )
                )
            }

            if (step == 0) {
                // --- Step 0: Enter Email Address ---
                Text(
                    text = "Enter your authentic Google Gmail account (@gmail.com). A 6-digit security code will be sent to your Gmail inbox.",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = TextSecondary,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                )

                OutlinedTextField(
                    value = email,
                    onValueChange = { input ->
                        email = input.trim()
                        errorMessage = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Email,
                            contentDescription = null,
                            tint = if (email.isNotBlank()) CrimsonRed else TextSecondary
                        )
                    },
                    label = { Text("Google Gmail (@gmail.com)", color = TextSecondary) },
                    placeholder = { Text("yourname@gmail.com", color = TextSecondary.copy(alpha = 0.5f)) },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = TextPrimary
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (email.isNotBlank() && !isLoading) {
                                val validationErr = AuthManager.validateGmail(email)
                                if (validationErr != null) {
                                    errorMessage = validationErr
                                    return@KeyboardActions
                                }
                                keyboardController?.hide()
                                isLoading = true
                                errorMessage = null
                                coroutineScope.launch {
                    val res = AuthManager.sendOtp(context, email, turnstileToken)
                                    isLoading = false
                                    when (res) {
                                        is AuthManager.OtpSendResult.Success -> {
                                            clerkFlowId = res.clerkFlowId
                                            clientAuth = res.clientAuth
                                            mode = res.mode
                                            step = 1
                                            resendCooldown = 60
                                            infoMessage = "Code sent to $email"
                                        }
                                        is AuthManager.OtpSendResult.Failure -> {
                                            errorMessage = res.message
                                        }
                                    }
                                }
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrimsonRed,
                        unfocusedBorderColor = CharcoalBorder,
                        cursorColor = CrimsonRed,
                        focusedContainerColor = CharcoalElevated,
                        unfocusedContainerColor = CharcoalElevated
                    ),
                    shape = RoundedCornerShape(12.dp)
                )

            // Cloudflare Turnstile Verification Widget
            Spacer(modifier = Modifier.height(14.dp))
            com.v1b3.hrsl.ui.components.TurnstileWidget(
                siteKey = com.v1b3.hrsl.core.security.EdgeSecurityConfig.TURNSTILE_SITE_KEY,
                onTokenReceived = { token ->
                    turnstileToken = token
                    errorMessage = null
                },
                onError = { err ->
                    errorMessage = "Verification error: $err"
                }
            )
            Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = {
                        val validationErr = AuthManager.validateGmail(email)
                        if (validationErr != null) {
                            errorMessage = validationErr
                            return@Button
                        }
                        if (resendCooldown > 0) {
                            errorMessage = "Please wait ${resendCooldown}s before requesting another code."
                            return@Button
                        }
                        keyboardController?.hide()
                        isLoading = true
                        errorMessage = null

                        coroutineScope.launch {
                    val res = AuthManager.sendOtp(context, email, turnstileToken)
                            isLoading = false
                            when (res) {
                                is AuthManager.OtpSendResult.Success -> {
                                    clerkFlowId = res.clerkFlowId
                                    clientAuth = res.clientAuth
                                    mode = res.mode
                                    step = 1
                                    resendCooldown = 60
                                    infoMessage = "Code sent to $email"
                                }
                                is AuthManager.OtpSendResult.Failure -> {
                                    errorMessage = res.message
                                }
                            }
                        }
                    },
                    enabled = !isLoading && email.isNotBlank() && resendCooldown == 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonRed,
                        contentColor = TextPrimary,
                        disabledContainerColor = CharcoalElevated
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = TextPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(imageVector = Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = if (resendCooldown > 0) "WAIT ${resendCooldown}S TO RESEND" else "SEND OTP CODE",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                            )
                        }
                    }
                }
            } else {
                // --- Step 1: Enter 6-digit OTP ---
                Text(
                    text = "Enter the 6-digit security code sent to\n${email.lowercase()}",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = TextSecondary,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                )

                OutlinedTextField(
                    value = otpCode,
                    onValueChange = { input ->
                        val filtered = input.filter { it.isDigit() }.take(6)
                        otpCode = filtered
                        errorMessage = null
                        if (filtered.length == 6 && !isLoading) {
                            keyboardController?.hide()
                            isLoading = true
                            coroutineScope.launch {
                                val res = AuthManager.verifyOtp(context, email, filtered, mode, clerkFlowId, clientAuth)
                                isLoading = false
                                when (res) {
                                    is AuthManager.ActivationResult.Success -> {
                                        Toast.makeText(context, "Welcome! Access granted.", Toast.LENGTH_SHORT).show()
                                        onActivated()
                                    }
                                    is AuthManager.ActivationResult.Failure -> {
                                        errorMessage = res.message
                                    }
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("6-Digit Code", color = TextSecondary) },
                    placeholder = { Text("123456", color = TextSecondary.copy(alpha = 0.5f)) },
                    textStyle = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        letterSpacing = 8.sp,
                        color = TextPrimary
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (otpCode.length == 6 && !isLoading) {
                                keyboardController?.hide()
                                isLoading = true
                                errorMessage = null
                                coroutineScope.launch {
                                    val res = AuthManager.verifyOtp(context, email, otpCode, mode, clerkFlowId, clientAuth)
                                    isLoading = false
                                    when (res) {
                                        is AuthManager.ActivationResult.Success -> {
                                            Toast.makeText(context, "Welcome! Access granted.", Toast.LENGTH_SHORT).show()
                                            onActivated()
                                        }
                                        is AuthManager.ActivationResult.Failure -> {
                                            errorMessage = res.message
                                        }
                                    }
                                }
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrimsonRed,
                        unfocusedBorderColor = CharcoalBorder,
                        cursorColor = CrimsonRed,
                        focusedContainerColor = CharcoalElevated,
                        unfocusedContainerColor = CharcoalElevated
                    ),
                    shape = RoundedCornerShape(12.dp)
                )

                Button(
                    onClick = {
                        if (otpCode.length < 6) {
                            errorMessage = "Please enter the complete 6-digit code."
                            return@Button
                        }
                        keyboardController?.hide()
                        isLoading = true
                        errorMessage = null

                        coroutineScope.launch {
                            val res = AuthManager.verifyOtp(context, email, otpCode, mode, clerkFlowId, clientAuth)
                            isLoading = false
                            when (res) {
                                is AuthManager.ActivationResult.Success -> {
                                    Toast.makeText(context, "Welcome! Access granted.", Toast.LENGTH_SHORT).show()
                                    onActivated()
                                }
                                is AuthManager.ActivationResult.Failure -> {
                                    errorMessage = res.message
                                }
                            }
                        }
                    },
                    enabled = !isLoading && otpCode.length == 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrimsonRed,
                        contentColor = TextPrimary,
                        disabledContainerColor = CharcoalElevated
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            color = TextPrimary,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(imageVector = Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text(
                                text = "VERIFY & ENTER",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.sp
                                )
                            )
                        }
                    }
                }

                // Security & Expiration notice
                Text(
                    text = "Security codes expire in 10 minutes. Only the most recently requested code is active.",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextSecondary.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    ),
                    modifier = Modifier.padding(horizontal = 8.dp)
                )

                // Resend and Back Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            step = 0
                            otpCode = ""
                            errorMessage = null
                            infoMessage = null
                        }
                    ) {
                        Text(
                            text = "← Change Email",
                            style = MaterialTheme.typography.labelMedium.copy(color = TextSecondary)
                        )
                    }

                    TextButton(
                        onClick = {
                            if (resendCooldown == 0 && !isLoading) {
                                isLoading = true
                                errorMessage = null
                                coroutineScope.launch {
                    val res = AuthManager.sendOtp(context, email, turnstileToken)
                                    isLoading = false
                                    when (res) {
                                        is AuthManager.OtpSendResult.Success -> {
                                            clerkFlowId = res.clerkFlowId
                                            clientAuth = res.clientAuth
                                            mode = res.mode
                                            resendCooldown = 60
                                            infoMessage = "New code sent to $email"
                                        }
                                        is AuthManager.OtpSendResult.Failure -> {
                                            errorMessage = res.message
                                        }
                                    }
                                }
                            }
                        },
                        enabled = resendCooldown == 0 && !isLoading
                    ) {
                        Text(
                            text = if (resendCooldown > 0) "Resend in ${resendCooldown}s" else "Resend Code",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (resendCooldown == 0) CrimsonRed else TextSecondary.copy(alpha = 0.5f)
                            )
                        )
                    }
                }
            }

            // Info / Success feedback
            AnimatedVisibility(
                visible = infoMessage != null && errorMessage == null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                infoMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall.copy(color = Color(0xFF4CAF50)),
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Error banner
            AnimatedVisibility(
                visible = errorMessage != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                errorMessage?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(CrimsonDark.copy(alpha = 0.2f))
                            .border(1.dp, CrimsonRed, RoundedCornerShape(8.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = CrimsonRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall.copy(color = TextPrimary)
                        )
                    }
                }
            }

            // Hardware Fingerprint Info
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PitchBlack)
                    .clickable {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = ClipData.newPlainText("Device ID", deviceId)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Device fingerprint copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "DEVICE: $displayDeviceId",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        color = TextSecondary
                    )
                )
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy ID",
                    tint = TextSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
fun BannedScreen(reason: String) {
    val context = LocalContext.current
    val deviceId = remember { AuthManager.getDeviceId(context) }
    val displayDeviceId = remember(deviceId) {
        if (deviceId.length > 16) "${deviceId.take(8)}...${deviceId.takeLast(8)}" else deviceId
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PitchBlack)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(CharcoalSurface)
                .border(1.dp, CrimsonRed, RoundedCornerShape(16.dp))
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(CrimsonDark.copy(alpha = 0.2f))
                    .border(2.dp, CrimsonRed, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = null,
                    tint = CrimsonRed,
                    modifier = Modifier.size(40.dp)
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "ACCESS SUSPENDED",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp,
                        color = CrimsonRed
                    )
                )
                Text(
                    text = "SECURITY POLICY ENFORCEMENT",
                    style = MaterialTheme.typography.labelSmall.copy(
                        letterSpacing = 1.sp,
                        color = TextSecondary
                    )
                )
            }

            Text(
                text = reason.ifBlank { "This device or license has been revoked by administration." },
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = TextPrimary,
                    textAlign = TextAlign.Center
                )
            )

            Text(
                text = "If you believe this is in error, contact the app owner with your device fingerprint.",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            )

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(PitchBlack)
                    .clickable {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = ClipData.newPlainText("Device ID", deviceId)
                        clipboard?.setPrimaryClip(clip)
                        Toast.makeText(context, "Device fingerprint copied", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Fingerprint,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Device: $displayDeviceId",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        color = TextSecondary
                    )
                )
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy",
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun AuthLoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PitchBlack),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            CircularProgressIndicator(
                color = CrimsonRed,
                modifier = Modifier.size(40.dp),
                strokeWidth = 3.dp
            )
            Text(
                text = "VERIFYING SECURITY GATEWAY...",
                style = MaterialTheme.typography.labelMedium.copy(
                    letterSpacing = 2.sp,
                    color = TextSecondary,
                    fontWeight = FontWeight.Bold
                )
            )
        }
    }
}

@Composable
fun AuthErrorScreen(
    message: String,
    onRetry: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PitchBlack)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(CharcoalSurface)
                .border(1.dp, CharcoalBorder, RoundedCornerShape(16.dp))
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WifiOff,
                contentDescription = null,
                tint = CrimsonRed,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = "CONNECTION ERROR",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary
                )
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = TextSecondary,
                    textAlign = TextAlign.Center
                )
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = CrimsonRed,
                    contentColor = TextPrimary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("RETRY CONNECTION")
            }
        }
    }
}
