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
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Booting HRSL-Next modern application shell...")

        // 1. Hard-disable remote debugging of WebViews to block Chrome DevTools over USB
        WebView.setWebContentsDebuggingEnabled(false)

        // 2. Initialize native Rust security shield
        val isLoaded = HrslNative.isLoaded
        Log.i(TAG, "Native Rust core loaded: $isLoaded")

        // 3. Verify runtime integrity (Frida, TracerPid, ptrace)
        if (isLoaded) {
            val isClean = HrslNative.checkEnvironmentIntegrity()
            Log.i(TAG, "Native environment integrity verified: $isClean")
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
