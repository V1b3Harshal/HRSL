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
    private val CERT_ENC = byteArrayOf((0xbc).toByte(), (0x72).toByte(), (0xf7).toByte(), (0x4d).toByte(), (0xc1).toByte(), (0x90).toByte(), (0x8d).toByte(), (0x58).toByte(), (0x45).toByte(), (0x73).toByte(), (0xbe).toByte(), (0x8a).toByte(), (0x3f).toByte(), (0xb2).toByte(), (0x5f).toByte(), (0xa7).toByte(), (0xd7).toByte(), (0x53).toByte(), (0x65).toByte(), (0x4d).toByte(), (0xf9).toByte(), (0xef).toByte(), (0x46).toByte(), (0xf8).toByte(), (0xac).toByte(), (0xb1).toByte(), (0x49).toByte(), (0x42).toByte(), (0x27).toByte(), (0x3b).toByte(), (0xea).toByte(), (0x93).toByte(), (0x47).toByte(), (0x6b).toByte(), (0x49).toByte(), (0x81).toByte(), (0xbd).toByte(), (0x16).toByte(), (0x79).toByte(), (0xa2).toByte(), (0x11).toByte(), (0x54).toByte(), (0x2a).toByte(), (0xc7).toByte(), (0xee).toByte(), (0xea).toByte(), (0xa6).toByte(), (0xf8).toByte(), (0x3f).toByte(), (0xe8).toByte(), (0x1b).toByte(), (0xbc).toByte(), (0x6e).toByte(), (0x3a).toByte(), (0x22).toByte(), (0x21).toByte(), (0x0c).toByte(), (0xbf).toByte(), (0x70).toByte(), (0xa8).toByte(), (0x5b).toByte(), (0xa4).toByte(), (0xe0).toByte(), (0xdb).toByte())
    private val CERT_M1 = byteArrayOf((0x3b).toByte(), (0xff).toByte(), (0xf6).toByte(), (0x1e).toByte(), (0x9c).toByte(), (0xb4).toByte(), (0x28).toByte(), (0x69).toByte(), (0xe4).toByte(), (0xc2).toByte(), (0x73).toByte(), (0x8e).toByte(), (0x46).toByte(), (0x8e).toByte(), (0xed).toByte(), (0x2d).toByte(), (0x93).toByte(), (0xab).toByte(), (0x0a).toByte(), (0x37).toByte(), (0x5b).toByte(), (0xa2).toByte(), (0x46).toByte(), (0x78).toByte(), (0xd5).toByte(), (0x89).toByte(), (0xb3).toByte(), (0x9b).toByte(), (0x6e).toByte(), (0x84).toByte(), (0xbe).toByte(), (0x8a).toByte(), (0xac).toByte(), (0x19).toByte(), (0x21).toByte(), (0xfe).toByte(), (0x14).toByte(), (0x1f).toByte(), (0x1c).toByte(), (0xe6).toByte(), (0xa9).toByte(), (0x7a).toByte(), (0xa4).toByte(), (0x90).toByte(), (0xbb).toByte(), (0x5b).toByte(), (0x89).toByte(), (0x38).toByte(), (0xe2).toByte(), (0xf5).toByte(), (0x14).toByte(), (0x81).toByte(), (0x11).toByte(), (0xb3).toByte(), (0x35).toByte(), (0x44).toByte(), (0x33).toByte(), (0x50).toByte(), (0xa3).toByte(), (0x0e).toByte(), (0xfb).toByte(), (0xdb).toByte(), (0x1d).toByte(), (0x4e).toByte())
    private val CERT_M2 = byteArrayOf((0xb4).toByte(), (0xe9).toByte(), (0x32).toByte(), (0x62).toByte(), (0x6c).toByte(), (0x16).toByte(), (0x91).toByte(), (0x55).toByte(), (0x98).toByte(), (0xd5).toByte(), (0xfa).toByte(), (0x61).toByte(), (0x4d).toByte(), (0x0e).toByte(), (0xd1).toByte(), (0xbe).toByte(), (0x20).toByte(), (0xc8).toByte(), (0x59).toByte(), (0x19).toByte(), (0x91).toByte(), (0x2f).toByte(), (0x38).toByte(), (0xe2).toByte(), (0x4a).toByte(), (0x0b).toByte(), (0x98).toByte(), (0xee).toByte(), (0x7a).toByte(), (0xda).toByte(), (0x64).toByte(), (0x7f).toByte(), (0x88).toByte(), (0x40).toByte(), (0x58).toByte(), (0x19).toByte(), (0xcf).toByte(), (0x6d).toByte(), (0x52).toByte(), (0x73).toByte(), (0xdd).toByte(), (0x16).toByte(), (0xbe).toByte(), (0x65).toByte(), (0x63).toByte(), (0x87).toByte(), (0x4a).toByte(), (0xa4).toByte(), (0xe8).toByte(), (0x2b).toByte(), (0x39).toByte(), (0x58).toByte(), (0x47).toByte(), (0xea).toByte(), (0x23).toByte(), (0x57).toByte(), (0x07).toByte(), (0x8b).toByte(), (0xe1).toByte(), (0x92).toByte(), (0xc4).toByte(), (0x4a).toByte(), (0xc5).toByte(), (0xad).toByte())

    private fun getExpectedCertHash(): String {
        val bytes = ByteArray(CERT_ENC.size)
        for (i in bytes.indices) {
            bytes[i] = (CERT_ENC[i].toInt() xor CERT_M1[i].toInt() xor CERT_M2[i].toInt()).toByte()
        }
        return String(bytes, Charsets.US_ASCII)
    }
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

            val expectedCertSha256 = getExpectedCertHash()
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
