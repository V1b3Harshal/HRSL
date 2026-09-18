package com.v1b3.hrsl.core.native

import android.util.Log

object HrslNative {
    private const val TAG = "HrslNative"
    var isLoaded = false
        private set

    init {
        try {
            System.loadLibrary("hrsl_core")
            isLoaded = true
            Log.i(TAG, "Native hrsl_core engine initialized")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to load native hrsl_core library", e)
        }
    }

    external fun checkEnvironmentIntegrity(): Boolean
    external fun decryptAssetPlugin(encrypted: ByteArray): ByteArray
    external fun signMovieBox(method: String, url: String, body: String?, timestamp: Long): String
    external fun getClientToken(timestamp: Long): String
    external fun signWorkerRequest(body: String, timestamp: Long): String
    external fun decryptPayload(ciphertext: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray
    external fun decryptRecipePayload(ivB64: String, payloadB64: String): String
    external fun getSecurityReport(): String
}
