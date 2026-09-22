package com.v1b3.hrsl.core.security

import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Enterprise SSL Pinning Configuration for Cloudflare Edge Worker API.
 * Enforces SHA-256 Subject Public Key Info (SPKI) pinning against Google Trust Services
 * and Cloudflare edge roots to defeat root-level system CA injection (JustTrustMe, Burp, Charles).
 */
object EdgeSecurityConfig {
    const val EDGE_HOSTNAME = "backend.hprime.xyz"
    const val TURNSTILE_SITE_KEY = "0x4AAAAAAE_fPVAw-rCvB9A8"
    val certificatePinner: CertificatePinner = CertificatePinner.Builder()
        // 1. Current Leaf SPKI (Expires Dec 2026)
        .add(EDGE_HOSTNAME, "sha256/N6zhT9VIea1CzDmnez2MsqbNspLGUeMCFNk7Z3vPQ00=")
        // 2. Google Trust Services WE1 Intermediate (Valid through Feb 2029)
        .add(EDGE_HOSTNAME, "sha256/kIdp6NNEd8wsugYyyIYFsi1ylMCED3hZbSR8ZFsa/A4=")
        // 3. GTS Root R4 Root Authority (Valid through Jan 2028)
        .add(EDGE_HOSTNAME, "sha256/mEflZT5enoR1FuXLgYYGqnVEoZvmf9c2bVBpiOjYQ0c=")
        // 4. GTS Root R1 Primary Backup Root
        .add(EDGE_HOSTNAME, "sha256/hxqRlPTuQARG9qEBQoXLNaAnqTtwnULFY82iBOJDLU8=")
        // 5. ISRG Root X1 (Let's Encrypt - Cloudflare Universal SSL Backup CA)
        .add(EDGE_HOSTNAME, "sha256/C5+lpZ7tcVwmwQIMcRtPbsQtWLABXhQzejna0wHFr8M=")
        .build()

    fun createPinnedClient(connectTimeoutSec: Long = 5, readTimeoutSec: Long = 12): OkHttpClient {
        return OkHttpClient.Builder()
            .proxy(java.net.Proxy.NO_PROXY) // Force direct TLS, completely defeating Wi-Fi HTTP proxies (Burp, Charles, Mitmproxy)
            .certificatePinner(certificatePinner)
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
