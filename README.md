# HRSL

> High-performance, edge-accelerated, enterprise-hardened media streaming client for Android 14+ (API 34+).

---

## 🏗️ Architectural Overview

HRSL combines native Android media rendering, in-memory bytecode plugin isolation, low-latency Cloudflare Edge KV caching, and a multi-layered Rust security shield to deliver resilient, buffer-free playback across multiple content providers.

```mermaid
flowchart TD
    subgraph UI ["Modern Presentation Layer (Jetpack Compose)"]
        Home[HomeScreen\nCurated Catalogs] --> Details[DetailsScreen\nMulti-Server Rail]
        Details --> Player[Media3PlayerSurface\nNextLib + Gestures]
        Activation[ActivationScreen\nHardware License Entry] -.-> Home
    end

    subgraph CoreEngine ["Core Engine & Cross-Provider Resolver"]
        CrossResolver[CrossProviderResolver\nIn-Memory Cache · Failover]
        PluginMgr[PluginLoader\nInMemoryDexClassLoader]
        EdgeClient[EdgeCacheClient\nCloudflare KV Fast-Path]
        RecipeExec[RecipeExecutor\nDynamic Edge Recipes]
    end

    subgraph SecurityShield ["Enterprise Security & Anti-Tamper Shield"]
        RustCore["Native Rust Core (libhrsl_core.so)\nAnti-Frida · Honey-Pot Poisoning"]
        AuthVault[AuthManager\nHardware Keystore Vault]
        IntegrityGuard[AppIntegrityGuard\nOn-Disk Raw Signature Scanner]
        Attestation[HardwareAttestationManager\nTEE / StrongBox Google Root Pinning]
    end

    Player <--> CrossResolver
    Details <--> CrossResolver
    CrossResolver --> EdgeClient
    CrossResolver --> RecipeExec
    CrossResolver --> PluginMgr
    PluginMgr <--> RustCore
    AuthVault <--> RustCore
    IntegrityGuard <--> RustCore
```

---

## ⚡ Core Subsystems & Technical Milestones

### 1. Media3 Playback Engine & Hardware Profile
* **10-Bit HEVC (H.265) Decoding:** Integrated NextLib FFmpeg ARM64 NEON software decoders (`EXTENSION_RENDERER_MODE_PREFER`). Devices lacking hardware HEVC Main 10 Profile 2 support (e.g. Moto G45 5G / Snapdragon 6s Gen 3) play 10-bit anime and 4K HDR streams flawlessly without black screens or freezes.
* **Progressive HTTP Freeze Elimination:** Enforced `MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES` for non-range Google CDN direct streams (`googleusercontent.com`), preventing ExoPlayer from hanging on cluster cue seeks and achieving sub-second playback startup.
* **Aspect Ratio & Audio/Subtitle Dialogs:** Built-in dynamic aspect scaling (Fit, Zoom, Stretch), multi-audio track switcher, embedded subtitle selector, and online subtitle integration (OpenSubtitles / Subsource).

### 2. Cross-Provider Resolution & Failover (`CrossProviderResolver`)
* **Unified Multi-Server Catalogs:** Aggregates streams from **4K HDHUB**, **CNCVerse** (Netflix, Prime Video, Hotstar, Disney+), **Piratexplay** (Anime, Cartoons, Series), and **MovieBox / MovieBoxIN**.
* **Instantaneous In-Memory Cache:** 0 ms latency when switching servers in the **STREAMING SERVERS** rail via thread-safe discovery and `LoadResponse` memory caches.
* **Seamless Auto-Failover:** If a primary CDN link encounters an HTTP 403, 404, or network timeout, the player queries alternative providers in the background, hot-swapping streams without interrupting the playback session.
* **Bidirectional Provider State Synchronization:**
  * When a user plays content from an alternative server (or fails over during playback), `Media3PlayerSurface` returns the active provider, season, and episode back to `MainActivity` via `SavedStateHandle`.
  * `DetailsScreen` automatically synchronizes its displayed title, plot, season selector, and episode cards to match the provider that was actually watched.

### 3. Edge Acceleration & Content Filtering
* **Cloudflare KV Edge Cache:** Sub-15ms fast-path resolution for popular titles, seeded directly by client stream resolution events.
* **Dynamic Edge Recipes:** Client residential IP execution of edge-delivered, encrypted scraping recipes, decoupling scraper maintenance from client app updates.
* **Content Moderation & Verification:** `ContentFilter` and `ImdbVerifier` enforce strict whitelisting, stripping adult/NSFW content, podcasts, and unverified metadata before items reach the UI.

### 4. Security, Anti-Tamper & Cryptographic Vault
* **Native Rust Core (`libhrsl_core.so`):**
  * Critical crypto algorithms (AES-256-GCM, HMAC-SHA256, MD5) and obfuscated keys reside strictly within compiled ARM64 ELF machine code.
  * Real-time `/proc/self/maps` scanner detects Frida agents (`frida-agent`, `frida-gadget`), Xposed, and memory hooking frameworks.
  * `/proc/self/status` inspector flags active debuggers (`TracerPid != 0`).
  * **Silent Honey-Pot Poisoning:** On detection of tampering or dynamic hooking, secrets are silently XOR-mutated (`0xFF` / `0xAA`), causing reverse-engineering tools to receive corrupted signatures and malformed payloads without revealing defensive logic.
* **In-Memory Volatile Plugin Decryption (`PluginLoader`):**
  * Provider scrapers are shipped as encrypted `.enc` assets.
  * Extracted directly into RAM via `InMemoryDexClassLoader` with heap-zeroing (`fill(0)`), ensuring zero plaintext DEX bytes ever touch flash storage.
* **Hardware-Bound Authentication Vault (`AuthManager`):**
  * Generates irreversible, hardware-salted device fingerprints combining `ANDROID_ID`, board, hardware, and chip identifiers.
  * Persists session credentials in hardware-backed `AndroidKeyStore` (`AES/GCM/NoPadding`).
  * Enforces an offline grace period (48 hours) with periodic background heartbeats to Cloudflare Edge.
* **On-Disk Raw Signature Verification (`AppIntegrityGuard`):**
  * Bypasses MT Manager and NP Manager's "Kill Signature" Java reflection hooks by directly reading raw APK End of Central Directory (EOCD) and Signing Block 42 records from disk.
* **SSL Certificate Pinning (`EdgeSecurityConfig`):**
  * Subject Public Key Info (SPKI) SHA-256 pinning against Google Trust Services and Cloudflare root CAs to block root CA injection tools (Burp Suite, Charles Proxy, JustTrustMe).

---

## 📂 Project Structure

```
HRSL/
├── app/
│   ├── src/main/
│   │   ├── assets/hrsl_plugins/      # Encrypted (.enc) provider plugins
│   │   ├── jniLibs/                  # Compiled libhrsl_core.so (arm64, armv7, x86_64)
│   │   ├── java/com/v1b3/hrsl/
│   │   │   ├── core/
│   │   │   │   ├── cache/            # EdgeCacheClient (Cloudflare KV)
│   │   │   │   ├── filter/           # ContentFilter, ImdbVerifier
│   │   │   │   ├── model/            # Models, StreamItem, VideoQuality
│   │   │   │   ├── native/           # HrslNative JNI bindings
│   │   │   │   ├── pipeline/         # RecipeExecutor, RecipeCrypto
│   │   │   │   ├── player/           # CrossProviderResolver, Capabilities
│   │   │   │   ├── plugins/          # PluginLoader (InMemoryDexClassLoader)
│   │   │   │   ├── providers/        # MovieBoxProvider, NetmirrorProvider
│   │   │   │   └── security/         # AuthManager, AppIntegrityGuard, Attestation
│   │   │   └── ui/
│   │   │       ├── player/           # Media3PlayerSurface, RenderersFactory
│   │   │       ├── screens/          # HomeScreen, DetailsScreen, SearchScreen, ActivationScreen
│   │   │       └── theme/            # Theme, Color palettes
│   └── proguard-rules.pro            # R8 optimization and keep boundaries
├── hrsl-core/                        # Rust native security crate (Cargo)
│   ├── Cargo.toml
│   └── src/lib.rs                    # Native anti-tamper, AES-GCM, HMAC signing
└── build.gradle.kts
```

---

## 🛠️ Build & Installation

### Prerequisites
* JDK 17+
* Android SDK 35 (Android 14+ baseline)
* Rust toolchain with `aarch64-linux-android` target (for native core compilation)

### Compile Release APK
```bash
./gradlew assembleRelease
```
The output APK will be generated at `app/build/outputs/apk/release/app-release.apk`.

### Deploy via ADB
```bash
adb install -r app/build/outputs/apk/release/app-release.apk
adb shell am start -n com.v1b3.hrsl/.MainActivity
```
