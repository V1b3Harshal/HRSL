package com.v1b3.hrsl.core.security

import android.content.Context
import android.os.Debug
import android.util.Log
import com.v1b3.hrsl.core.native.HrslNative

/**
 * Pre-Flight Security & Vulnerability Assessment.
 * Executed on initial application boot with mandatory Android 14+ baseline.
 *
 * Hardened Defense Matrix:
 * 1. Hardware TEE Attestation (Zero-Cost KeyStore StrongBox/TrustZone, Google Root Pinning, Active Forgery Provocation)
 * 2. Version Authenticity & Framework Integrity (Defeats Frida/Xposed SDK_INT spoofing via runtime API presence)
 * 3. Root & Privilege Escalation (KernelSU, APatch, Magisk, su binaries, mountinfo, Frida TCP localhost connect)
 * 4. Emulator & Virtual Environments (QEMU, LDPlayer, Nox, Genymotion device nodes & properties)
 * 5. APK Modifiers & Signature Spoofing (On-disk EOCD/Block 42 raw scanner bypassing MT Manager Java proxy hooks)
 * 6. Bootloader & Kernel Integrity (SELinux enforcing mode, ro.boot.flash.locked, verifiedbootstate, scalar consistency)
 * 7. Native Rust Shield (Memory integrity, TracerPid, anti-ptrace)
 */
object PreFlightSecurityAssessor {
    private const val TAG = "SecurityAssessor"

    data class PreFlightReport(
        val isSafeEnvironment: Boolean,
        val isHardwareTeeBacked: Boolean,
        val teeLevel: String,
        val hasAttestationExtension: Boolean,
        val isAttestationCryptoValid: Boolean,
        val isAttestationCaChainValid: Boolean,
        val isAttestationAnchored: Boolean,
        val isAttestationChallengeValid: Boolean,
        val isAttestationForgeryDetected: Boolean,
        val isDebuggerAttached: Boolean,
        val isNativeIntegrityOk: Boolean,
        val versionAssessment: AppIntegrityGuard.VersionAssessment,
        val rootAssessment: AppIntegrityGuard.RootAssessment,
        val emulatorAssessment: AppIntegrityGuard.EmulatorAssessment,
        val apkAssessment: AppIntegrityGuard.ApkAssessment,
        val bootStateAssessment: AppIntegrityGuard.BootStateAssessment,
        val nativeReport: String
    )

    fun runAssessment(context: Context): PreFlightReport {
        Log.i(TAG, "Starting Android 14+ Pre-Flight Security & Anti-Spoofing Assessment...")

        // 1. Hardware TEE Attestation (Zero-Cost KeyStore StrongBox/TrustZone with Google Root Pinning)
        val attestation = HardwareAttestationManager.generateHardwareAttestation()

        // 2. Native Rust Shield & Memory Trampoline Check
        val nativeOk = if (HrslNative.isLoaded) {
            HrslNative.checkEnvironmentIntegrity()
        } else {
            false
        }
        val nativeReport = if (HrslNative.isLoaded) {
            try { HrslNative.getSecurityReport() } catch (_: Throwable) { "{}" }
        } else {
            "{}"
        }

        // 3. Active Debugger check
        val isDebugger = Debug.isDebuggerConnected() || Debug.waitingForDebugger()

        // 4. Android Version Authenticity (Framework API probe against SDK_INT spoofing)
        val versionAssessment = AppIntegrityGuard.assessVersionAuthenticity()

        // 5. Root Detection (KernelSU / APatch / Magisk / su binaries / mountinfo / Frida localhost TCP)
        val rootAssessment = AppIntegrityGuard.assessRoot(context)

        // 6. Emulator Detection (QEMU / LDPlayer / Nox / Virtual devices / device nodes)
        val emulatorAssessment = AppIntegrityGuard.assessEmulator()

        // 7. APK Modifiers & Signature Spoofing (MT Manager / On-Disk APK scanner / Manifest minSdk check)
        val apkAssessment = AppIntegrityGuard.assessApkIntegrity(context)

        // 8. Bootloader, SELinux, and Build Identity Integrity (dm-verity, flash lock, verified boot state)
        val bootStateAssessment = AppIntegrityGuard.assessBootState()

        // Android 14 baseline requires genuine hardware TEE backing and all integrity layers passing
        val isSafe = nativeOk &&
                !isDebugger &&
                attestation.isHardwareBacked &&
                attestation.isCryptographicallyValid &&
                attestation.isCaChainValid &&
                !attestation.isForgeryDetected &&
                versionAssessment.isAuthenticAndroid14Plus &&
                !rootAssessment.isRooted &&
                !emulatorAssessment.isEmulator &&
                !apkAssessment.isTampered &&
                !bootStateAssessment.isCompromised

        Log.i(
            TAG,
            "Pre-Flight Assessment Complete: Safe=$isSafe | " +
                    "TEE=${attestation.securityLevel}(HW=${attestation.isHardwareBacked}, Ext=${attestation.hasKeyAttestationExtension}, " +
                    "Crypto=${attestation.isCryptographicallyValid}, CA=${attestation.isCaChainValid}, Anchored=${attestation.isAnchoredToGoogleRoot}, " +
                    "Echo=${attestation.isChallengeVerified}, Forgery=${attestation.isForgeryDetected}) | " +
                    "Android14+=${versionAssessment.isAuthenticAndroid14Plus} | " +
                    "Root=${rootAssessment.isRooted} | " +
                    "Emulator=${emulatorAssessment.isEmulator} | " +
                    "ApkTampered=${apkAssessment.isTampered} | " +
                    "BootCompromised=${bootStateAssessment.isCompromised}"
        )

        if (!versionAssessment.isAuthenticAndroid14Plus) {
            Log.w(TAG, "[!] VERSION FRAUD: ${versionAssessment.details}")
        }
        if (rootAssessment.isRooted) {
            Log.w(TAG, "[!] ROOT DETECTED: ${rootAssessment.detectedIndicators}")
        }
        if (emulatorAssessment.isEmulator) {
            Log.w(TAG, "[!] EMULATOR DETECTED: ${emulatorAssessment.detectedIndicators}")
        }
        if (apkAssessment.isTampered) {
            Log.w(TAG, "[!] APK TAMPER DETECTED: ${apkAssessment.details}")
        }
        if (!attestation.isHardwareBacked) {
            Log.w(TAG, "[!] HARDWARE TEE MISSING: KeyStore attestation failed hardware check (Crypto=${attestation.isCryptographicallyValid}, CA=${attestation.isCaChainValid}, Forgery=${attestation.isForgeryDetected})")
        }
        if (bootStateAssessment.isCompromised) {
            Log.w(TAG, "[!] BOOT/SELINUX COMPROMISED: ${bootStateAssessment.detectedIndicators}")
        }

        return PreFlightReport(
            isSafeEnvironment = isSafe,
            isHardwareTeeBacked = attestation.isHardwareBacked,
            teeLevel = attestation.securityLevel,
            hasAttestationExtension = attestation.hasKeyAttestationExtension,
            isAttestationCryptoValid = attestation.isCryptographicallyValid,
            isAttestationCaChainValid = attestation.isCaChainValid,
            isAttestationAnchored = attestation.isAnchoredToGoogleRoot,
            isAttestationChallengeValid = attestation.isChallengeVerified,
            isAttestationForgeryDetected = attestation.isForgeryDetected,
            isDebuggerAttached = isDebugger,
            isNativeIntegrityOk = nativeOk,
            versionAssessment = versionAssessment,
            rootAssessment = rootAssessment,
            emulatorAssessment = emulatorAssessment,
            apkAssessment = apkAssessment,
            bootStateAssessment = bootStateAssessment,
            nativeReport = nativeReport
        )
    }
}
