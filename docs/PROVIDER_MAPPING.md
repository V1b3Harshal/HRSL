# HRSL Provider Mapping & Architectural Reference Guide
> **CONFIDENTIAL ARCHITECTURAL SPECIFICATION**
> This document preserves the mapping between the public creative UI display names, internal bytecode keys, upstream sources, and Cloudflare Worker contracts. Future AI agents and developers must consult this table for debugging and extensions.

---

## 1. Master Provider Translation Matrix

| Rank | UI Display Name | Internal Key (Smali) | Upstream Domain / Endpoint | Engine / Architecture | Worker Route |
| :---: | :--- | :--- | :--- | :--- | :--- |
| **1** | **Velvet Turbo** | `velvetm` / `netflixm` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **Cobalt Turbo** | `cobaltm` / `primevideom` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **Solaris Turbo** | `solarism` / `hotstarm` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **Fable+ Turbo** | `fablem` / `disneym` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **Apex Hero** | `apexherom` / `marvelm` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **Cosmos Turbo** | `cosmosm` / `star warsm` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **1** | **ToonCraft Turbo** | `tooncraftm` / `pixarm` | `https://net52.cc/mobile/` | In-Memory DEX (`CNCVerseMobile.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse_mobile`) |
| **2** | **Velvet Master** | `velvet` / `netflix` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **Cobalt Master** | `cobalt` / `prime video` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **Solaris Master** | `solaris` / `hotstar` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **Fable+ Master** | `fable` / `disney` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **Apex Action** | `apexhero` / `marvel` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **Cosmos Galaxy** | `cosmos` / `star wars` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **2** | **ToonCraft Studio** | `tooncraft` / `pixar` | `https://netmirror.gg` | In-Memory DEX (`CNCVerse.enc`) + Edge Recipe | `/api/v1/pipeline/recipe` (`cncverse`) |
| **3** | **Kitsune Anime** | `kitsuneanime` / `piratexplay` | `https://piratexplay.cc` | In-Memory DEX (`Piratexplay.enc`) + MultiAudioHelper | `/api/v1/stream/seed` (KV Cache) |
| **4** | **Onyx 4K UHD** | `onyx4k` / `4k hdhub` | `https://4khdhub.one` | In-Memory DEX (`FourKHDHub.enc`) + Archive Filter | `/api/v1/stream/seed` (KV Cache) |
| **5** | **Atlas Global** | `atlasglobal` / `moviebox` | `https://apig.inmoviebox.com` | Cloudflare Worker BFF Proxy + D1 Cache | `/api/v1/stream/resolve`, `/api/v1/feed` |
| **6** | **Tarang Regional** | `tarangregional` / `movieboxin` | `https://api3.aoneroom.com` | Cloudflare Worker BFF Proxy + D1 Cache | `/api/v1/stream/resolve`, `/api/v1/feed` |

---

## 2. Core Security & Stealth Architecture

1. **Recompiled Plugin Bytecode (`assets/hrsl_plugins/*.enc`)**:
   - All provider names are recompiled inside the smali bytecode to their respective code network names (`KitsuneAnime`, `Onyx4K`, `AtlasGlobal`, `TarangRegional`, `VelvetM`, `CobaltM`, etc.).
   - No scrapers, trademarks, or obvious names exist anywhere in the DEX files.
2. **Encrypted In-Memory Execution**:
   - Plugins live on disk solely as AES-256-GCM ciphertexts.
   - Decrypted in RAM via native Rust `AK` key. DEX headers (`dex\n035\0`) are zeroed out in RAM post-initialization.
3. **Cloudflare Worker Shield**:
   - Upstream API secrets and proxy scrapers live strictly on `backend.hprime.xyz`.
   - Pinned OkHttpClient enforces `Proxy.NO_PROXY` and rejects all non-system CA certificates.
