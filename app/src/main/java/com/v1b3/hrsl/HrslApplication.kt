package com.v1b3.hrsl

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.v1b3.hrsl.core.native.HrslNative
import com.v1b3.hrsl.core.plugins.PluginLoader
import okhttp3.OkHttpClient
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
class HrslApplication : Application(), ImageLoaderFactory {
    companion object {
        private const val TAG = "HRSL"
        lateinit var instance: HrslApplication
            private set
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizePercent(0.05)
                    .build()
            }
            .okHttpClient {
                OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(8, TimeUnit.SECONDS)
                    .build()
            }
            .components {
                add(com.v1b3.hrsl.core.image.WsrvImageInterceptor())
            }
            .crossfade(true)
            .build()
    }
    override fun onCreate() {
        super.onCreate()
        instance = this
        // Prioritize IPv4 over blackholed carrier IPv6 to avoid 10s socket timeouts
        System.setProperty("java.net.preferIPv4Stack", "true")
        // Pre-Flight Binary Anti-Modding Keystore Signature Integrity Verification
        try {
            val certHex = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val signingInfo = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                val cert = signingInfo?.apkContentsSigners?.firstOrNull() ?: signingInfo?.signingCertificateHistory?.firstOrNull()
                cert?.toByteArray()?.let { bytes ->
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                }
            } else {
                @Suppress("DEPRECATION")
                val cert = packageManager.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures?.firstOrNull()
                cert?.toByteArray()?.let { bytes ->
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                }
            }

            val expectedCertSha256 = "3d31124d9d7e42c4d06c3b8b33b73e0fc20ffd77e80266ed566e8c428d24d588"
            if (certHex == null || !certHex.equals(expectedCertSha256, ignoreCase = true)) {
                Log.e(TAG, "FATAL: Binary signature mismatch - modded/resigned APK detected")
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(1)
            }
        } catch (_: Throwable) {
            android.os.Process.killProcess(android.os.Process.myPid())
            kotlin.system.exitProcess(1)
        }
        // Enforce IPv4-first DNS on CloudStream's global NiceHttp client to permanently eliminate 10s carrier IPv6 timeouts
        try {
            val ipv4Dns = okhttp3.Dns { hostname ->
                val addresses = okhttp3.Dns.SYSTEM.lookup(hostname)
                addresses.sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
            }
            val appClient = com.lagradost.cloudstream3.app.baseClient
            com.lagradost.cloudstream3.app.baseClient = appClient.newBuilder()
                .dns(ipv4Dns)
                .build()
        } catch (e: Throwable) {
            Log.w(TAG, "Failed configuring IPv4 Dns on baseClient: ${e.message}")
        }
        // Global guard against legacy plugin coroutine cancellation machinery bugs (ClassCastException: CompletedContinuation)
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val msg = throwable.message
            val causeMsg = throwable.cause?.message
            val className = throwable.javaClass.name
            val isCoroutinesMachineryBug = className.contains("CoroutinesInternalError") ||
                (msg?.contains("CompletedContinuation") == true) ||
                (causeMsg?.contains("CompletedContinuation") == true) ||
                (throwable is ClassCastException && msg?.contains("Continuation") == true)
            if (isCoroutinesMachineryBug) {
                Log.w(TAG, "Suppressed known CloudStream Continuation race: ${throwable.message}")
                return@setDefaultUncaughtExceptionHandler
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
        // Initialize dynamic client-side scraper engine in background
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.v1b3.hrsl.core.pipeline.DynamicScraperEngine.syncScrapers(this@HrslApplication)
        }

        // 0. Pre-flight Hardware Video Decoder Profile Assessment
        com.v1b3.hrsl.core.player.DeviceHardwareProfile.init(this)
        com.v1b3.hrsl.core.player.DeviceVideoCapabilities.init()
        com.v1b3.hrsl.core.filter.ImdbVerifier.init(this)

        // 1. Hard-disable remote debugging of WebViews to block Chrome DevTools over USB
        WebView.setWebContentsDebuggingEnabled(false)

        // 1.1 Suppress third-party plugin donation dialogs permanently
        try {
            getSharedPreferences("phisher_donation_prefs", MODE_PRIVATE)
                .edit()
                .putLong("phisher_donation_last_shown_v2", System.currentTimeMillis() + 1000L * 3600 * 24 * 3650)
                .apply()
        } catch (_: Throwable) {}

        // 2. Initialize native Rust security shield
        val isLoaded = HrslNative.isLoaded
        Log.i(TAG, "Native Rust core loaded: $isLoaded")

        // 2.1 Pre-Flight Security Assessment (Hardware TEE, StrongBox, ptrace, Opcode Trampolines)
        val securityReport = com.v1b3.hrsl.core.security.PreFlightSecurityAssessor.runAssessment(this)
        Log.i(TAG, "Pre-Flight Security: TEE=${securityReport.teeLevel} (HW=${securityReport.isHardwareTeeBacked}), Safe=${securityReport.isSafeEnvironment}")

        // 3. Verify multi-layer runtime integrity (Frida, TracerPid, ptrace, Signature)
        val isSecure = com.v1b3.hrsl.core.security.AppIntegrityGuard.isAppSecure(this)
        Log.i(TAG, "Application integrity verified: $isSecure")
        if (!isSecure) {
            Log.e(TAG, "SECURITY VIOLATION: Tampered environment or unauthorized APK modification detected")
            android.os.Process.killProcess(android.os.Process.myPid())
            kotlin.system.exitProcess(1)
        }

        // 4. Manage volatile plugin storage across application lifecycle
        var startedActivities = 0
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                if (startedActivities == 1) {
                    PluginLoader.ensureDecrypted(activity)
                }
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities--
                if (startedActivities <= 0) {
                    startedActivities = 0
                    PluginLoader.wipeDecrypted(this@HrslApplication)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
