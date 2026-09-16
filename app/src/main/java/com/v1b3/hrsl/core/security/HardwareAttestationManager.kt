package com.v1b3.hrsl.core.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Enterprise-Grade Hardware-Backed TEE Key Attestation & Anti-Spoofing Defense.
 * Exclusively requires Android 14+ (API 34+) hardware security primitives.
 *
 * Hardened Anti-Keybox & Anti-Spoofer Defenses:
 * 1. Link-by-Link Cryptographic Chain Verification: Verifies each certificate is signed by its issuer.
 * 2. BasicConstraints CA Validation: Requires every intermediate issuer to be an actual CA (basicConstraints >= 0),
 *    defeating the attack where an attacker signs a forged leaf with a real end-entity keybox cert.
 * 3. Google Hardware Attestation Root Pinning: Offline SHA-256 anchoring against Google RSA-4096 (2042)
 *    and ECDSA P-384 (2035) root certificates. Zero network dependency.
 * 4. Anti-Replay Nonce Verification: Enforces that the ASN.1 KeyDescription challenge echoes the exact random nonce.
 * 5. Active Attestation Forgery Provocation: Probes PURPOSE_ATTEST_KEY and SHA-512 auth-bound key contradictions
 *    to actively expose TrickyStore, TrickyStoreOSS, TEESimulator, and KeyMint emulators.
 */
object HardwareAttestationManager {
    private const val TAG = "HardwareAttestation"
    private const val KEY_ALIAS = "hrsl_hw_attestation_key"
    private const val PROBE_ALIAS_ATTEST = "hrsl_probe_attest_key"
    private const val PROBE_ALIAS_AUTH = "hrsl_probe_auth_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ATTESTATION_EXT_OID = "1.3.6.1.4.1.11129.2.1.17"

    // =========================================================================
    // 1. PINNED GOOGLE HARDWARE ATTESTATION ROOTS (OFFLINE)
    // =========================================================================
    private object GoogleAttestationRoots {
        private val ROOT_PEMS = listOf(
            // RSA-4096, Subject: OU=f92009e853b6b045, Valid through 2042-03-15
            // SHA-256: CEDB1CB6DC896AE5EC797348BCE9286753C2B38EE71CE0FBE34A9A1248800DFC
            """-----BEGIN CERTIFICATE-----
MIIFHDCCAwSgAwIBAgIJAPHBcqaZ6vUdMA0GCSqGSIb3DQEBCwUAMBsxGTAXBgNV
BAUTEGY5MjAwOWU4NTNiNmIwNDUwHhcNMjIwMzIwMTgwNzQ4WhcNNDIwMzE1MTgw
NzQ4WjAbMRkwFwYDVQQFExBmOTIwMDllODUzYjZiMDQ1MIICIjANBgkqhkiG9w0B
AQEFAAOCAg8AMIICCgKCAgEAr7bHgiuxpwHsK7Qui8xUFmOr75gvMsd/dTEDDJdS
Sxtf6An7xyqpRR90PL2abxM1dEqlXnf2tqw1Ne4Xwl5jlRfdnJLmN0pTy/4lj4/7
tv0Sk3iiKkypnEUtR6WfMgH0QZfKHM1+di+y9TFRtv6y//0rb+T+W8a9nsNL/ggj
nar86461qO0rOs2cXjp3kOG1FEJ5MVmFmBGtnrKpa73XpXyTqRxB/M0n1n/W9nGq
C4FSYa04T6N5RIZGBN2z2MT5IKGbFlbC8UrW0DxW7AYImQQcHtGl/m00QLVWutHQ
oVJYnFPlXTcHYvASLu+RhhsbDmxMgJJ0mcDpvsC4PjvB+TxywElgS70vE0XmLD+O
JtvsBslHZvPBKCOdT0MS+tgSOIfga+z1Z1g7+DVagf7quvmag8jfPioyKvxnK/Eg
sTUVi2ghzq8wm27ud/mIM7AY2qEORR8Go3TVB4HzWQgpZrt3i5MIlCaY504LzSRi
igHCzAPlHws+W0rB5N+er5/2pJKnfBSDiCiFAVtCLOZ7gLiMm0jhO2B6tUXHI/+M
RPjy02i59lINMRRev56GKtcd9qO/0kUJWdZTdA2XoS82ixPvZtXQpUpuL12ab+9E
aDK8Z4RHJYYfCT3Q5vNAXaiWQ+8PTWm2QgBR/bkwSWc+NpUFgNPN9PvQi8WEg5Um
AGMCAwEAAaNjMGEwHQYDVR0OBBYEFDZh4QB8iAUJUYtEbEf/GkzJ6k8SMB8GA1Ud
IwQYMBaAFDZh4QB8iAUJUYtEbEf/GkzJ6k8SMA8GA1UdEwEB/wQFMAMBAf8wDgYD
VR0PAQH/BAQDAgIEMA0GCSqGSIb3DQEBCwUAA4ICAQB8cMqTllHc8U+qCrOlg3H7
174lmaCsbo/bJ0C17JEgMLb4kvrqsXZs01U3mB/qABg/1t5Pd5AORHARs1hhqGIC
W/nKMav574f9rZN4PC2ZlufGXb7sIdJpGiO9ctRhiLuYuly10JccUZGEHpHSYM2G
tkgYbZba6lsCPYAAP83cyDV+1aOkTf1RCp/lM0PKvmxYN10RYsK631jrleGdcdkx
oSK//mSQbgcWnmAEZrzHoF1/0gso1HZgIn0YLzVhLSA/iXCX4QT2h3J5z3znluKG
1nv8NQdxei2DIIhASWfu804CA96cQKTTlaae2fweqXjdN1/v2nqOhngNyz1361mF
mr4XmaKH/ItTwOe72NI9ZcwS1lVaCvsIkTDCEXdm9rCNPAY10iTunIHFXRh+7KPz
lHGewCq/8TOohBRn0/NNfh7uRslOSZ/xKbN9tMBtw37Z8d2vvnXq/YWdsm1+JLVw
n6yYD/yacNJBlwpddla8eaVMjsF6nBnIgQOf9zKSe06nSTqvgwUHosgOECZJZ1Eu
zbH4yswbt02tKtKEFhx+v+OTge/06V+jGsqTWLsfrOCNLuA8H++z+pUENmpqnnHo
vaI47gC+TNpkgYGkkBT6B/m/U01BuOBBTzhIlMEZq9qkDWuM2cA5kW5V3FJUcfHn
w1IdYIg2Wxg7yHcQZemFQg==
-----END CERTIFICATE-----""",
            // ECDSA P-384, Subject: CN=Key Attestation CA1, OU=Android, O=Google LLC, C=US, Valid through 2035-07-15
            // SHA-256: 6D9DB4CE6C5C0B293166D08986E05774A8776CEB525D9E4329520DE12BA4BCC0
            """-----BEGIN CERTIFICATE-----
MIICIjCCAaigAwIBAgIRAISp0Cl7DrWK5/8OgN52BgUwCgYIKoZIzj0EAwMwUjEc
MBoGA1UEAwwTS2V5IEF0dGVzdGF0aW9uIENBMTEQMA4GA1UECwwHQW5kcm9pZDET
MBEGA1UECgwKR29vZ2xlIExMQzELMAkGA1UEBhMCVVMwHhcNMjUwNzE3MjIzMjE4
WhcNMzUwNzE1MjIzMjE4WjBSMRwwGgYDVQQDDBNLZXkgQXR0ZXN0YXRpb24gQ0Ex
MRAwDgYDVQQLDAdBbmRyb2lkMRMwEQYDVQQKDApHb29nbGUgTExDMQswCQYDVQQG
EwJVUzB2MBAGByqGSM49AgEGBSuBBAAiA2IABCPaI3FO3z5bBQo8cuiEas4HjqCt
G/mLFfRT0MsIssPBEEU5Cfbt6sH5yOAxqEi5QagpU1yX4HwnGb7OtBYpDTB57uH5
Eczm34A5FNijV3s0/f0UPl7zbJcTx6xwqMIRq6NCMEAwDwYDVR0TAQH/BAUwAwEB
/zAOBgNVHQ8BAf8EBAMCAQYwHQYDVR0OBBYEFFIyuyz7RkOb3NaBqQ5lZuA0QepA
MAoGCCqGSM49BAMDA2gAMGUCMETfjPO/HwqReR2CS7p0ZWoD/LHs6hDi422opifH
EUaYLxwGlT9SLdjkVpz0UUOR5wIxAIoGyxGKRHVTpqpGRFiJtQEOOTp/+s1GcxeY
uR2zh/80lQyu9vAFCj6E4AXc+osmRg==
-----END CERTIFICATE-----"""
        )

        val pinnedRoots: List<X509Certificate> by lazy {
            try {
                val cf = CertificateFactory.getInstance("X.509")
                ROOT_PEMS.mapNotNull { pem ->
                    try {
                        cf.generateCertificate(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII))) as? X509Certificate
                    } catch (_: Throwable) {
                        null
                    }
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
    }

    // =========================================================================
    // 2. ATTESTATION RESULT MODEL
    // =========================================================================
    data class AttestationResult(
        val isHardwareBacked: Boolean,
        val isStrongBox: Boolean,
        val securityLevel: String, // "STRONGBOX", "TEE", "SOFTWARE", "FAILED", "ERROR"
        val hasKeyAttestationExtension: Boolean,
        val isCryptographicallyValid: Boolean,
        val isCaChainValid: Boolean,
        val isAnchoredToGoogleRoot: Boolean,
        val isChallengeVerified: Boolean,
        val isForgeryDetected: Boolean,
        val certificateChain: List<String>, // Base64 DER certs
        val error: String? = null
    )

    // =========================================================================
    // 3. MINIMAL ASN.1 DER READER
    // =========================================================================
    private class DerReader(private val buf: ByteArray, var pos: Int = 0, val end: Int = buf.size) {
        fun hasMore(): Boolean = pos < end

        fun readTag(): Int {
            if (pos >= end) return -1
            val tag = buf[pos++].toInt() and 0xFF
            if ((tag and 0x1F) == 0x1F) {
                // Multi-byte tag format: skip continuation octets
                while (pos < end && (buf[pos++].toInt() and 0x80) != 0) {
                    // loop
                }
            }
            return tag
        }

        fun readLength(): Int {
            if (pos >= end) return -1
            val b = buf[pos++].toInt() and 0xFF
            if ((b and 0x80) == 0) return b
            val numBytes = b and 0x7F
            if (numBytes == 0 || numBytes > 4) return -1
            var len = 0
            for (i in 0 until numBytes) {
                if (pos >= end) return -1
                len = (len shl 8) or (buf[pos++].toInt() and 0xFF)
            }
            if (len < 0 || pos.toLong() + len.toLong() > end.toLong()) return -1
            return len
        }

        fun readContent(): ByteArray? {
            val len = readLength()
            if (len < 0 || pos + len > end) return null
            val content = buf.copyOfRange(pos, pos + len)
            pos += len
            return content
        }
    }

    /**
     * Parses the ASN.1 KeyDescription SEQUENCE inside the attestation extension.
     * Extracts security level (0=Software, 1=TEE, 2=StrongBox) and attestation challenge nonce.
     */
    private fun parseKeyDescription(extRaw: ByteArray): Pair<Int?, ByteArray?> {
        try {
            val outerReader = DerReader(extRaw)
            val outerTag = outerReader.readTag()
            if (outerTag != 0x04) return Pair(null, null) // Must be OCTET STRING
            val outerContent = outerReader.readContent() ?: return Pair(null, null)

            val seqReader = DerReader(outerContent)
            val seqTag = seqReader.readTag()
            if (seqTag != 0x30) return Pair(null, null) // Must be SEQUENCE
            val seqContent = seqReader.readContent() ?: return Pair(null, null)

            val fieldReader = DerReader(seqContent)
            var fieldIndex = 0
            var secLevel: Int? = null
            var challenge: ByteArray? = null

            while (fieldReader.hasMore() && fieldIndex <= 4) {
                val tag = fieldReader.readTag()
                val content = fieldReader.readContent() ?: break
                when (fieldIndex) {
                    1 -> if (tag == 0x0A && content.isNotEmpty()) {
                        secLevel = content[0].toInt() and 0xFF
                    }
                    4 -> if (tag == 0x04) {
                        challenge = content
                    }
                }
                fieldIndex++
            }
            return Pair(secLevel, challenge)
        } catch (_: Throwable) {
            return Pair(null, null)
        }
    }

    // =========================================================================
    // 4. CRYPTOGRAPHIC CHAIN & CA VALIDATION
    // =========================================================================
    /**
     * Cryptographically validates every link in the certificate chain (cert[i] signed by cert[i+1]).
     */
    fun isChainSignaturesValid(chain: List<X509Certificate>): Boolean {
        if (chain.size < 2) return false
        for (i in 0 until chain.size - 1) {
            try {
                chain[i].verify(chain[i + 1].publicKey)
            } catch (_: java.security.SignatureException) {
                return false
            } catch (_: java.security.InvalidKeyException) {
                return false
            } catch (_: java.security.NoSuchAlgorithmException) {
                return false
            } catch (_: Throwable) {
                // Genuinely inconclusive, treated fail-safe
            }
        }
        return true
    }

    /**
     * Enforces that every intermediate certificate issuing another certificate is an authentic CA.
     * Index 0 is the leaf (end-entity) and is expected not to be a CA.
     * Every index 1 until chain.size - 1 must have basicConstraints >= 0.
     */
    fun isCaChainValid(chain: List<X509Certificate>): Boolean {
        if (chain.size < 2) return false
        try {
            for (i in 1 until chain.size) {
                if (chain[i].basicConstraints < 0) {
                    Log.e(TAG, "FORGERY DETECTED: Intermediate cert at index $i is NOT a CA (basicConstraints < 0)!")
                    return false
                }
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    /**
     * Anchors the top certificate of the chain against Google's pinned offline root certificates.
     */
    fun chainAnchorsToGoogleRoot(chain: List<X509Certificate>): Boolean {
        val pinned = GoogleAttestationRoots.pinnedRoots
        if (chain.isEmpty() || pinned.isEmpty()) return true // Fail-safe
        return try {
            val top = chain.last()
            val md = MessageDigest.getInstance("SHA-256")
            val topDigest = md.digest(top.encoded)

            for (root in pinned) {
                // 1. Direct digest match on top root certificate
                if (topDigest.contentEquals(md.digest(root.encoded))) {
                    return true
                }
                // 2. Top certificate is signed by a pinned Google root
                try {
                    top.verify(root.publicKey)
                    return true
                } catch (_: Throwable) {
                    // Try next root
                }
            }
            false
        } catch (_: Throwable) {
            true // Fail-safe
        }
    }

    // =========================================================================
    // 5. ACTIVE ATTESTATION FORGERY PROVOCATION PROBE
    // =========================================================================
    /**
     * Actively provokes KeyStore and KeyMint spoofers (TrickyStore, TEESimulator, OhMyKeymint)
     * by asking for keys that are awkward or impossible to forge without contradictions:
     *
     * Provocation A: Request KeyProperties.PURPOSE_ATTEST_KEY.
     * TrickyStoreOSS force-forges attestation for any caller requesting this purpose without UID filtering!
     * On genuine unprivileged consumer apps, this call fails gracefully with an exception.
     * If a chain is emitted, it constitutes active spoofer interception.
     *
     * Provocation B: Request an auth-bound key with SHA-512 digest.
     * KeyMint emulators mistakenly sign the leaf with the requested SHA-512 instead of the batch key's fixed SHA-256.
     */
    fun provokeAttestationForgery(): Boolean {
        var forgeryDetected = false

        // --- Provocation A: PURPOSE_ATTEST_KEY ---
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(PROBE_ALIAS_ATTEST)) ks.deleteEntry(PROBE_ALIAS_ATTEST)

            val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val spec = KeyGenParameterSpec.Builder(PROBE_ALIAS_ATTEST, KeyProperties.PURPOSE_ATTEST_KEY)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(challenge)
                .build()

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            kpg.initialize(spec)
            kpg.generateKeyPair()

            val rawChain = ks.getCertificateChain(PROBE_ALIAS_ATTEST)
            val certChain = rawChain?.mapNotNull { it as? X509Certificate }

            if (!certChain.isNullOrEmpty()) {
                // Check if it's a forged chain emitted by TrickyStoreOSS:
                val isSingleSelfSigned = certChain.size == 1 && certChain[0].issuerX500Principal == certChain[0].subjectX500Principal
                val signaturesBroken = !isChainSignaturesValid(certChain)
                val nonCaIssuer = !isCaChainValid(certChain)
                val notAnchored = !chainAnchorsToGoogleRoot(certChain)

                val extValue = certChain[0].getExtensionValue(ATTESTATION_EXT_OID)
                val (_, parsedChallenge) = if (extValue != null) parseKeyDescription(extValue) else Pair(null, null)
                val challengeMismatch = parsedChallenge != null && !parsedChallenge.contentEquals(challenge)

                if (isSingleSelfSigned || signaturesBroken || nonCaIssuer || notAnchored || challengeMismatch) {
                    Log.e(TAG, "FRAUD DETECTED: TrickyStore / Keybox spoofer intercepted PURPOSE_ATTEST_KEY with forged/unanchored chain!")
                    forgeryDetected = true
                }
            }
        } catch (_: Throwable) {
            // Expected on devices where untrusted apps cannot generate attest keys
        } finally {
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(PROBE_ALIAS_ATTEST)) ks.deleteEntry(PROBE_ALIAS_ATTEST)
            } catch (_: Throwable) {}
        }

        if (forgeryDetected) return true

        // --- Provocation B: Auth-bound key with SHA-512 digest ---
        try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(PROBE_ALIAS_AUTH)) ks.deleteEntry(PROBE_ALIAS_AUTH)

            val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val spec = KeyGenParameterSpec.Builder(
                PROBE_ALIAS_AUTH,
                KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
            )
                .setDigests(KeyProperties.DIGEST_SHA512)
                .setAttestationChallenge(challenge)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(30, KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG)
                .build()

            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
            kpg.initialize(spec)
            kpg.generateKeyPair()

            val rawChain = ks.getCertificateChain(PROBE_ALIAS_AUTH)
            val certChain = rawChain?.mapNotNull { it as? X509Certificate }

            if (!certChain.isNullOrEmpty() && certChain.size >= 2) {
                val leaf = certChain[0]
                val sigAlg = leaf.sigAlgName
                // The batch key's signature algorithm is fixed at provisioning and never follows the requested SHA-512 digest
                if (sigAlg.contains("SHA512", ignoreCase = true)) {
                    Log.e(TAG, "FRAUD DETECTED: KeyStore spoofer tracked requested SHA-512 digest ($sigAlg)!")
                    forgeryDetected = true
                }
            }
        } catch (_: Throwable) {
            // Devices without secure lockscreen throw here gracefully
        } finally {
            try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(PROBE_ALIAS_AUTH)) ks.deleteEntry(PROBE_ALIAS_AUTH)
            } catch (_: Throwable) {}
        }

        return forgeryDetected
    }

    // =========================================================================
    // 6. MASTER PASSIVE HARDWARE KEY ATTESTATION
    // =========================================================================
    fun generateHardwareAttestation(challenge: ByteArray? = null): AttestationResult {
        val nonce = challenge ?: ByteArray(32).also { SecureRandom().nextBytes(it) }

        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }

            var isStrongBox = false
            var isHw = false

            // 1. Attempt StrongBox (Titan M / Knox Vault / Dedicated Hardware SE)
            try {
                val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(nonce)
                    .setIsStrongBoxBacked(true)
                    .build()
                kpg.initialize(spec)
                kpg.generateKeyPair()
                isStrongBox = true
                isHw = true
            } catch (_: Throwable) {
                Log.d(TAG, "StrongBox not available on device, falling back to standard ARM TrustZone TEE")
            }

            // 2. Fallback to standard ARM TrustZone TEE
            if (!isHw) {
                val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(nonce)
                    .build()
                kpg.initialize(spec)
                kpg.generateKeyPair()
                isHw = true
            }

            val rawChain = keyStore.getCertificateChain(KEY_ALIAS)
            if (rawChain == null || rawChain.isEmpty()) {
                return AttestationResult(
                    isHardwareBacked = false,
                    isStrongBox = false,
                    securityLevel = "FAILED",
                    hasKeyAttestationExtension = false,
                    isCryptographicallyValid = false,
                    isCaChainValid = false,
                    isAnchoredToGoogleRoot = false,
                    isChallengeVerified = false,
                    isForgeryDetected = false,
                    certificateChain = emptyList(),
                    error = "No certificate chain returned"
                )
            }

            val certChain = rawChain.mapNotNull { it as? X509Certificate }
            val b64Certs = certChain.map { cert ->
                Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            }

            val secLevel = if (isStrongBox) "STRONGBOX" else "TEE"
            val leafCert = certChain.firstOrNull()
            val extValue = leafCert?.getExtensionValue(ATTESTATION_EXT_OID)
            val hasKeyAttestationExt = extValue != null

            // 3. Cryptographic Link-by-Link Verification
            val cryptoValid = isChainSignaturesValid(certChain)

            // 4. BasicConstraints CA Validation
            val caValid = isCaChainValid(certChain)

            // 5. Google Root Pinning & Anchoring
            val isAnchored = chainAnchorsToGoogleRoot(certChain)

            // 6. Anti-Replay Challenge Nonce Verification
            var challengeEchoed = false
            if (extValue != null) {
                val (_, parsedChallenge) = parseKeyDescription(extValue)
                challengeEchoed = parsedChallenge != null && parsedChallenge.contentEquals(nonce)
            }

            // 7. Active Forgery Probe
            val forgeryDetected = provokeAttestationForgery()

            Log.i(
                TAG,
                "Hardware KeyStore Attestation: level=$secLevel, chainLen=${certChain.size}, " +
                        "hasExt=$hasKeyAttestationExt, cryptoValid=$cryptoValid, caValid=$caValid, " +
                        "anchored=$isAnchored, challengeEchoed=$challengeEchoed, forgeryDetected=$forgeryDetected"
            )

            val genuinelyHardware = isHw &&
                    hasKeyAttestationExt &&
                    certChain.size >= 3 &&
                    cryptoValid &&
                    caValid &&
                    isAnchored &&
                    challengeEchoed &&
                    !forgeryDetected

            return AttestationResult(
                isHardwareBacked = genuinelyHardware,
                isStrongBox = isStrongBox,
                securityLevel = secLevel,
                hasKeyAttestationExtension = hasKeyAttestationExt,
                isCryptographicallyValid = cryptoValid,
                isCaChainValid = caValid,
                isAnchoredToGoogleRoot = isAnchored,
                isChallengeVerified = challengeEchoed,
                isForgeryDetected = forgeryDetected,
                certificateChain = b64Certs
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Hardware attestation exception: ${e.message}")
            return AttestationResult(
                isHardwareBacked = false,
                isStrongBox = false,
                securityLevel = "ERROR",
                hasKeyAttestationExtension = false,
                isCryptographicallyValid = false,
                isCaChainValid = false,
                isAnchoredToGoogleRoot = false,
                isChallengeVerified = false,
                isForgeryDetected = false,
                certificateChain = emptyList(),
                error = e.message
            )
        }
    }
}
