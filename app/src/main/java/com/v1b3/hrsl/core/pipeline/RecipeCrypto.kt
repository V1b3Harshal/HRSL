package com.v1b3.hrsl.core.pipeline

import com.v1b3.hrsl.core.native.HrslNative

object RecipeCrypto {
    /**
     * Decrypts AES-256-GCM encrypted payload returned from Cloudflare Worker.
     * Delegates entirely to native Rust core (hrsl-core) with zero secrets stored in Java heap or DEX bytecode.
     */
    fun decryptPayload(ivB64: String, payloadB64: String): String {
        return HrslNative.decryptRecipePayload(ivB64, payloadB64)
    }
}
