package com.v1b3.hrsl.core.security

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-bound Edge Authentication & Access Control Manager.
 *
 * Enforces cryptographic hardware fingerprinting, SSL-pinned session validation against
 * the Cloudflare Edge API, and encrypted Android KeyStore persistence for credentials.
 */
object AuthManager {
    private const val TAG = "AuthManager"
    private const val PREFS_NAME = "hrsl_secure_auth_vault"
    private const val KEY_ALIAS = "hrsl_vault_master_key_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH = 128
    private const val GCM_IV_LENGTH = 12

    private const val PREF_TOKEN = "enc_session_token"
    private const val PREF_KEY = "enc_license_key"
    private const val PREF_ROLE = "enc_user_role"
    private const val PREF_EXPIRES = "pref_expires_at"
    private const val PREF_LAST_VERIFIED = "pref_last_verified"

    // Offline tolerance window: 24 hours (shortened from 48h)
    private const val OFFLINE_GRACE_PERIOD_MS = 24L * 60 * 60 * 1000

    sealed class AuthState {
        object Loading : AuthState()
        data class Authenticated(val role: String, val expiresAt: Long?, val licenseKey: String) : AuthState()
        object Unauthenticated : AuthState()
        data class Banned(val reason: String) : AuthState()
        data class Error(val message: String) : AuthState()
    }

    sealed class ActivationResult {
        data class Success(val role: String, val expiresAt: Long?) : ActivationResult()
        data class Failure(val code: String, val message: String) : ActivationResult()
    }

    sealed class OtpSendResult {
        data class Success(val mode: String, val clerkFlowId: String, val clientAuth: String, val message: String) : OtpSendResult()
        data class Failure(val code: String, val message: String) : OtpSendResult()
    }

    private val _authState = MutableStateFlow<AuthState>(AuthState.Loading)
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val httpClient by lazy {
        EdgeSecurityConfig.createPinnedClient(connectTimeoutSec = 8, readTimeoutSec = 15)
    }

    @Volatile
    private var cachedToken: String? = null

    fun isAuthenticated(): Boolean {
        return _authState.value is AuthState.Authenticated
    }
    /**
     * Retrieves the decrypted session token from memory or secure Android KeyStore vault.
     */
    fun getSessionToken(context: Context = com.v1b3.hrsl.HrslApplication.instance): String? {
        val cached = cachedToken
        if (!cached.isNullOrBlank()) return cached
        val token = getEncryptedString(context, PREF_TOKEN)
        cachedToken = token
        return token
    }

    /**
     * Computes deterministic, irreversible hardware fingerprint hash.
     * Raw identifiers never leave the device.
     */
    fun getDeviceId(context: Context = com.v1b3.hrsl.HrslApplication.instance): String {
        return try {
            val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "UNKNOWN"
            val raw = buildString {
                append("HRSL_HW_SALT_v1:")
                append(androidId).append(":")
                append(Build.BOARD).append(":")
                append(Build.BRAND).append(":")
                append(Build.DEVICE).append(":")
                append(Build.HARDWARE).append(":")
                append(Build.MANUFACTURER).append(":")
                append(Build.MODEL)
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val hash = digest.digest(raw.toByteArray(StandardCharsets.UTF_8))
            hash.joinToString("") { "%02x".format(it) }
        } catch (e: Throwable) {
            Log.e(TAG, "Failed computing hardware fingerprint", e)
            "device_fallback_${Build.MODEL.hashCode()}"
        }
    }

    /**
     * Initializes authentication state asynchronously on startup.
     */
    fun init(context: Context) {
        CoroutineScope(Dispatchers.IO).launch {
            checkAuth(context.applicationContext)
        }
    }

    /**
     * Validates existing session credentials against Cloudflare Edge.
     */
    suspend fun checkAuth(context: Context): AuthState = withContext(Dispatchers.IO) {
        _authState.value = AuthState.Loading

        val token = getEncryptedString(context, PREF_TOKEN)
        val licenseKey = getEncryptedString(context, PREF_KEY)
        val cachedRole = getEncryptedString(context, PREF_ROLE) ?: "user"
        val cachedExpiresAt = getLong(context, PREF_EXPIRES)
        val lastVerified = getLong(context, PREF_LAST_VERIFIED)

        if (token.isNullOrBlank() || licenseKey.isNullOrBlank()) {
            _authState.value = AuthState.Unauthenticated
            return@withContext AuthState.Unauthenticated
        }

        val deviceId = getDeviceId(context)
        val verifyUrl = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/verify"

        try {
            val jsonPayload = JSONObject().apply {
                put("token", token)
                put("deviceId", deviceId)
            }

            val request = Request.Builder()
                .url(verifyUrl)
                .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Authorization", "Bearer $token")
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                val json = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("valid", false)) {
                    val role = json.optString("role", cachedRole)
                    val expiresAt = if (json.has("expiresAt") && !json.isNull("expiresAt")) {
                        json.optLong("expiresAt")
                    } else null
            // Persist updated state and rolling refreshed session token
            val refreshedToken = json.optString("token", "")
            if (refreshedToken.isNotBlank()) {
                saveEncryptedString(context, PREF_TOKEN, refreshedToken)
            }
            saveEncryptedString(context, PREF_ROLE, role)
            if (expiresAt != null) saveLong(context, PREF_EXPIRES, expiresAt)
            saveLong(context, PREF_LAST_VERIFIED, System.currentTimeMillis())
                    val auth = AuthState.Authenticated(role, expiresAt, licenseKey)
                    _authState.value = auth
                    return@withContext auth
                }

                val code = json.optString("code", "")
                val errorMsg = json.optString("error", "Access denied")
                val reason = json.optString("reason", errorMsg)

                when (code) {
                    "DEVICE_BANNED" -> {
                        clearVault(context)
                        val banned = AuthState.Banned(reason)
                        _authState.value = banned
                        return@withContext banned
                    }
                    "KEY_BANNED" -> {
                        clearVault(context)
                        val banned = AuthState.Banned("License key has been suspended: $reason")
                        _authState.value = banned
                        return@withContext banned
                    }
                    "KEY_EXPIRED" -> {
                        clearVault(context)
                        _authState.value = AuthState.Unauthenticated
                        return@withContext AuthState.Unauthenticated
                    }
                    "DEVICE_MISMATCH", "TOKEN_INVALID", "KEY_NOT_FOUND" -> {
                        clearVault(context)
                        _authState.value = AuthState.Unauthenticated
                        return@withContext AuthState.Unauthenticated
                    }
                    else -> {
                        // Unrecognized error response from server
                        clearVault(context)
                        _authState.value = AuthState.Unauthenticated
                        return@withContext AuthState.Unauthenticated
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Network verification failed: ${e.message}")
            val now = System.currentTimeMillis()
            // Check offline grace window
            if (lastVerified > 0 && (now - lastVerified) < OFFLINE_GRACE_PERIOD_MS) {
                Log.i(TAG, "Offline grace period granted (${(now - lastVerified) / 1000 / 60} min elapsed)")
                val auth = AuthState.Authenticated(cachedRole, cachedExpiresAt, licenseKey)
                _authState.value = auth
                return@withContext auth
            } else {
                val err = AuthState.Error("Network offline: Unable to verify session. Connect to internet and retry.")
                _authState.value = err
                return@withContext err
            }
        }
    }

    /**
     * Activates a license key on this hardware device.
     */
    suspend fun activate(context: Context, key: String): ActivationResult = withContext(Dispatchers.IO) {
        val trimmedKey = key.trim().uppercase()
        if (trimmedKey.isEmpty()) {
            return@withContext ActivationResult.Failure("EMPTY_KEY", "Please enter a license key.")
        }

        val deviceId = getDeviceId(context)
        val activateUrl = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/activate"

        try {
            val jsonPayload = JSONObject().apply {
                put("licenseKey", trimmedKey)
                put("deviceId", deviceId)
                put("deviceMeta", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            }

            val request = Request.Builder()
                .url(activateUrl)
                .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                val json = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("success", false)) {
                    val token = json.getString("token")
                    val role = json.optString("role", "user")
                    val expiresAt = if (json.has("expiresAt") && !json.isNull("expiresAt")) {
                        json.optLong("expiresAt")
                    } else null

                    // Persist credentials securely
                    saveEncryptedString(context, PREF_TOKEN, token)
                    saveEncryptedString(context, PREF_KEY, trimmedKey)
                    saveEncryptedString(context, PREF_ROLE, role)
                    if (expiresAt != null) saveLong(context, PREF_EXPIRES, expiresAt)
                    saveLong(context, PREF_LAST_VERIFIED, System.currentTimeMillis())

                    _authState.value = AuthState.Authenticated(role, expiresAt, trimmedKey)
                    return@withContext ActivationResult.Success(role, expiresAt)
                }

                val code = json.optString("code", "ERROR_${response.code}")
                val message = json.optString("error", "Activation failed. Status: ${response.code}")

                if (code == "DEVICE_BANNED") {
                    _authState.value = AuthState.Banned(json.optString("reason", message))
                }

                return@withContext ActivationResult.Failure(code, message)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Activation request failed", e)
            return@withContext ActivationResult.Failure("NETWORK_ERROR", e.message ?: "Failed to connect to edge authentication servers.")
        }
    }

    /**
     * Exchanges a verified Clerk session/user token with backend.hprime.xyz for hardware-bound VIP access.
     */
    suspend fun exchangeClerk(context: Context, clerkToken: String, referralCode: String? = null): ActivationResult = withContext(Dispatchers.IO) {
        val trimmedToken = clerkToken.trim()
        if (trimmedToken.isEmpty()) {
            return@withContext ActivationResult.Failure("EMPTY_TOKEN", "Clerk authentication token missing.")
        }

        val deviceId = getDeviceId(context)
        val exchangeUrl = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/clerk-exchange"

        try {
            val jsonPayload = JSONObject().apply {
                put("clerkToken", trimmedToken)
                put("deviceId", deviceId)
                if (!referralCode.isNullOrBlank()) {
                    put("referralCode", referralCode.trim().uppercase())
                }
            }

            val request = Request.Builder()
                .url(exchangeUrl)
                .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                val json = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("success", false)) {
                    val token = json.getString("token")
                    val role = json.optString("role", "vip")
                    val licenseKey = json.optString("licenseKey", "CLERK_VIP")
                    val expiresAt = if (json.has("expiresAt") && !json.isNull("expiresAt")) {
                        json.optLong("expiresAt")
                    } else null

                    // Persist credentials securely
                    saveEncryptedString(context, PREF_TOKEN, token)
                    saveEncryptedString(context, PREF_KEY, licenseKey)
                    saveEncryptedString(context, PREF_ROLE, role)
                    if (expiresAt != null) saveLong(context, PREF_EXPIRES, expiresAt)
                    saveLong(context, PREF_LAST_VERIFIED, System.currentTimeMillis())

                    val auth = AuthState.Authenticated(role, expiresAt, licenseKey)
                    _authState.value = auth
                    return@withContext ActivationResult.Success(role, expiresAt)
                }

                val code = json.optString("code", "ERROR_${response.code}")
                val message = json.optString("error", "VIP Activation failed. Status: ${response.code}")

                if (code == "DEVICE_BANNED" || code == "ACCOUNT_BANNED") {
                    _authState.value = AuthState.Banned(json.optString("reason", message))
                }

                return@withContext ActivationResult.Failure(code, message)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Clerk exchange request failed", e)
            return@withContext ActivationResult.Failure("NETWORK_ERROR", e.message ?: "Failed connecting to authentication servers.")
        }
    }

    /**
     * Validates authentic Google Gmail accounts and rejects dot tricks or plus-aliases.
     */
    fun validateGmail(email: String): String? {
        val trimmed = email.trim().lowercase()
        if (trimmed.isBlank()) return "Please enter your Gmail address."
        val parts = trimmed.split("@")
        if (parts.size != 2) return "Invalid email address format."
        val username = parts[0]
        val domain = parts[1]
        if (domain != "gmail.com" && domain != "googlemail.com") {
            return "Only authentic Google Gmail accounts (@gmail.com) are permitted."
        }
        if (username.contains("+")) {
            return "Gmail plus-aliases (+tag) are not permitted. Please enter your authentic Gmail without '+'."
        }
        if (username.contains("..") || username.startsWith(".") || username.endsWith(".")) {
            return "Invalid Gmail address: dots cannot be consecutive or at the edges."
        }
        if (!Regex("^[a-z0-9.]+$").matches(username)) {
            return "Gmail usernames can only contain letters, numbers, and periods."
        }
        val stripped = username.replace(".", "")
        if (stripped.length < 6 || stripped.length > 30) {
            return "Authentic Gmail usernames must be between 6 and 30 characters."
        }
        val dotCount = username.count { it == '.' }
        val hasSingleCharSegments = Regex("(?:^|\\.)[a-z0-9](?:\\.|$)").containsMatchIn(username)
        if (dotCount > 2 || (dotCount >= 2 && hasSingleCharSegments)) {
            return "Tricked Gmail addresses with dot patterns are not permitted. Please enter your authentic Gmail address."
        }
        return null
    }

    /**
     * Dispatches a 6-digit Email OTP via the Edge API & Clerk.
     */
    suspend fun sendOtp(context: Context, email: String, turnstileToken: String? = null): OtpSendResult = withContext(Dispatchers.IO) {
        val trimmedEmail = email.trim().lowercase()
        val err = validateGmail(trimmedEmail)
        if (err != null) {
            return@withContext OtpSendResult.Failure("INVALID_GMAIL", err)
        }

        val deviceId = getDeviceId(context)
        val otpUrl = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/otp/send"

        try {
            val jsonPayload = JSONObject().apply {
                put("email", trimmedEmail)
                put("deviceId", deviceId)
                put("deviceMeta", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                if (!turnstileToken.isNullOrBlank()) {
                    put("turnstileToken", turnstileToken)
                }
            }

            val request = Request.Builder()
                .url(otpUrl)
                .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                val json = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("success", false)) {
                    val mode = json.optString("mode", "sign_up")
                    val clerkFlowId = json.getString("clerkFlowId")
                    val clientAuth = json.optString("clientAuth", "")
                    val message = json.optString("message", "Verification code sent.")
                    return@withContext OtpSendResult.Success(mode, clerkFlowId, clientAuth, message)
                }

                val code = json.optString("code", "ERROR_${response.code}")
                val message = json.optString("error", "Failed to send verification code.")
                return@withContext OtpSendResult.Failure(code, message)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "sendOtp failed", e)
            return@withContext OtpSendResult.Failure("NETWORK_ERROR", e.message ?: "Network error connecting to authentication server.")
        }
    }

    /**
     * Verifies the 6-digit Email OTP, provisions the session, and binds this hardware device.
     */
    suspend fun verifyOtp(
        context: Context,
        email: String,
        code: String,
        mode: String,
        clerkFlowId: String,
        clientAuth: String
    ): ActivationResult = withContext(Dispatchers.IO) {
        val trimmedCode = code.trim()
        if (trimmedCode.length < 6) {
            return@withContext ActivationResult.Failure("INVALID_CODE", "Please enter the full 6-digit code.")
        }

        val deviceId = getDeviceId(context)
        val verifyUrl = "https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/otp/verify"

        try {
            val jsonPayload = JSONObject().apply {
                put("email", email.trim().lowercase())
                put("code", trimmedCode)
                put("deviceId", deviceId)
                put("deviceMeta", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                put("mode", mode)
                put("clerkFlowId", clerkFlowId)
                put("clientAuth", clientAuth)
            }

            val request = Request.Builder()
                .url(verifyUrl)
                .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                val json = try { JSONObject(body) } catch (_: Throwable) { JSONObject() }

                if (response.isSuccessful && json.optBoolean("success", false)) {
                    val token = json.getString("token")
                    val role = json.optString("role", "vip")
                    val licenseKey = json.optString("licenseKey", "CLERK_USER")
                    val expiresAt = if (json.has("expiresAt") && !json.isNull("expiresAt")) {
                        json.optLong("expiresAt")
                    } else null

                    saveEncryptedString(context, PREF_TOKEN, token)
                    saveEncryptedString(context, PREF_KEY, licenseKey)
                    saveEncryptedString(context, PREF_ROLE, role)
                    if (expiresAt != null) saveLong(context, PREF_EXPIRES, expiresAt)
                    saveLong(context, PREF_LAST_VERIFIED, System.currentTimeMillis())

                    val auth = AuthState.Authenticated(role, expiresAt, licenseKey)
                    _authState.value = auth
                    return@withContext ActivationResult.Success(role, expiresAt)
                }

                val errCode = json.optString("code", "ERROR_${response.code}")
                val message = json.optString("error", "Verification failed.")
                return@withContext ActivationResult.Failure(errCode, message)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "verifyOtp failed", e)
            return@withContext ActivationResult.Failure("NETWORK_ERROR", e.message ?: "Failed to contact authentication server.")
        }
    }

    /**
     * Unbinds the current device and signs out.
     */
    suspend fun deactivate(context: Context): Boolean = withContext(Dispatchers.IO) {
        val token = getEncryptedString(context, PREF_TOKEN)
        val deviceId = getDeviceId(context)

        if (!token.isNullOrBlank()) {
            try {
                val jsonPayload = JSONObject().apply {
                    put("token", token)
                    put("deviceId", deviceId)
                }
                val request = Request.Builder()
                    .url("https://${EdgeSecurityConfig.EDGE_HOSTNAME}/api/v1/auth/deactivate")
                    .post(jsonPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Authorization", "Bearer $token")
                    .build()
                httpClient.newCall(request).execute().close()
            } catch (e: Throwable) {
                Log.w(TAG, "Failed sending deactivation to edge", e)
            }
        }

        clearVault(context)
        _authState.value = AuthState.Unauthenticated
        return@withContext true
    }

    // =========================================================================
    // HARDWARE KEYSTORE ENCRYPTED VAULT STORAGE
    // =========================================================================

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
        keyStore.load(null)

        if (keyStore.containsAlias(KEY_ALIAS)) {
            val entry = keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
            if (entry != null) return entry.secretKey
        }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val parameterSpec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        keyGenerator.init(parameterSpec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))

        // Prepend 12-byte IV to cipherText
        val combined = ByteArray(iv.size + cipherText.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(cipherText, 0, combined, iv.size, cipherText.size)

        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun decrypt(encryptedText: String): String? {
        return try {
            val combined = Base64.decode(encryptedText, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return null

            val iv = ByteArray(GCM_IV_LENGTH)
            val cipherText = ByteArray(combined.size - GCM_IV_LENGTH)
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LENGTH)
            System.arraycopy(combined, GCM_IV_LENGTH, cipherText, 0, cipherText.size)

            val secretKey = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val spec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, spec)

            val plainBytes = cipher.doFinal(cipherText)
            String(plainBytes, StandardCharsets.UTF_8)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed decrypting vault credential", e)
            null
        }
    }

    private fun saveEncryptedString(context: Context, key: String, value: String) {
        try {
            if (key == PREF_TOKEN) {
                cachedToken = value
            }
            val enc = encrypt(value)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(key, enc)
                .apply()
        } catch (e: Throwable) {
            Log.e(TAG, "Error saving encrypted preference", e)
        }
    }

    private fun getEncryptedString(context: Context, key: String): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(key, null) ?: return null
        return decrypt(raw)
    }

    private fun saveLong(context: Context, key: String, value: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(key, value)
            .apply()
    }

    private fun getLong(context: Context, key: String): Long {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getLong(key, 0L)
    }

    fun clearVault(context: Context) {
        cachedToken = null
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }
}
