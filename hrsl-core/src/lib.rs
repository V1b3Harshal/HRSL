use aes_gcm::{
    aead::{Aead, KeyInit},
    Aes256Gcm, Nonce,
};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use hmac::{Hmac, Mac};
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jlong, jstring};
use jni::JNIEnv;
use md5::{Digest, Md5};
use sha2::Sha256;
use std::fs::File;
use std::io::{BufRead, BufReader};

type HmacMd5 = Hmac<Md5>;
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

// 1. Obfuscated MovieBox Signing Secret (Zero plaintext or Base64 in binary)
const MB_ENC: [u8; 30] = [
    0x2f, 0x58, 0x79, 0xd7, 0x62, 0x7d, 0x06, 0x39, 0xd7, 0xc0, 0xfb, 0x33, 0xd6, 0x30, 0x36, 0xbc,
    0xa8, 0xdb, 0x7b, 0x01, 0x74, 0xdd, 0x63, 0x84, 0x54, 0x66, 0x6e, 0xc6, 0x37, 0xfb,
];
const MB_MASK: [u8; 30] = [
    0xc0, 0xf0, 0xe8, 0x40, 0x2c, 0x91, 0xd5, 0x2d, 0x5a, 0x36, 0xc1, 0x95, 0xc7, 0x50, 0x1b, 0x53,
    0x79, 0xda, 0x5e, 0x9a, 0xd1, 0xfc, 0x61, 0xa8, 0x03, 0xc8, 0x6b, 0xa0, 0x8a, 0x75,
];

fn get_signing_secret() -> Vec<u8> {
    let mut key: Vec<u8> = MB_ENC.iter().zip(MB_MASK.iter()).map(|(&a, &b)| a ^ b).collect();
    if is_tampered() {
        // Silently poison the secret so attacker hooks receive broken signatures
        for b in key.iter_mut() {
            *b ^= 0xff;
        }
    }
    key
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

// 3. Obfuscated Cloudflare Worker HMAC-SHA256 Auth Secret
const WS_ENC: [u8; 32] = [
    0x5e, 0xd4, 0x48, 0xc8, 0xd6, 0x11, 0xc7, 0xa0, 0xa5, 0xa2, 0x37, 0xb0, 0x35, 0x48, 0x12, 0xf9,
    0x9c, 0xac, 0xba, 0xd6, 0x59, 0x24, 0x16, 0xf1, 0x83, 0x4a, 0xb3, 0x0f, 0x94, 0xee, 0xd1, 0xe3,
];
const WS_MASK: [u8; 32] = [
    0x36, 0xa6, 0x3b, 0xa4, 0x89, 0x74, 0xa3, 0xc7, 0xc0, 0xfd, 0x56, 0xc5, 0x41, 0x20, 0x4d, 0x8a,
    0xf9, 0xcf, 0xe5, 0xe4, 0x69, 0x16, 0x20, 0xae, 0xfb, 0x73, 0xd8, 0x3d, 0xe4, 0xd9, 0xa0, 0xc2,
];

fn get_worker_secret() -> [u8; 32] {
    let mut key = [0u8; 32];
    for (i, (&a, &b)) in WS_ENC.iter().zip(WS_MASK.iter()).enumerate() {
        key[i] = a ^ b;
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
    let key = get_asset_key();
    let cipher = match Aes256Gcm::new_from_slice(&key) {
        Ok(c) => c,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };
    let nonce = Nonce::from_slice(nonce_bytes);

    let decrypted = match cipher.decrypt(nonce, ciphertext) {
        Ok(d) => d,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };

    let result = env.byte_array_from_slice(&decrypted).unwrap();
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

    let secret = get_worker_secret();
    let mut mac = match <HmacSha256 as KeyInit>::new_from_slice(&secret) {
        Ok(m) => m,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    mac.update(payload.as_bytes());
    let sig_hex = format!("{:x}", mac.finalize().into_bytes());

    env.new_string(sig_hex).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_signMovieBox(
    mut env: JNIEnv,
    _class: JClass,
    method: JString,
    url: JString,
    body: JString,
    timestamp: jlong,
) -> jstring {
    let method_str: String = env
        .get_string(&method)
        .map(|s| s.into())
        .unwrap_or_default();
    let url_str: String = env.get_string(&url).map(|s| s.into()).unwrap_or_default();
    let body_str: Option<String> = if !body.is_null() {
        env.get_string(&body).map(|s| s.into()).ok()
    } else {
        None
    };

    // 1. Parse URL to canonical query string
    let path_and_query = if let Ok(parsed) = url::Url::parse(&url_str) {
        let path = parsed.path();
        let mut pairs: Vec<(String, String)> = parsed.query_pairs().into_owned().collect();
        pairs.sort_by(|a, b| a.0.cmp(&b.0));
        if pairs.is_empty() {
            path.to_string()
        } else {
            let q = pairs
                .into_iter()
                .map(|(k, v)| format!("{k}={v}"))
                .collect::<Vec<_>>()
                .join("&");
            format!("{path}?{q}")
        }
    } else {
        url_str
    };

    // 2. Hash body if present
    let (body_len, body_hash) = if let Some(b) = body_str {
        let b_bytes = b.as_bytes();
        let slice = if b_bytes.len() > 102400 {
            &b_bytes[..102400]
        } else {
            b_bytes
        };
        let mut hasher = Md5::new();
        hasher.update(slice);
        let hash = format!("{:x}", hasher.finalize());
        (b_bytes.len().to_string(), hash)
    } else {
        (String::new(), String::new())
    };

    // 3. Build canonical payload
    let canonical = format!(
        "{}\napplication/json\napplication/json\n{}\n{}\n{}\n{}",
        method_str.to_uppercase(),
        body_len,
        timestamp,
        body_hash,
        path_and_query
    );

    // 4. HMAC-MD5 with internal obfuscated secret
    let secret = get_signing_secret();
    let mut mac = match <HmacMd5 as KeyInit>::new_from_slice(&secret) {
        Ok(m) => m,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    mac.update(canonical.as_bytes());
    let sig_bytes = mac.finalize().into_bytes();
    let sig_b64 = B64.encode(sig_bytes);

    let final_signature = format!("{timestamp}|2|{sig_b64}");
    env.new_string(final_signature).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_getClientToken(
    env: JNIEnv,
    _class: JClass,
    timestamp: jlong,
) -> jstring {
    let ts_str = timestamp.to_string();
    let reversed: String = ts_str.chars().rev().collect();
    let mut hasher = Md5::new();
    hasher.update(reversed.as_bytes());
    let hash = format!("{:x}", hasher.finalize());

    let token = format!("{ts_str},{hash}");
    env.new_string(token).unwrap().into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptPayload(
    env: JNIEnv,
    _class: JClass,
    ciphertext: JByteArray,
    nonce: JByteArray,
    key: JByteArray,
) -> jbyteArray {
    let ct = env.convert_byte_array(&ciphertext).unwrap_or_default();
    let n = env.convert_byte_array(&nonce).unwrap_or_default();
    let k = env.convert_byte_array(&key).unwrap_or_default();

    if k.len() != 32 || n.len() != 12 {
        return env.new_byte_array(0).unwrap().into_raw();
    }

    let cipher = match Aes256Gcm::new_from_slice(&k) {
        Ok(c) => c,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };
    let nonce_arr = Nonce::from_slice(&n);

    let decrypted = match cipher.decrypt(nonce_arr, ct.as_ref()) {
        Ok(d) => d,
        Err(_) => return env.new_byte_array(0).unwrap().into_raw(),
    };

    let result = env.byte_array_from_slice(&decrypted).unwrap();
    result.into_raw()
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
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_signMovieBox(
    env: JNIEnv,
    class: JClass,
    method: JString,
    url: JString,
    body: JString,
    timestamp: jlong,
) -> jstring {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_signMovieBox(env, class, method, url, body, timestamp)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_getClientToken(
    env: JNIEnv,
    class: JClass,
    timestamp: jlong,
) -> jstring {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_getClientToken(env, class, timestamp)
}

#[no_mangle]
pub extern "system" fn Java_com_v1b3_hrsl_core_native_HrslNative_decryptPayload(
    env: JNIEnv,
    class: JClass,
    ciphertext: JByteArray,
    nonce: JByteArray,
    key: JByteArray,
) -> jbyteArray {
    Java_com_lagradost_cloudstream3_hrsl_HrslNative_decryptPayload(env, class, ciphertext, nonce, key)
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

    let secret = get_worker_secret();
    let cipher = match Aes256Gcm::new_from_slice(&secret) {
        Ok(c) => c,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };
    let nonce = Nonce::from_slice(&iv);

    let decrypted = match cipher.decrypt(nonce, ciphertext.as_slice()) {
        Ok(d) => d,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

    let result_str = match String::from_utf8(decrypted) {
        Ok(s) => s,
        Err(_) => return env.new_string("").unwrap().into_raw(),
    };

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
