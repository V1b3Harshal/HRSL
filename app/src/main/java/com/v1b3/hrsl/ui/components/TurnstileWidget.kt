package com.v1b3.hrsl.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Embedded Cloudflare Turnstile Human Verification Widget.
 * Renders the dark-mode Cloudflare Turnstile verification widget inside Jetpack Compose,
 * exactly like Grok, Discord, and OpenAI mobile signups.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TurnstileWidget(
    siteKey: String = "1x00000000000000000000AA", // Standard Cloudflare testing sitekey (or custom production key)
    onTokenReceived: (token: String) -> Unit,
    onError: (error: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val html = remember(siteKey) {
        """
        <!DOCTYPE html>
        <html>
        <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0, user-scalable=no">
            <script src="https://challenges.cloudflare.com/turnstile/v0/api.js" async defer></script>
            <style>
                * { box-sizing: border-box; }
                body {
                    margin: 0;
                    padding: 0;
                    background-color: #14141E;
                    display: flex;
                    justify-content: center;
                    align-items: center;
                    height: 100vh;
                    overflow: hidden;
                    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                }
                .cf-turnstile {
                    transform: scale(0.95);
                    transform-origin: center center;
                }
            </style>
        </head>
        <body>
            <div class="cf-turnstile"
                 data-sitekey="$siteKey"
                 data-theme="dark"
                 data-size="normal"
                 data-callback="onSuccess"
                 data-error-callback="onFail"></div>

            <script>
                function onSuccess(token) {
                    if (window.TurnstileBridge) {
                        window.TurnstileBridge.onToken(token);
                    }
                }
                function onFail(err) {
                    if (window.TurnstileBridge) {
                        window.TurnstileBridge.onError(String(err || "Challenge Failed"));
                    }
                }
            </script>
        </body>
        </html>
        """.trimIndent()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(80.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF14141E))
            .border(1.dp, Color(0xFF2E2E3E), RoundedCornerShape(12.dp))
    ) {
        AndroidView(
            factory = { context: Context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(android.graphics.Color.parseColor("#14141E"))
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        databaseEnabled = true
                        cacheMode = WebSettings.LOAD_DEFAULT
                        userAgentString =
                            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
                    }

                    class TurnstileBridge {
                        @JavascriptInterface
                        fun onToken(token: String) {
                            post { onTokenReceived(token) }
                        }

                        @JavascriptInterface
                        fun onError(error: String) {
                            post { onError(error) }
                        }
                    }

                    addJavascriptInterface(TurnstileBridge(), "TurnstileBridge")
                    loadDataWithBaseURL("https://challenges.cloudflare.com/", html, "text/html", "UTF-8", null)
                }
            },
            modifier = Modifier.matchParentSize()
        )
    }
}
