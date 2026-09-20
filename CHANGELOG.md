# Changelog

All notable changes to the HRSL project are documented in this file.

---

## [Unreleased] - 2026-09-17

### 🚀 Modernized Provider Architecture
- **Replaced:** Completely phased out legacy MovieBox / MovieBoxIN and Atlas Global / Tarang Regional plugins. Rebuilt fresh provider from ground up as **Aura Cinema** (`com.auracinema.AuraCinemaProviderPlugin`, `AuraCinema.enc`), stripped all donation/ad tracking bytecode, modernized package namespace, and routed through edge BFF proxy with automated D1 stream caching.

### 🎬 Playback & Decoder Engine
- **Added:** NextLib FFmpeg ARM64 NEON software decoders with `EXTENSION_RENDERER_MODE_PREFER` via `FixedNextRenderersFactory.kt`. Resolves black-screen and freezing issues on 10-bit HEVC (H.265 Main 10) streams for devices without hardware Profile 2 support (e.g. Motorola Moto G45 5G).
- **Fixed:** Progressive HTTP download stream freezes on non-range Google CDN links (`googleusercontent.com`, `drive.google.com`) by unconditionally enforcing `MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES`. Enables sub-second instant start on raw MKV streams.
- **Added:** Instant-start CDN heuristics prioritizing Cloudflare R2, Workers, M3U8, HakunaMatata, and Fast CDN streams as soon as the first verified link resolves.
- **Added:** Online subtitle search and download integration with support for OpenSubtitles and Subsource (`OnlineSubtitleManager.kt`, `SrtParser.kt`).

### 🔄 Cross-Provider Ecosystem & State Synchronization
- **Added:** `CrossProviderResolver.kt` supporting multi-server discovery and stream resolution across **4K HDHUB**, **CNCVerse** (Netflix, Prime Video, Hotstar, Disney+), **Piratexplay** (Anime, Cartoons, Series), and **Aura Cinema**.
- **Added:** Thread-safe in-memory `discoveryCache` and `detailsCache` for zero-latency server switching in the **STREAMING SERVERS** rail on `DetailsScreen`.
- **Added:** Bidirectional provider persistence between `Media3PlayerSurface`, `MainActivity`, and `DetailsScreen`:
  - `Media3PlayerSurface` returns the actively played server and season/episode via `SavedStateHandle`.
  - `DetailsScreen` utilizes `rememberSaveable(url)` to persist `activeProviderName`, `activeUrl`, and `selectedSeason`.
  - Returning from playback automatically updates the info screen to match the provider that was actually watched rather than reverting to the origin provider.
- **Added:** Seamless cross-provider auto-failover in `Media3PlayerSurface`: automatically queries alternative providers in background when all streams of a server fail, hot-swapping streams without aborting playback.

### 🛡️ Security, Anti-Tamper & Edge Licensing
- **Added:** `hrsl-core` native Rust crate (`libhrsl_core.so`) compiled across `arm64-v8a`, `armeabi-v7a`, and `x86_64`:
  - Runtime `/proc/self/maps` Frida, Xposed, and Substrate memory hook detection.
  - Active debugger inspection (`TracerPid != 0`).
  - Silent honey-pot key poisoning: corrupts decryption keys (`0xFF`/`0xAA`) upon hook detection, returning malformed data to attackers rather than triggering detectable crashes.
  - Obfuscated XOR-masked native signing and decryption secrets.
- **Added:** `PluginLoader.kt` using `InMemoryDexClassLoader` with heap-zeroing: provider scrapers are stored as encrypted `.enc` assets, decrypted in RAM, and executed with zero plaintext bytecode touching physical flash storage.
- **Added:** `AuthManager.kt` and `ActivationScreen.kt`:
  - Irreversible hardware-salted device fingerprinting (`Settings.Secure.ANDROID_ID`, board, hardware, and model).
  - Hardware `AndroidKeyStore` vault (`AES/GCM/NoPadding`) for persistent edge session tokens.
  - 48-hour offline tolerance window with automated Cloudflare edge heartbeat verification.
- **Added:** `AppIntegrityGuard.kt`:
  - Direct on-disk APK Signing Block 42 and EOCD parser to bypass MT Manager / NP Manager "Kill Signature" reflection hooks.
  - Android 14+ (API 34+) framework API authenticity verification to defeat `Build.VERSION.SDK_INT` spoofing.
  - `/proc/self/mountinfo` inspection catching KernelSU, APatch, and Magisk/Zygisk mount namespaces.
- **Added:** `EdgeSecurityConfig.kt` enforcing Subject Public Key Info (SPKI) SHA-256 certificate pinning against Google Trust Services and Cloudflare root CAs.

### 🧹 Content Moderation & Edge Pipeline
- **Added:** `ImdbVerifier.kt` with automated Cloudflare Worker gate to report and purge unverified scraper content across devices.
- **Added:** `ContentFilter.kt` enforcing strict whitelisting, stripping adult/NSFW titles, podcasts, and unverified metadata.
- **Added:** `EdgeCacheClient.kt` for fast-path stream resolution against Cloudflare KV edge cache.
- **Added:** `RecipeExecutor.kt` for executing dynamic, encrypted edge recipes on residential client IPs.
