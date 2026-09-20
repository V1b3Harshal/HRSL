# HRSL Provider Mapping & Architectural Reference Guide
> **CONFIDENTIAL ARCHITECTURAL SPECIFICATION**
> This document preserves the mapping between the public parodied/white-labeled UI display names, internal provider keys, upstream sources, and Cloudflare Worker contracts. Future AI agents and developers must consult this table for debugging and extensions.

---

## 1. Master Provider Translation Matrix

| Rank | UI Display Name | Internal Key | Original Source | Upstream Domain / Endpoint | Engine / Architecture | Worker Route |
| :---: | :--- | :--- | :--- | :--- | :--- | :--- |
| **1** | `Neftlix (Turbo)` | `netflixm` | Netflix Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `PrimVideo (Turbo)` | `primevideom` | Prime Video Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `HotStarr (Turbo)` | `hotstarm` | Hotstar Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `Dizzy+ (Turbo)` | `disneym` | Disney+ Studio Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `Marvl (Turbo)` | `marvelm` | Marvel Studio Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `Space Wars (Turbo)` | `star warsm` | Star Wars Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | `Pixart (Turbo)` | `pixarm` | Pixar Mirror (Mobile) | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **2** | `Neftlix (Alpha)` | `netflix` | Netflix Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `PrimVideo (Alpha)` | `prime video` | Prime Video Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `HotStarr (Alpha)` | `hotstar` | Hotstar Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `Dizzy+ (Alpha)` | `disney` | Disney+ Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `Marvl (Alpha)` | `marvel` | Marvel Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `Space Wars (Alpha)` | `star wars` | Star Wars Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | `Pixart (Alpha)` | `pixar` | Pixar Mirror (Desktop) | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **3** | `PiratePlay (Anime)` | `piratexplay` | Piratexplay | `https://piratexplay.cc` | In-Memory DEX (`Piratexplay.enc`) + MultiAudioHelper | `/api/v1/stream/seed` (KV Cache) |
| **4** | `4K Hubby (UHD)` | `4k hdhub` | 4K HDHUB | `https://4khdhub.one` | In-Memory DEX (`FourKHDHub.enc`) + Archive Filter | `/api/v1/stream/seed` (KV Cache) |
| **5** | `MoviBox (Global)` | `moviebox` | MovieBox Global | `https://apig.inmoviebox.com` | Cloudflare Worker BFF Proxy + D1 Cache | `/api/v1/stream/resolve`, `/api/v1/feed` |
| **6** | `MoviBox (Desi)` | `movieboxin` | MovieBox Regional | `https://api3.aoneroom.com` | Cloudflare Worker BFF Proxy + D1 Cache | `/api/v1/stream/resolve`, `/api/v1/feed` |

---

## 2. Security Architecture Summary

1. **Anti-Leak / Brand Protection**: No trademarks (`Netflix`, `Disney`, `Prime Video`, `MovieBox`) are visible to users. Parodied funny names prevent trademark liability while remaining familiar.
2. **Encrypted In-Memory Storage**:
   - `CNCVerseMobile.enc`, `CNCVerse.enc`, `Piratexplay.enc`, `FourKHDHub.enc`, `MovieBoxProvider.enc`, `MovieBoxProviderIN.enc`.
   - Decrypted in RAM via native Rust `AK` key. DEX headers (`dex\n035\0`) are zeroed out in RAM post-initialization.
3. **Cloudflare Worker Shield**:
   - Upstream API secrets, HMAC-MD5 generators, and proxy scrapers live strictly on `backend.hprime.xyz`.
   - Client requests are signed with native Rust HMAC-SHA256 and authenticated with hardware-bound JWTs.
   - Pinned OkHttpClient enforces `Proxy.NO_PROXY` and rejects all non-system CA certificates.
