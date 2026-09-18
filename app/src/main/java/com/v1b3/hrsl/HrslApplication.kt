package com.v1b3.hrsl

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
import com.v1b3.hrsl.core.native.HrslNative
import com.v1b3.hrsl.core.plugins.PluginLoader

class HrslApplication : Application() {
    companion object {
        private const val TAG = "HRSL-Next"
        lateinit var instance: HrslApplication
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        Log.i(TAG, "Booting HRSL-Next modern application shell...")

        // 0. Pre-flight Hardware & Video Decoder Profile Assessment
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
