package com.v1b3.hrsl.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.util.Log
import com.v1b3.hrsl.core.native.HrslNative
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/**
 * Enterprise-Grade Application & Runtime Environment Integrity Guard.
 * Exclusively requires Android 14+ (API 34+) security baseline.
 *
 * Hardened Anti-Spoofing & Anti-Tamper Defenses:
 * 1. Android Version Spoofing Defense: Detects Frida/Xposed hooks faking SDK_INT by verifying
 *    physical presence of Android 14-exclusive framework runtime APIs in system boot classloader.
 * 2. Manifest Tamper Defense: Detects APK mods lowering minSdkVersion to bypass the Android 14 requirement.
 * 3. On-Disk Raw APK Signing Block Scanner: Bypasses MT Manager "Kill Signature" Java hooks via direct disk I/O.
 * 4. Root & Kernel Hook Detection: Mountinfo inspection catching KernelSU, APatch, and Magisk/Zygisk.
 * 5. Emulator & Virtual Environment Detection: Hypervisor pipe and device node auditing.
 */
object AppIntegrityGuard {
    private const val TAG = "HRSL-Security"
    const val MINIMUM_SUPPORTED_SDK = 34

    // Masked expected cert SHA-256 (Key = 0x5A)
    // 3d31124d9d7e42c4d06c3b8b33b73e0fc20ffd77e80266ed566e8c428d24d588
    private val EXPECTED_CERT_HASH_MASKED = byteArrayOf(
        (0x69).toByte(), (0x3e).toByte(), (0x69).toByte(), (0x6b).toByte(), (0x6b).toByte(), (0x68).toByte(), (0x6e).toByte(), (0x3e).toByte(),
        (0x63).toByte(), (0x3e).toByte(), (0x6d).toByte(), (0x3f).toByte(), (0x6e).toByte(), (0x68).toByte(), (0x39).toByte(), (0x6e).toByte(),
        (0x3e).toByte(), (0x6a).toByte(), (0x6c).toByte(), (0x39).toByte(), (0x69).toByte(), (0x38).toByte(), (0x62).toByte(), (0x38).toByte(),
        (0x69).toByte(), (0x69).toByte(), (0x38).toByte(), (0x6d).toByte(), (0x69).toByte(), (0x3f).toByte(), (0x6a).toByte(), (0x3c).toByte(),
        (0x39).toByte(), (0x68).toByte(), (0x6a).toByte(), (0x3c).toByte(), (0x3c).toByte(), (0x3e).toByte(), (0x6d).toByte(), (0x6d).toByte(),
        (0x3f).toByte(), (0x62).toByte(), (0x6a).toByte(), (0x68).toByte(), (0x6c).toByte(), (0x6c).toByte(), (0x3f).toByte(), (0x3e).toByte(),
        (0x6f).toByte(), (0x6c).toByte(), (0x6c).toByte(), (0x3f).toByte(), (0x62).toByte(), (0x39).toByte(), (0x6e).toByte(), (0x68).toByte(),
        (0x62).toByte(), (0x3e).toByte(), (0x68).toByte(), (0x6e).toByte(), (0x3e).toByte(), (0x6f).toByte(), (0x62).toByte(), (0x62).toByte()
    )

    fun unmask(bytes: ByteArray, key: Byte = 0x5A): String {
        val out = ByteArray(bytes.size)
        for (i in bytes.indices) {
            out[i] = (bytes[i].toInt() xor key.toInt()).toByte()
        }
        return String(out, Charsets.UTF_8)
    }

    // =========================================================================
    // 1. ANDROID 14+ AUTHENTICITY & VERSION SPOOFING DEFENSE
    // =========================================================================
    data class VersionAssessment(
        val isAuthenticAndroid14Plus: Boolean,
        val reportedSdk: Int,
        val frameworkIntegrityVerified: Boolean,
        val details: String
    )

    /**
     * Defeats Frida, Xposed, and custom ROM property spoofing that attempts to fake
     * Build.VERSION.SDK_INT = 34 on Android 11/12/13.
     *
     * Directly probes Android 14-exclusive framework APIs baked into /system/framework/framework.jar.
     * If an attacker running Android 12 hooks SDK_INT to say "34", these classes fail to resolve!
     */
    fun assessVersionAuthenticity(): VersionAssessment {
        val reportedSdk = Build.VERSION.SDK_INT
        if (reportedSdk < MINIMUM_SUPPORTED_SDK) {
            return VersionAssessment(
                isAuthenticAndroid14Plus = false,
                reportedSdk = reportedSdk,
                frameworkIntegrityVerified = false,
                details = "Device runs Android $reportedSdk (< Android 14 baseline)"
            )
        }

        // Probe 4 exclusive Android 14 (API 34) framework components
        var frameworkVerified = true
        val missingApis = mutableListOf<String>()

        try {
            // 1. CredentialManager (Introduced in Android 14)
            Class.forName("android.credentials.CredentialManager")
        } catch (_: Throwable) {
            frameworkVerified = false
            missingApis.add("android.credentials.CredentialManager")
        }

        try {
            // 2. GrammaticalInflectionManager (Introduced in Android 14)
            Class.forName("android.app.GrammaticalInflectionManager")
        } catch (_: Throwable) {
            frameworkVerified = false
            missingApis.add("android.app.GrammaticalInflectionManager")
        }

        try {
            // 3. BackEvent (Introduced in Android 14)
            Class.forName("android.window.BackEvent")
        } catch (_: Throwable) {
            frameworkVerified = false
            missingApis.add("android.window.BackEvent")
        }

        try {
            // 4. Process.isApplicationUid(Int) (Introduced in Android 14)
            val processClass = android.os.Process::class.java
            processClass.getMethod("isApplicationUid", Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            frameworkVerified = false
            missingApis.add("Process.isApplicationUid")
        }

        if (!frameworkVerified) {
            Log.e(TAG, "FRAUD DETECTED: Android version spoofed! Missing Android 14 APIs: $missingApis")
            return VersionAssessment(
                isAuthenticAndroid14Plus = false,
                reportedSdk = reportedSdk,
                frameworkIntegrityVerified = false,
                details = "Android version spoofing detected! Missing genuine Android 14 APIs: $missingApis"
            )
        }

        return VersionAssessment(
            isAuthenticAndroid14Plus = true,
            reportedSdk = reportedSdk,
            frameworkIntegrityVerified = true,
            details = "Genuine Android 14+ environment verified (API $reportedSdk)"
        )
    }

    // =========================================================================
    // 2. ROOT & PRIVILEGE ESCALATION DETECTION (KernelSU, APatch, Magisk, su)
    // =========================================================================
    data class RootAssessment(
        val isRooted: Boolean,
        val detectedIndicators: List<String>
    )

    fun isFridaPortOpen(): Boolean {
        val ports = intArrayOf(27042, 27043)
        for (port in ports) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 15) // 15ms timeout
                    return true
                }
            } catch (_: Throwable) {}
        }
        return false
    }

    fun assessRoot(context: Context): RootAssessment {
        val indicators = mutableListOf<String>()

        // A. Binary and KeyStore spoofer paths
        val rootPaths = arrayOf(
            "/sbin/su",
            "/system/bin/su",
            "/system/xbin/su",
            "/system_ext/bin/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/su",
            "/su/bin/su",
            "/system/app/Superuser.apk",
            "/system/bin/.ext/.su",
            "/system/etc/.has_su_daemon",
            "/vendor/bin/su",
            "/data/adb/ksu",
            "/data/adb/ap",
            "/data/adb/tricky_store/keybox.xml",
            "/data/adb/tricky_store/target.txt",
            "/data/adb/teesim",
            "/data/adb/modules/teesim",
            "/data/adb/modules/oh_my_keymint",
            "/data/misc/keystore/omk",
            "/data/adb/modules/forge_store",
            "/data/adb/forge_store",
            "/data/adb/modules/keyboxhub",
            "/data/adb/modules/treat_wheel",
            "/data/adb/modules/pif",
            "/data/adb/modules/playintegrityfix"
        )
        for (path in rootPaths) {
            try {
                if (File(path).exists()) {
                    indicators.add("Binary: $path")
                }
            } catch (_: Throwable) {}
        }

        // B. Mountinfo inspection for KernelSU, APatch, and Magisk overlay mounts
        try {
            val mountinfo = File("/proc/self/mountinfo")
            if (mountinfo.exists() && mountinfo.canRead()) {
                BufferedReader(FileReader(mountinfo)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        val lower = line.lowercase()
                        if (lower.contains("magisk") ||
                            lower.contains("core/mirror") ||
                            lower.contains("kernelsu") ||
                            lower.contains("apatch") ||
                            lower.contains("/data/adb/ksu") ||
                            lower.contains("/data/adb/ap") ||
                            lower.contains("/data/adb/modules")
                        ) {
                            indicators.add("Mountinfo: ${lower.trim().take(80)}")
                            break
                        }
                        line = reader.readLine()
                    }
                }
            }
        } catch (_: Throwable) {}

        // C. Process Execution Probe (`which su`)
        try {
            val process = Runtime.getRuntime().exec(arrayOf("which", "su"))
            val output = process.inputStream.bufferedReader().readText().trim()
            if (process.waitFor() == 0 && output.isNotEmpty() && output.contains("su")) {
                indicators.add("WhichSu: $output")
            }
        } catch (_: Throwable) {}

        // D. Build Tags
        if (Build.TAGS != null && Build.TAGS.contains("test-keys")) {
            indicators.add("BuildTags: test-keys")
        }

        // E. Root manager package detection
        val knownRootPkgs = arrayOf(
            "com.topjohnwu.magisk",
            "io.github.a13e300.ksu",
            "me.bmax.apatch",
            "com.noshufou.android.su",
            "com.koushikdutta.superuser",
            "eu.chainfire.supersu"
        )
        val pm = context.packageManager
        for (pkg in knownRootPkgs) {
            try {
                pm.getPackageInfo(pkg, 0)
                indicators.add("RootApp: $pkg")
            } catch (_: Throwable) {}
        }

        // F. Frida Localhost Port Probe (defeats Android 10+ /proc/net/tcp SELinux isolation)
        if (isFridaPortOpen()) {
            indicators.add("FridaServer: TCP Port 27042/27043 listening on localhost")
        }

        // G. SELinux Permissive Check
        try {
            val enforce = File("/sys/fs/selinux/enforce")
            if (enforce.exists() && enforce.canRead() && enforce.readText().trim() == "0") {
                indicators.add("SELinux: Permissive (/sys/fs/selinux/enforce == 0)")
            }
        } catch (_: Throwable) {}

        val isRooted = indicators.isNotEmpty()
        return RootAssessment(isRooted, indicators)
    }

    // =========================================================================
    // 3. EMULATOR & VIRTUAL ENVIRONMENT DETECTION
    // =========================================================================
    data class EmulatorAssessment(
        val isEmulator: Boolean,
        val detectedIndicators: List<String>
    )

    fun assessEmulator(): EmulatorAssessment {
        val indicators = mutableListOf<String>()

        // A. Emulator device nodes / hypervisor communication pipes
        val emulatorNodes = arrayOf(
            "/dev/socket/qemud",
            "/dev/qemu_pipe",
            "/dev/goldfish_pipe",
            "/dev/vboxguest",
            "/dev/vboxuser",
            "/system/bin/nox-prop",
            "/system/bin/androVM-prop",
            "/system/bin/microvirt-prop"
        )
        for (node in emulatorNodes) {
            try {
                if (File(node).exists()) {
                    indicators.add("DeviceNode: $node")
                }
            } catch (_: Throwable) {}
        }

        // B. Hardware & Fingerprint checks
        val fp = Build.FINGERPRINT.lowercase()
        val hw = Build.HARDWARE.lowercase()
        val model = Build.MODEL.lowercase()
        val prod = Build.PRODUCT.lowercase()
        val mfr = Build.MANUFACTURER.lowercase()
        val board = Build.BOARD.lowercase()

        var propScore = 0
        if (fp.startsWith("generic") || fp.startsWith("unknown") || fp.contains("vbox")) {
            indicators.add("Fingerprint: $fp")
            propScore++
        }
        if (hw.contains("goldfish") || hw.contains("ranchu") || hw.contains("vbox86")) {
            indicators.add("Hardware: $hw")
            propScore++
        }
        if (board.contains("goldfish") || board.contains("ranchu")) {
            indicators.add("Board: $board")
            propScore++
        }
        if (model.contains("google_sdk") || model.contains("emulator") || model.contains("android sdk built for x86") || model.contains("sdk_gphone")) {
            indicators.add("Model: $model")
            propScore++
        }
        if (prod.contains("sdk_google") || prod.contains("google_sdk") || prod.contains("sdk_x86") || prod.contains("vbox86p") || prod.contains("nox")) {
            indicators.add("Product: $prod")
            propScore++
        }
        if (mfr.contains("genymotion") || mfr.contains("nox") || mfr.contains("netease")) {
            indicators.add("Manufacturer: $mfr")
            propScore++
        }

        // C. /proc/cpuinfo hypervisor check
        try {
            val cpuinfo = File("/proc/cpuinfo")
            if (cpuinfo.exists() && cpuinfo.canRead()) {
                val text = cpuinfo.readText().lowercase()
                if (text.contains("hypervisor") || text.contains("qemu") || text.contains("virtualbox")) {
                    indicators.add("CpuInfo: hypervisor")
                }
            }
        } catch (_: Throwable) {}

        val isEmulator = indicators.any { it.startsWith("DeviceNode:") || it.startsWith("CpuInfo:") } || propScore >= 2
        return EmulatorAssessment(isEmulator, indicators)
    }

    // =========================================================================
    // 4. APK MODIFIERS & SIGNATURE SPOOFING (MT Manager, Lucky Patcher, CorePatch)
    // =========================================================================
    data class ApkAssessment(
        val isTampered: Boolean,
        val onDiskVerified: Boolean,
        val packageManagerVerified: Boolean,
        val manifestMinSdkValid: Boolean,
        val modifierClassDetected: String?,
        val details: String
    )

    fun assessApkIntegrity(context: Context): ApkAssessment {
        val expectedHash = unmask(EXPECTED_CERT_HASH_MASKED)

        // A. Probe for injected modification classes (MT Manager Kill Signature, Lucky Patcher, etc.)
        val modifierClasses = arrayOf(
            "bin.mt.signature.Killer",
            "bin.mt.apksignaturekiller",
            "np.manager.apk",
            "com.chelpus.LuckyPatcher",
            "com.chelpus.patcher",
            "org.lsposed.lspd.core.Main",
            "me.weishu.exposed.ExposedBridge"
        )
        var detectedModifierClass: String? = null
        for (cls in modifierClasses) {
            try {
                Class.forName(cls, false, context.classLoader)
                detectedModifierClass = cls
                break
            } catch (_: ClassNotFoundException) {
            } catch (_: Throwable) {}
        }

        // B. Query Java PackageManager API
        var pmVerified = false
        var pmHash: String? = null
        try {
            val pm = context.packageManager
            val pkgName = context.packageName
            val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signatures = info.signingInfo?.apkContentsSigners

            if (!signatures.isNullOrEmpty()) {
                val md = MessageDigest.getInstance("SHA-256")
                val digest = md.digest(signatures[0].toByteArray())
                pmHash = digest.joinToString("") { "%02x".format(it) }
                pmVerified = pmHash.equals(expectedHash, ignoreCase = true)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "PackageManager cert inspection error", e)
        }

        // C. Direct On-Disk Raw APK Certificate Scanner (Bypasses PackageManager Java Proxy / MT Manager hooks)
        var diskVerified = false
        var diskHash: String? = null
        try {
            val apkPath = context.applicationInfo.sourceDir
            val result = scanOnDiskApkCertificate(apkPath, expectedHash)
            diskVerified = result.first
            diskHash = result.second
        } catch (e: Throwable) {
            Log.e(TAG, "On-disk APK scanner error", e)
        }

        // D. Verify Manifest minSdkVersion on disk
        // If an attacker modified AndroidManifest.xml to lower minSdkVersion < 34, applicationInfo reveals it
        val manifestMinSdkValid = context.applicationInfo.minSdkVersion >= MINIMUM_SUPPORTED_SDK

        val isTampered = detectedModifierClass != null ||
                !diskVerified ||
                !pmVerified ||
                !manifestMinSdkValid ||
                (pmHash != null && diskHash != null && !pmHash.equals(diskHash, ignoreCase = true))

        val details = when {
            detectedModifierClass != null -> "APK modifier injection detected: $detectedModifierClass"
            !manifestMinSdkValid -> "Manifest tampering detected: minSdkVersion was lowered to ${context.applicationInfo.minSdkVersion} (< 34)"
            !diskVerified -> "On-disk raw APK certificate mismatch (Disk=${diskHash ?: "none"}, Expected=$expectedHash)"
            !pmVerified -> "PackageManager certificate mismatch (PM=${pmHash ?: "none"}, Expected=$expectedHash)"
            pmHash != null && diskHash != null && !pmHash.equals(diskHash, ignoreCase = true) ->
                "Signature spoofing detected! (PM=$pmHash != Disk=$diskHash)"
            else -> "APK signature 100% authentic (verified directly from on-disk APK signing block)"
        }

        return ApkAssessment(
            isTampered = isTampered,
            onDiskVerified = diskVerified,
            packageManagerVerified = pmVerified,
            manifestMinSdkValid = manifestMinSdkValid,
            modifierClassDetected = detectedModifierClass,
            details = details
        )
    }

    /**
     * Reads the APK file on disk directly, jumping to the APK Signing Block v2/v3 via the EOCD record.
     * Completes in ~0.2ms. Bypasses any runtime Java / PM proxy hooks installed by MT Manager or CorePatch.
     */
    private fun scanOnDiskApkCertificate(apkPath: String, expectedHash: String): Pair<Boolean, String?> {
        val file = File(apkPath)
        if (!file.exists() || !file.canRead()) return Pair(false, null)

        val raf = RandomAccessFile(file, "r")
        try {
            val fileLength = raf.length()
            if (fileLength < 256) return Pair(false, null)

            // 1. Locate End of Central Directory (EOCD) in last 64KB
            val scanLen = minOf(fileLength, 65536L).toInt()
            raf.seek(fileLength - scanLen)
            val tail = ByteArray(scanLen)
            raf.readFully(tail)

            var eocdPos = -1
            for (i in tail.size - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() &&
                    tail[i + 1] == 0x4b.toByte() &&
                    tail[i + 2] == 0x05.toByte() &&
                    tail[i + 3] == 0x06.toByte()
                ) {
                    eocdPos = i
                    break
                }
            }

            if (eocdPos != -1 && eocdPos + 20 <= tail.size) {
                val cdOffset = (tail[eocdPos + 16].toLong() and 0xFF) or
                        ((tail[eocdPos + 17].toLong() and 0xFF) shl 8) or
                        ((tail[eocdPos + 18].toLong() and 0xFF) shl 16) or
                        ((tail[eocdPos + 19].toLong() and 0xFF) shl 24)

                if (cdOffset >= 24) {
                    // Check magic: "APK Sig Block 42"
                    raf.seek(cdOffset - 16)
                    val magic = ByteArray(16)
                    raf.readFully(magic)
                    if (String(magic, Charsets.US_ASCII) == "APK Sig Block 42") {
                        // Read 8-byte uint64 block size
                        raf.seek(cdOffset - 24)
                        val sizeBuf = ByteArray(8)
                        raf.readFully(sizeBuf)
                        var blockSize = 0L
                        for (j in 0..7) {
                            blockSize = blockSize or ((sizeBuf[j].toLong() and 0xFF) shl (j * 8))
                        }

                        val sigStart = cdOffset - 8 - blockSize
                        if (sigStart >= 0 && blockSize in 500..20_000_000) {
                            raf.seek(sigStart)
                            val sigBlock = ByteArray(blockSize.toInt())
                            raf.readFully(sigBlock)

                            val md = MessageDigest.getInstance("SHA-256")
                            for (i in 0 until sigBlock.size - 4) {
                                if (sigBlock[i] == 0x30.toByte() && sigBlock[i + 1] == 0x82.toByte()) {
                                    val lenHigh = sigBlock[i + 2].toInt() and 0xFF
                                    val lenLow = sigBlock[i + 3].toInt() and 0xFF
                                    val certLen = (lenHigh shl 8) or lenLow
                                    val totalLen = certLen + 4
                                    if (totalLen in 500..8192 && i + totalLen <= sigBlock.size && sigBlock[i + 4] == 0x30.toByte()) {
                                        md.reset()
                                        md.update(sigBlock, i, totalLen)
                                        val hex = md.digest().joinToString("") { "%02x".format(it) }
                                        if (hex.equals(expectedHash, ignoreCase = true)) {
                                            return Pair(true, hex)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Fallback: Read tail 2MB
            val fallbackSize = minOf(fileLength, 2L * 1024 * 1024).toInt()
            raf.seek(fileLength - fallbackSize)
            val fallbackBuf = ByteArray(fallbackSize)
            raf.readFully(fallbackBuf)
            val md = MessageDigest.getInstance("SHA-256")
            for (i in 0 until fallbackBuf.size - 4) {
                if (fallbackBuf[i] == 0x30.toByte() && fallbackBuf[i + 1] == 0x82.toByte()) {
                    val lenHigh = fallbackBuf[i + 2].toInt() and 0xFF
                    val lenLow = fallbackBuf[i + 3].toInt() and 0xFF
                    val certLen = (lenHigh shl 8) or lenLow
                    val totalLen = certLen + 4
                    if (totalLen in 500..8192 && i + totalLen <= fallbackBuf.size && fallbackBuf[i + 4] == 0x30.toByte()) {
                        md.reset()
                        md.update(fallbackBuf, i, totalLen)
                        val hex = md.digest().joinToString("") { "%02x".format(it) }
                        if (hex.equals(expectedHash, ignoreCase = true)) {
                            return Pair(true, hex)
                        }
                    }
                }
            }

            return Pair(false, null)
        } finally {
            try { raf.close() } catch (_: Throwable) {}
        }
    }

    // =========================================================================
    // 5. BOOTLOADER & SYSTEM IDENTITY INTEGRITY (Boot state, dm-verity, scalar props)
    // =========================================================================
    data class BootStateAssessment(
        val isCompromised: Boolean,
        val bootloaderUnlocked: Boolean,
        val selinuxPermissive: Boolean,
        val propertyContradiction: Boolean,
        val detectedIndicators: List<String>
    )

    fun getSystemProperty(key: String): String {
        try {
            val c = Class.forName("android.os.SystemProperties")
            val getMethod = c.getMethod("get", String::class.java, String::class.java)
            val value = (getMethod.invoke(null, key, "") as? String)?.trim() ?: ""
            if (value.isNotEmpty()) return value
        } catch (_: Throwable) {}

        try {
            val process = Runtime.getRuntime().exec(arrayOf("getprop", key))
            val output = process.inputStream.bufferedReader().readText().trim()
            if (process.waitFor() == 0 && output.isNotEmpty()) {
                return output
            }
        } catch (_: Throwable) {}

        return ""
    }

    fun assessBootState(): BootStateAssessment {
        val indicators = mutableListOf<String>()
        var bootloaderUnlocked = false
        var selinuxPermissive = false
        var propContradiction = false

        // 1. SELinux Enforcing Mode Probe
        try {
            val enforceFile = File("/sys/fs/selinux/enforce")
            if (enforceFile.exists() && enforceFile.canRead()) {
                val content = enforceFile.readText().trim()
                if (content == "0") {
                    selinuxPermissive = true
                    indicators.add("SELinux: Permissive (/sys/fs/selinux/enforce == 0)")
                }
            }
        } catch (_: Throwable) {}

        // 2. Hardware Bootloader & Verified Boot State
        val vbs = getSystemProperty("ro.boot.verifiedbootstate")
        if (vbs.isNotEmpty() && !vbs.equals("green", ignoreCase = true)) {
            bootloaderUnlocked = true
            indicators.add("VerifiedBootState: $vbs (Not Green)")
        }

        val flashLocked = getSystemProperty("ro.boot.flash.locked")
        if (flashLocked == "0") {
            bootloaderUnlocked = true
            indicators.add("FlashLocked: 0 (Unlocked Bootloader)")
        }

        val verityMode = getSystemProperty("ro.boot.veritymode")
        if (verityMode.equals("disabled", ignoreCase = true)) {
            bootloaderUnlocked = true
            indicators.add("VerityMode: disabled")
        }

        val vbmetaState = getSystemProperty("ro.boot.vbmeta.device_state")
        if (vbmetaState.isNotEmpty() && !vbmetaState.equals("locked", ignoreCase = true)) {
            bootloaderUnlocked = true
            indicators.add("VbmetaDeviceState: $vbmetaState")
        }

        val bootloader = getSystemProperty("ro.bootloader")
        if (bootloader.contains("unlock", ignoreCase = true)) {
            bootloaderUnlocked = true
            indicators.add("Bootloader: $bootloader")
        }

        // 3. Build Identity Self-Contradiction (Fingerprint vs Scalars)
        val buildType = Build.TYPE
        val buildTags = Build.TAGS ?: ""
        val claimsProduction = buildType.equals("user", ignoreCase = true) && buildTags.equals("release-keys", ignoreCase = true)

        if (claimsProduction) {
            val fp = Build.FINGERPRINT
            val lastColon = fp.lastIndexOf(':')
            if (lastColon != -1 && lastColon + 1 < fp.length) {
                val tail = fp.substring(lastColon + 1)
                val slash = tail.indexOf('/')
                if (slash != -1 && slash + 1 < tail.length) {
                    val fpType = tail.substring(0, slash)
                    val fpTags = tail.substring(slash + 1)
                    if (!fpType.equals("user", ignoreCase = true) || !fpTags.equals("release-keys", ignoreCase = true)) {
                        propContradiction = true
                        indicators.add("PropertyContradiction: scalar claims user/release-keys but fingerprint says $tail")
                    }
                }
            }

            val flavor = getSystemProperty("ro.build.flavor")
            if (flavor.endsWith("-userdebug") || flavor.endsWith("-eng")) {
                propContradiction = true
                indicators.add("PropertyContradiction: ro.build.flavor=$flavor on production scalar")
            }
        }

        val isCompromised = indicators.isNotEmpty()
        return BootStateAssessment(
            isCompromised = isCompromised,
            bootloaderUnlocked = bootloaderUnlocked,
            selinuxPermissive = selinuxPermissive,
            propertyContradiction = propContradiction,
            detectedIndicators = indicators
        )
    }

    // =========================================================================
    // 6. MASTER INTEGRITY VERIFICATION
    // =========================================================================
    fun verifySignature(context: Context): Boolean {
        return assessApkIntegrity(context).onDiskVerified
    }

    fun isAppSecure(context: Context): Boolean {
        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) {
            Log.w(TAG, "Active debugger detected!")
            return false
        }

        if (HrslNative.isLoaded && !HrslNative.checkEnvironmentIntegrity()) {
            Log.w(TAG, "Native Rust environment check failed (Frida/TracerPid/Mountinfo)!")
            return false
        }

        val version = assessVersionAuthenticity()
        if (!version.isAuthenticAndroid14Plus) {
            Log.w(TAG, "Version integrity failed: ${version.details}")
            return false
        }

        val root = assessRoot(context)
        if (root.isRooted) {
            Log.w(TAG, "Root detected: ${root.detectedIndicators}")
            return false
        }

        val emu = assessEmulator()
        if (emu.isEmulator) {
            Log.w(TAG, "Emulator detected: ${emu.detectedIndicators}")
            return false
        }

        val apk = assessApkIntegrity(context)
        if (apk.isTampered) {
            Log.w(TAG, "APK Tampering detected: ${apk.details}")
            return false
        }

        val boot = assessBootState()
        if (boot.isCompromised) {
            Log.w(TAG, "Bootloader/SELinux compromise detected: ${boot.detectedIndicators}")
            return false
        }

        return true
    }
}
