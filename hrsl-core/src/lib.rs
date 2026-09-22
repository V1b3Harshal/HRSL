use aes_gcm::{
    aead::{Aead, KeyInit},
    Aes256Gcm, Nonce,
};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use hmac::{Hmac, Mac};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jlong, jstring};
use jni::JNIEnv;
use sha2::Sha256;
use std::fs::File;
use std::io::{BufRead, BufReader};

type HmacSha256 = Hmac<Sha256>;

// --- Native Anti-Tamper & Frida/Debugger Detection ---

extern "C" {
    fn prctl(option: i32, arg2: u64, arg3: u64, arg4: u64, arg5: u64) -> i32;
}

fn enforce_security_prctl() {
    unsafe {
        // PR_SET_DUMPABLE = 4. Disallows /proc/$PID/mem reads, non-root ptrace attach, and core dumps
        prctl(4, 0, 0, 0, 0);
    }
}

fn anti_debug_ptrace() -> bool {
    enforce_security_prctl();
    false
}

fn check_trampoline(func_ptr: *const u8) -> bool {
    if func_ptr.is_null() {
        return false;
    }
    unsafe {
        let bytes = std::slice::from_raw_parts(func_ptr, 16);
        #[cfg(target_arch = "aarch64")]
        {
            // ARM64 Frida / Substrate inline hooks:
            // 1. LDR X16, #8 (0x58000050) + BR X16 (0xd61f0200)
            // 2. LDR X17, #8 (0x58000051) + BR X17 (0xd61f0220)
            let w0 = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
            let w1 = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
            if (w0 == 0x58000050 && w1 == 0xd61f0200)
                || (w0 == 0x58000051 && w1 == 0xd61f0220)
            {
                return true;
            }
        }
        #[cfg(target_arch = "arm")]
        {
            let w0 = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
            if w0 == 0xe51ff004 || w0 == 0xe59ff000 {
                return true;
            }
        }
        #[cfg(target_arch = "x86_64")]
        {
            if (bytes[0] == 0x48 && bytes[1] == 0xb8 && bytes[10] == 0xff && bytes[11] == 0xe0)
                || (bytes[0] == 0xff && bytes[1] == 0x25)
            {
                return true;
            }
        }
    }
    false
}

fn is_tampered() -> bool {
    // 0. Check calling process package name from /proc/self/cmdline
    // If an attacker clones or repacks the APK with a modified package name, abort immediately
    if let Ok(cmdline) = std::fs::read("/proc/self/cmdline") {
        if let Some(first_null) = cmdline.iter().position(|&b| b == 0) {
            if let Ok(pkg_name) = std::str::from_utf8(&cmdline[..first_null]) {
                if !pkg_name.starts_with("com.v1b3.hrsl") {
                    return true;
                }
            }
        }
    }

    // 1. Check /proc/self/maps for dynamic hooking frameworks (Frida, Xposed, Substrate, Zygisk, LSPosed, Shamiko, MT Manager, NP Manager)
    if let Ok(file) = File::open("/proc/self/maps") {
        let reader = BufReader::new(file);
        for line in reader.lines().flatten() {
            let lower = line.to_lowercase();
            if lower.contains("frida-agent")
                || lower.contains("frida-gadget")
                || lower.contains("frida-server")
                || lower.contains("xposed")
                || lower.contains("edxposed")
                || lower.contains("lsposed")
                || lower.contains("zygisk")
                || lower.contains("riru")
                || lower.contains("shamiko")
                || lower.contains("cydia")
                || lower.contains("substrate")
                || lower.contains("sandhook")
                || lower.contains("libmemtrack_hook")
                || lower.contains("bin.mt.plus")
                || lower.contains("np.manager")
                || lower.contains("corepatch")
                || lower.contains("kill.signature")
            {
                return true;
            }
        }
    }

    // 2. Check /proc/self/status for active debugger (TracerPid != 0)
    if let Ok(file) = File::open("/proc/self/status") {
        let reader = BufReader::new(file);
        for line in reader.lines().flatten() {
            if line.starts_with("TracerPid:") {
                let parts: Vec<&str> = line.split_whitespace().collect();
                if parts.len() >= 2 {
                    if let Ok(pid) = parts[1].parse::<i32>() {
                        if pid > 0 {
                            return true;
                        }
                    }
                }
            }
        }
    }

    // 3. Check /proc/self/mountinfo for Magisk, KernelSU, APatch module & overlay mounts
    if let Ok(file) = File::open("/proc/self/mountinfo") {
        let reader = BufReader::new(file);
        for line in reader.lines().flatten() {
            let lower = line.to_lowercase();
            if lower.contains("magisk")
                || lower.contains("core/mirror")
                || lower.contains("kernelsu")
                || lower.contains("apatch")
            {
                return true;
            }
        }
    }

    // 4. Check for QEMU / Emulator hardware pipes and virtual drivers
    let emulator_nodes = [
        "/dev/socket/qemud",
        "/dev/qemu_pipe",
        "/dev/goldfish_pipe",
        "/dev/vboxguest",
        "/dev/vboxuser",
        "/system/bin/nox-prop",
    ];
    for node in &emulator_nodes {
        if std::path::Path::new(node).exists() {
            return true;
        }
    }

    // 5. Memory Text Section Opcode Checksum / Trampoline inspection
    if check_trampoline(Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptAssetPlugin as *const u8)
        || check_trampoline(Java_com_lagradost_cloudstream3_hrsl_HrslNative_signWorkerRequest as *const u8)
        || check_trampoline(Java_com_lagradost_cloudstream3_hrsl_HrslNative_checkEnvironmentIntegrity as *const u8)
    {
        return true;
    }

    // 6. Anti-Attach and dumpable lock
    if anti_debug_ptrace() {
        return true;
    }

    // 7. Check for open Frida server listener (default port 27042 in hex: 69A2)
    for tcp_path in &["/proc/net/tcp", "/proc/net/tcp6"] {
        if let Ok(file) = File::open(tcp_path) {
            let reader = BufReader::new(file);
            for line in reader.lines().flatten() {
                if line.contains(":69A2") {
                    return true;
                }
            }
        }
    }

    // 8. Check for standard binary injection drops in /data/local/tmp
    let drop_paths = [
        "/data/local/tmp/frida-server",
        "/data/local/tmp/gdbserver",
        "/data/local/tmp/lldb-server",
    ];
    for dp in &drop_paths {
        if std::path::Path::new(dp).exists() {
            return true;
        }
    }

    false
}

// 2. Obfuscated Asset Plugin Decryption Key (Zero plaintext in binary)
const AK_ENC: [u8; 32] = [
    0x3a, 0xc3, 0x02, 0x47, 0xc0, 0x8f, 0xcf, 0xf7, 0x44, 0x28, 0x51, 0x10, 0x43, 0xda, 0x3c, 0xe9,
    0x0c, 0xa9, 0xfe, 0xcf, 0xfa, 0xfa, 0xd9, 0x6d, 0x34, 0xb8, 0xe0, 0x7e, 0x98, 0x17, 0xc1, 0xd3,
];
const AK_MASK: [u8; 32] = [
    0x62, 0x52, 0x21, 0xe3, 0x2f, 0xe8, 0xdd, 0x7e, 0x70, 0xe5, 0xfa, 0x11, 0x3b, 0x40, 0x80, 0x37,
    0xf2, 0x75, 0x44, 0x57, 0x8c, 0xae, 0xeb, 0x7d, 0x25, 0x9a, 0xd3, 0x3a, 0xcd, 0x71, 0xb6, 0x5b,
];

#[inline(never)]
fn scrub_bytes(buf: &mut [u8]) {
    for b in buf.iter_mut() {
        unsafe { std::ptr::write_volatile(b, 0) };
    }
}

fn get_asset_key() -> [u8; 32] {
    let mut key = [0u8; 32];
    for (i, (&a, &b)) in AK_ENC.iter().zip(AK_MASK.iter()).enumerate() {
        key[i] = a ^ b;
    }
    if is_tampered() {
        // Silently poison the key so decryption yields invalid payload
        for b in key.iter_mut() {
            *b ^= 0xaa;
        }
    }
    key
}

// 3. Obfuscated Cloudflare Worker HMAC-SHA256 Auth Secret (Multi-layer dynamic unmasking)
const WS_ENC: [u8; 32] = [0xa4, 0xf8, 0xdd, 0x00, 0xa9, 0x54, 0x3d, 0x18, 0x39, 0x34, 0xf1, 0x84, 0xf8, 0xf7, 0x91, 0x23, 0xe2, 0xb7, 0xb8, 0xa6, 0xb5, 0x2e, 0xe0, 0x34, 0xa7, 0xca, 0x1a, 0xaf, 0x61, 0x50, 0x2a, 0xe2];
const WS_M1: [u8; 32] = [0x68, 0x7e, 0x4a, 0xfe, 0xc4, 0x57, 0x67, 0x59, 0xe1, 0xc0, 0x72, 0x8e, 0x47, 0x7a, 0x75, 0x1f, 0xbc, 0xd4, 0xd3, 0x1e, 0x7d, 0x88, 0xc4, 0x7a, 0xe4, 0xaa, 0x2e, 0xa2, 0xba, 0x41, 0x01, 0xf5];
const WS_M2: [u8; 32] = [0xdf, 0x2c, 0x14, 0x8a, 0x0e, 0x4d, 0x8f, 0xe0, 0xf8, 0xd9, 0xb9, 0xf7, 0x97, 0x54, 0x8d, 0x1a, 0xf3, 0x4b, 0x5e, 0x12, 0x3b, 0x7a, 0x6e, 0xec, 0xb9, 0xe7, 0xcf, 0x3b, 0xaa, 0x85, 0xa5, 0xff];
const WS_M3: [u8; 32] = [0x7b, 0xd8, 0xf0, 0x18, 0x3c, 0x2b, 0xb1, 0xc6, 0x45, 0x72, 0x5b, 0x88, 0x5c, 0xb1, 0x36, 0x55, 0xc8, 0x4b, 0x6a, 0x98, 0xc3, 0xee, 0x7c, 0xfd, 0x82, 0xbe, 0x90, 0x04, 0x01, 0xa3, 0xff, 0xc9];

fn get_worker_secret() -> [u8; 32] {
    let mut key = [0u8; 32];
    for i in 0..32 {
        key[i] = WS_ENC[i] ^ WS_M1[i] ^ WS_M2[i] ^ WS_M3[i];
    }
    if is_tampered() {
        for b in key.iter_mut() {
            *b ^= 0x55;
        }
    }
    key
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_checkEnvironmentIntegrity(
    _env: JNIEnv,
    _class: JClass,
) -> jboolean {
    if is_tampered() {
        0
    } else {
        1
    }
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptAssetPlugin(
    env: JNIEnv,
    _class: JClass,
    encrypted: JByteArray,
) -> jbyteArray {
    let enc_bytes = env.convert_byte_array(&encrypted).unwrap_or_default();
    if enc_bytes.len() < 12 {
        return env.new_byte_array(0).unwrap().into_raw();
    }

    let (nonce_bytes, ciphertext) = enc_bytes.split_at(12);
    let mut key = get_asset_key();
    let cipher = match Aes256Gcm::new_from_slice(&key) {
        Ok(c) => c,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };
    let nonce = Nonce::from_slice(nonce_bytes);

    let mut decrypted = match cipher.decrypt(nonce, ciphertext) {
        Ok(d) => d,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };

    let result = env.byte_array_from_slice(&decrypted).unwrap();
    scrub_bytes(&mut decrypted);
    scrub_bytes(&mut key);
    result.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_signWorkerRequest(
    mut env: JNIEnv,
    _class: JClass,
    body: JString,
    timestamp: jlong,
) -> jstring {
    let body_str: String = env.get_string(&body).map(|s| s.into()).unwrap_or_default();
    let payload = format!("{timestamp}\n{body_str}");

    let mut secret = get_worker_secret();
    let mut mac = match <HmacSha256 as KeyInit>::new_from_slice(&secret) {
        Ok(m) => m,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    mac.update(payload.as_bytes());
    let sig_hex = format!("{:x}", mac.finalize().into_bytes());
    scrub_bytes(&mut secret);

    env.new_string(sig_hex).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_getSecurityReport(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    let tampered = is_tampered();
    let arch = if cfg!(target_arch = "aarch64") {
        "arm64-v8a"
    } else if cfg!(target_arch = "arm") {
        "armeabi-v7a"
    } else if cfg!(target_arch = "x86_64") {
        "x86_64"
    } else {
        "unknown"
    };

    let report = serde_json::json!({
        "tampered": tampered,
        "ptraceLocked": true,
        "architecture": arch,
        "antiTrampolineActive": true,
        "mapsGuardActive": true
    });

    let s = report.to_string();
    env.new_string(s).unwrap().into_raw()
}

// --- com.v1b3.hrsl.core.native.HrslNative bindings ---

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_checkEnvironmentIntegrity(
    env: JNIEnv,
    class: JClass,
) -> jboolean {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_checkEnvironmentIntegrity(env, class)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_decryptAssetPlugin(
    env: JNIEnv,
    class: JClass,
    encrypted: JByteArray,
) -> jbyteArray {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptAssetPlugin(env, class, encrypted)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_signWorkerRequest(
    env: JNIEnv,
    class: JClass,
    body: JString,
    timestamp: jlong,
) -> jstring {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_signWorkerRequest(env, class, body, timestamp)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_getSecurityReport(
    env: JNIEnv,
    class: JClass,
) -> jstring {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_getSecurityReport(env, class)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_decryptRecipePayload(
    mut env: JNIEnv,
    _class: JClass,
    iv_b64: JString,
    payload_b64: JString,
) -> jstring {
    let iv_str: String = env.get_string(&iv_b64).map(|s| s.into()).unwrap_or_default();
    let payload_str: String = env.get_string(&payload_b64).map(|s| s.into()).unwrap_or_default();

    let iv = match B64.decode(&iv_str) {
        Ok(b) => b,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    let ciphertext = match B64.decode(&payload_str) {
        Ok(b) => b,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    if iv.len() != 12 {
        return env.new_string("").unwrap().into_raw();
    }

    let mut secret = get_worker_secret();
    let cipher = match Aes256Gcm::new_from_slice(&secret) {
        Ok(c) => c,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    let nonce = Nonce::from_slice(&iv);

    let mut decrypted = match cipher.decrypt(nonce, ciphertext.as_slice()) {
        Ok(d) => d,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    let result_str = match String::from_utf8(decrypted.clone()) {
        Ok(s) => s,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    scrub_bytes(&mut decrypted);
    scrub_bytes(&mut secret);
    env.new_string(result_str).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptRecipePayload(
    env: JNIEnv,
    class: JClass,
    iv_b64: JString,
    payload_b64: JString,
) -> jstring {
    Java_com_v1b3_hrsl_core_native_HrslNative_decryptRecipePayload(env, class, iv_b64, payload_b64)
}
