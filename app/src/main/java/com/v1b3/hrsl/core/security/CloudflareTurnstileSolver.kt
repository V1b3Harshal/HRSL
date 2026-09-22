package com.v1b3.hrsl.core.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * High-performance, client-side Cloudflare and Turnstile challenge solver.
 * Leverages the Android device's native residential connection (which passes CDN trust checks)
 * to solve Cloudflare Turnstile & clearance challenges in an off-screen WebView,
 * extracting valid session clearance cookies into CookieManager and OkHttp pipelines.
 */
object CloudflareTurnstileSolver {
    private const val TAG = "HRSL-TurnstileSolver"
    private val memoryCookieCache = ConcurrentHashMap<String, CachedCookies>()
    private const val COOKIE_VALIDITY_MS = 60 * 60 * 1000L // 1 hour validity

    data class CachedCookies(
        val cookies: Map<String, String>,
        val timestamp: Long
    ) {
        val isValid: Boolean get() = System.currentTimeMillis() - timestamp < COOKIE_VALIDITY_MS
    }

    /**
     * Resolves clearance cookies for a protected target URL.
     * Checks in-memory and system CookieManager first.
     */
    suspend fun resolveClearance(
        context: Context,
        targetUrl: String,
        targetCookieNames: List<String> = listOf("cf_clearance", "__cf_bm", "user_token"),
        timeoutMs: Long = 15000L
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val domain = extractDomain(targetUrl)

        // 1. Check in-memory cache
        val cached = memoryCookieCache[domain]
        if (cached != null && cached.isValid) {
            return@withContext cached.cookies
        }

        // 2. Check Android CookieManager
        val existingCookieStr = CookieManager.getInstance().getCookie(targetUrl).orEmpty()
        val existingMap = parseCookieString(existingCookieStr)
        if (targetCookieNames.any { existingMap.containsKey(it) }) {
            memoryCookieCache[domain] = CachedCookies(existingMap, System.currentTimeMillis())
            return@withContext existingMap
        }

        // 3. Solve via headless off-screen WebView on Main thread
        val solved = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                solveInWebView(context, targetUrl, targetCookieNames)
            }
        } ?: emptyMap()

        if (solved.isNotEmpty()) {
            memoryCookieCache[domain] = CachedCookies(solved, System.currentTimeMillis())
        }

        solved
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun solveInWebView(
        context: Context,
        url: String,
        targetCookies: List<String>
    ): Map<String, String> = suspendCancellableCoroutine { continuation ->
        val webView = WebView(context.applicationContext)
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        val handler = Handler(Looper.getMainLooper())
        var isResumed = false

        fun cleanup() {
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Throwable) {}
        }

        continuation.invokeOnCancellation {
            handler.post { cleanup() }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                super.onPageFinished(view, finishedUrl)
                val currentUrl = finishedUrl ?: url
                val cookieStr = cookieManager.getCookie(currentUrl).orEmpty()
                val parsed = parseCookieString(cookieStr)

                if (targetCookies.any { parsed.containsKey(it) } || cookieStr.contains("cf_clearance")) {
                    if (!isResumed) {
                        isResumed = true
                        Log.i(TAG, "Successfully solved clearance on device for $currentUrl")
                        cleanup()
                        continuation.resume(parsed)
                    }
                }
            }
        }

        webView.loadUrl(url)

        // Poll every 1s for early cookie arrival (e.g. silent script execution)
        val poller = object : Runnable {
            override fun run() {
                if (isResumed) return
                val cookieStr = cookieManager.getCookie(url).orEmpty()
                val parsed = parseCookieString(cookieStr)
                if (targetCookies.any { parsed.containsKey(it) }) {
                    if (!isResumed) {
                        isResumed = true
                        cleanup()
                        continuation.resume(parsed)
                        return
                    }
                }
                handler.postDelayed(this, 1000)
            }
        }
        handler.postDelayed(poller, 1000)
    }

    private fun extractDomain(url: String): String {
        return try {
            val uri = java.net.URI(url)
            uri.host ?: url
        } catch (_: Throwable) {
            url
        }
    }

    fun parseCookieString(cookieStr: String): Map<String, String> {
        if (cookieStr.isBlank()) return emptyMap()
        val result = mutableMapOf<String, String>()
        cookieStr.split(";").forEach { part ->
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx > 0) {
                val k = trimmed.substring(0, eqIdx).trim()
                val v = trimmed.substring(eqIdx + 1).trim()
                if (k.isNotBlank()) {
                    result[k] = v
                }
            }
        }
        return result
    }
}
