package com.v1b3.hrsl.core.pipeline

import android.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object RecipeCrypto {
    // Masked worker secret (Key = 0x37)
    // "hrsl_edge_auth_sec_2026_x9k2p7q!"
    private val MASKED_SECRET = byteArrayOf(
        (0x5f).toByte(), (0x45).toByte(), (0x44).toByte(), (0x5b).toByte(), (0x68).toByte(), (0x52).toByte(),
        (0x53).toByte(), (0x50).toByte(), (0x52).toByte(), (0x68).toByte(), (0x56).toByte(), (0x42).toByte(),
        (0x43).toByte(), (0x5f).toByte(), (0x68).toByte(), (0x44).toByte(), (0x52).toByte(), (0x54).toByte(),
        (0x68).toByte(), (0x05).toByte(), (0x07).toByte(), (0x05).toByte(), (0x01).toByte(), (0x68).toByte(),
        (0x4f).toByte(), (0x0e).toByte(), (0x5c).toByte(), (0x05).toByte(), (0x47).toByte(), (0x00).toByte(),
        (0x46).toByte(), (0x16).toByte()
    )

    private fun getSecret(key: Byte = 0x37): ByteArray {
        val out = ByteArray(MASKED_SECRET.size)
        for (i in MASKED_SECRET.indices) {
            out[i] = (MASKED_SECRET[i].toInt() xor key.toInt()).toByte()
        }
        return out
    }

    /**
     * Decrypts AES-256-GCM encrypted payload returned from Cloudflare Worker.
     * Uses hardware-accelerated ARM cryptography instructions.
     */
    fun decryptPayload(ivB64: String, payloadB64: String): String {
        val iv = Base64.decode(ivB64, Base64.DEFAULT)
        val ciphertext = Base64.decode(payloadB64, Base64.DEFAULT)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val keySpec = SecretKeySpec(getSecret(), "AES")
        val gcmSpec = GCMParameterSpec(128, iv)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec)

        val decryptedBytes = cipher.doFinal(ciphertext)
        return String(decryptedBytes, Charsets.UTF_8)
    }
}
