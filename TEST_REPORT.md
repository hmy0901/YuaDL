# YuaDL Test Report (`v0.1.0-beta.9`)

**Date**: 2027-01-02  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**Android Runtime Audit (Honest Block Report)**:
- **Physical ADB Devices**: None (`adb devices` empty).
- **Android Emulator**: **BLOCKED** — `/dev/kvm` ACL restricts access to `root` and `kvm` (user `mikeyuan` lacks KVM permission) and x86_64 emulator rejects `-no-accel`. Per security & honesty guidelines, host permissions were NOT escalated; on-device Android `MediaCodec`/GLES OES rendering (Smart Auto Live Photo OES, GPU 16-tap Catmull-Rom bicubic, super-4K), Samsung Gallery single-file Motion Photo 1.0 playback, and real-device screen-off / lock-screen / Doze / Samsung One UI background download tests are explicitly marked **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.
- **`androidTest` Instrumentation Suite**: Compiled cleanly via `./gradlew :app:compileDebugAndroidTestKotlin` (`SlideshowComposerReproTest`, expanded with Beta.9 Smart Auto natural full-bleed checkerboard verification), ready to run immediately on any connected ADB Android device.

---

## 1. Automated Test Execution Summary (`./gradlew test :app:compileDebugAndroidTestKotlin :app:lintDebug :app:assembleRelease --offline`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live / Perf-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC`, `SafeDirectUrlPolicy` |
| **Unit + 1:1 Tiled Rasterizer** | `:core:media` (`ImageAndSlideshowTest`) | 10 | 10 | 0 | 0 | `3240×2160 → 9:16 = 3240×5760`, `1920×1080 → 9:16 = 1926×3424`, 16×16 alignment, AUTO 1:1, mixed EXIF + odd sizes + small photo, overflow guard, non-silent block + candidates, 58-photo `1,710` frames, pixel-exact tiled NDC rasterization, `DiagnosticsSanitizer` |
| **Unit** | `:core:media` (`Beta8MediaAndUnifiedSlideshowTest`) | 6 | 6 | 0 | 0 | Unified Display equal-size upscaling vs strict 1:1, Catmull-Rom bicubic, GIF/APNG/WebP/HEIF/MotionPhoto container inspection, `GifFrameDecoder`, `MotionPhotoPackager` |
| **Unit (Beta.9 NEW — P0-A)** | `:core:media` (`Beta9SmartAutoAndOesTest`) | **7** | **7** | 0 | 0 | Reproduces Beta.8 `3240×3840` side bars vs Beta.9 Smart Auto `3240×4320` (`3:4`, 76/91 full-bleed); majority `9:16` → `2160×3840`; `9:16` + `3240×2160` → `3240×5760` & 4K hardware-block `qualityPreservingRatioAlternatives` FIRST; `3:2` multi-res unified full-bleed; deterministic tie-break & `hasNoClearMajority`; `PhotoDimension.fromVideoTrack` (crop/SAR/rotation) & bit-identical static/GIF/OES `computeUnifiedRenderGeometry`; strict 1:1 untouched & `1909×16378` overflow safety |
| **SQLite Migration (Upgraded)** | `:core:database` (`DatabaseMigrationTest`) | **1** | **1** | 0 | 0 | Verifies `1.json`–`6.json` schema parity + executes real `sqlite3` migrations across **all 5 paths**: **`v1→v6`**, **`v2→v6`**, **`v3→v6`**, **`v4→v6`**, **`v5→v6`** (`autoRetryCount`, `waitReason`, `nextRetryAtEpochMs`, `lastHttpStatus`, `expectedValidator`, `backgroundEventsJson`), confirming 100% Beta.1–Beta.8 row retention |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`, `Beta8DownloaderAndCacheTest`) | 11 | 11 | 0 | 0 | Resumable >4GB download, HTTP 206, backup failover, bounded 2–4 segment `If-Range` + `ETag`, `VerifiedAssetCache` atomic SHA-256 + LRU/TTL |
| **MockWebServer + DNS (Beta.9 NEW — P0-B & P1)** | `:core:downloader` (`Beta9BackgroundRecoveryTest`) | **4** | **4** | 0 | 0 | Mid-transfer socket disconnect → single-stream `If-Range` + HTTP 206 resume with 100% SHA-256 parity; server ETag change mid-sleep → HTTP 200 clean restart with ZERO corrupt stitching; `classifyRecoverability` & `isExpiredMediaUrlHttpStatus` (`403`/`410` vs `429`/`503`/IO vs `404`/integrity); RFC 8305 `InterleavedDualStackDns` IPv6-first interleaving + 120s per-IP cooldown & 3-min healthy promotion (IPv6 never dropped) |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API no-PAT update, PAT fallback only on `403`/`429`, `503` retry without PAT, 6h TTL + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin `Authorization` strip |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 11 | 8 | 3 *(3/3 Live PASS)* | 0 | Photo-note, `slidesinfo?aid=6383` Live Photos (`7725308479224946662`), `7725127792552019593` (58p), and 7 anonymous video regressions |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 11 | 8 | 3 *(3/3 Live PASS)* | 0 | Multi-photo (`largest`), mixed photo+video, `longText`, mock LivePhoto & live GIF (`RyiCHklim`), `Ryk8t5vwg`, `RxVVSwSvG`, and 8 video regressions |
| **Unit (Expanded)** | `:app` (`UiFormattersTest`, `DownloadOrchestratorLogicTest`) | **7** | **7** | 0 | 0 | **100% key parity across 4 locales (`472 keys × 4`)**, **zero Simplified Chinese leakage in `values` & `values-zh-rTW`**, `BackgroundHealthDiagnostics` ring buffer + secret/cookie/PAT/signed-URL sanitization, `DownloadStatus` wait/recovery states, legacy video guard |
| **Live E2E & Perf Benchmarks** | `:app` (`EndToEndBenchmarkTest`, `DownloadPerformanceBenchmarkTest`) | 4 | 0 *(live/perf-gated)* | 4 *(Executed separately: PASS)* | 0 | 20/20 live platform regression + Beta.9 P1 cold/warm extraction & live `7725308479224946662` Smart Auto audit |
| **Instrumentation Compile** | `:app:compileDebugAndroidTestKotlin` | — | **PASS** | — | 0 | `SlideshowComposerReproTest` (incl. Beta.9 Smart Auto test) compiles cleanly (`Pending Real Device` execution) |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | 0 blocking Lint errors (84 non-blocking warnings) |
| **Total** | **17 Suites** | **94** | **84 / 84 Offline Pass** | **10** | **0** | **100% Pass** |

---

## 2. Live Regression, Host FFmpeg Auxiliary & P1 Benchmarks (`v0.1.0-beta.9`, Anonymous / No Login)

### 2.1 Live Kotlin Extractor & E2E Regression Suite (`-Dyuadl.liveTests=true --rerun-tasks` — **PASS**)
- **Douyin (`DouyinExtractorTest` 11/11, `0` skipped)**: `7725308479224946662` (100 items, 66 Live Photos, 4K 50fps HEVC Master), `7725127792552019593` (58 photos + 57s AAC BGM), and 7 anonymous video regressions (`7371419627584326947` 4K HEVC, `7691883287798762787` 2K60 10-bit HEVC, `7717210418007002408` 3.20 GB 4K 10-bit tail-`moov`, `7336481666707229992` 1080p60 HEVC vs 1080p30 H.264, `6961737553342991651`, `6953975910773099811`, `6963263655114722595`).
- **Weibo (`WeiboExtractorTest` 11/11, `0` skipped)**: `RyiCHklim` (GIF `540×960` preserved verbatim), `Ryk8t5vwg` (`10` photos `largest` up to `6989×5242`), `RxVVSwSvG` (mixed video + `1909×16378`), `5359738250595157` (4K60), `1034:4967272104787984` & `http://t.cn/A6WTpbEu` (4K30 15.0 Mbps), `5379056023372977` (4K50), `5379295662049668` (2K60), `1034:4797699866951785` (1080p), `4189191225395228` (480p), `5120561132606436` (9-video mix).
- **Live P0-A Smart Auto Plan Audit on Real 100-Item Post `7725308479224946662`** *(Note: do not assume this post is identical to unattached user screenshots without user confirmation)*:
  - **Beta.8 Legacy (`LEGACY_MIN_ENCLOSING`)**: `3240×3840` (`0/100` natural full-bleed, avg visible area `84.2%`).
  - **Beta.9 Smart Auto (`SMART_DOMINANT_RATIO`)**: **`3240×4320` (`3:4`)**, **`72/100` natural full-bleed**, avg visible area **`93.5%`**, clusters `3:4 (72), 2:3 (11), 9:16 (6), 4:3 (6)`, `100.0%` original resolution preserved.

### 2.2 Host FFmpeg/FFprobe Auxiliary Verification *(Explicitly Auxiliary — NOT Android MediaCodec/GLES)*
- Synthetic high-contrast checkerboard + bright edge-border marker suite (`540×960` static PNG, 6-frame animated GIF, 15-frame Live Photo MP4, plus `1080×720` landscape `3:2` photo):
  - **Beta.9 Smart Auto `9:16` (`540×960`, `4.000s`)**: `bbox_static = (0, 0, 540, 960)`, `bbox_gif = (0, 0, 540, 960)`, `bbox_live = (0, 0, 540, 960)` (**bit-identical 100% full-bleed across static, GIF, and MP4 with zero side bars!**), `bbox_land = (0, 300, 540, 660)` (centered vertically with necessary top/bottom bars, zero crop).
  - **Beta.8 Legacy `0.84375` (`810×960` proxy of `3240×3840`)**: `bbox_legacy = (134, 0, 674, 960)` (reproduces ~540px left/right black bars at `3240×3840`).
  - **Genuine Multi-Frame Motion**: `motion_delta(gif) = 8.86`, `motion_delta(live_mp4) = 7.31` (confirmed real multi-frame animation, NOT frozen frame 0).

### 2.3 P1 Cold & Warm Extraction Latency Benchmark (`-Dyuadl.perfBench=true`, 3-Run Median, Real Production Client)
- **Target**: Douyin 58-photo note `https://v.douyin.com/VydVa8AHacg/` (`7725127792552019593`), resetting `HostHealthTracker` & evicting `ConnectionPool` before every cold run:
  - **Cold Extraction (Beta.9)**: **`3,359 ms`** median (`3,144–4,148 ms`) vs Beta.8 **`82,839 ms`** (`3,915–87,175 ms`) — **24.7× faster** *(honest variance note: live CDN IPv6/IPv4 edge reachability also fluctuates by network window)*.
  - **Warm Extraction (Beta.9)**: **`2,425 ms`** median (`2,006–2,658 ms`) vs Beta.8 warmed **`3,915 ms`** — **1.61× faster**.

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.9`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.9-arm64-v8a.apk` (`5.05 MiB`, `5,292,355 bytes`)
- **APK SHA-256**: `8e241a54ed6d88db05a922df667859e8c6c6f767048b67cfccb41309b4c49abe`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`–`beta.8`**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10009' versionName='0.1.0-beta.9'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdkVersion='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Non-destructively upgraded **v1 → v2 → v3 → v4 → v5 → v6** (`1.json`–`6.json`, zero data loss verified in real SQLite3).
- **Sensitive Data Audit**: Full diff & untracked file audit confirmed zero hardcoded PATs, cookies, private keys, keystore passwords, or signed CDN query strings.

---

## 4. Verification Status Matrix (Verified vs Pending Real Device)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| **P0-A Smart Auto Canvas (`SMART_DOMINANT_RATIO`, Long-safe preserve-quality, tie-break, `qualityPreservingRatioAlternatives`, Legacy backup, Strict 1:1 untouched)** | **PASS (Unit 7/7 + Live `7725308479224946662` + Host FFmpeg Aux)** | **Pending Real Device (Composer Sheet UI, hardware `MediaCodec` + GLES OES output, super-4K)** |
| **P0-A Unified Static/GIF/Live Photo OES Geometry & Track Crop/SAR/Rotation** | **PASS (Unit + `androidTest` Compile + Host FFmpeg Aux)** | **Pending Real Device (Hardware `SurfaceTexture` OES bicubic/nearest decoding & orientation)** |
| **P0-B Screen-Off / Lock-Screen / Doze Background Download Stability (FGS `dataSync|mediaProcessing`, bounded `PARTIAL_WAKE_LOCK`, UIDT Job, WorkManager recovery, `If-Range` resume, `403/410` URL refresh, `WAITING_FOR_*` states, diagnostics, optional Settings card)** | **PASS (MockWebServer + Unit + SQLite `v1..v5→v6` + Lint)** | **Pending Real Device (Physical unplugged screen-off 30s/2m/5m+, Doze, Wi-Fi↔5G, Samsung One UI)** |
| **P1 Cold & Warm Extraction Latency (`InterleavedDualStackDns` RFC 8305 + single-fetch `probeRemoteAudio`)** | **PASS (Unit + Live 3-Run Bench: Cold `3,359 ms` / Warm `2,425 ms`)** | **Pending Real Device (Mobile 5G/Wi-Fi dual-stack)** |
| **Live Douyin & Weibo Regressions (20/20)** | **PASS (Live Anonymous)** | **Pending Real Device** |
| **4-Locale Parity (`472 keys × 4`) & Zero Simplified Chinese Leakage in `zh-TW`** | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| **Public No-PAT Beta.8 (`10008`) → Beta.9 (`10009`) OTA Check** | **Verified immediately after GitHub Release** | **Pending Real Device (`PackageInstaller` in-place upgrade)** |

---

## 5. Real-Device Acceptance Checklist (Samsung Galaxy S25 Ultra / Galaxy Tab S9)

1. **In-Place Public No-PAT Upgrade (Beta.8 → Beta.9, Room `v5 → v6`)**:
   - On a device running `v0.1.0-beta.8`, open **設定 → 立即檢查更新** (Beta channel, no PAT) and install `v0.1.0-beta.9`.
   - Confirm all existing Beta.1–Beta.8 Downloads, History, Settings, and logins survive cleanly.
2. **P0-A — Smart Auto Canvas, Natural Full-Bleed & Live Photo OES Rendering**:
   - Open a mixed portrait + landscape / Live Photo album (e.g., `7725308479224946662` and/or the user's own album from screenshots `54380.png`/`54378.png`) → tap **本機合成影片（需編碼）**.
   - Verify **智慧主要比例（預設）** is active, preview shows the dominant ratio, cluster distribution, natural full-bleed count, and black-bar note; verify Live Photo slots reflect motion dimensions.
   - Compose and play the output MP4: confirm matching portrait photos & Live Photos fill edge-to-edge without unintended left/right black bars (unlike Beta.8 `3240×3840`), Live Photos play genuine multi-frame motion with correct orientation/aspect, and switching to **舊版最大外接畫布（備援）** or **嚴格 1:1** still works cleanly.
   - If a canvas exceeds hardware limits, confirm **quality-preserving ratio alternatives** appear FIRST before user-consented downscale options.
3. **P0-B — Screen-Off / Lock-Screen / Doze Download Stability (Unplugged!)**:
   - Unplug USB/charger! Test downloading (a) a large single MP4 (>15 MB), (b) 58-photo batch (`7725127792552019593`), and (c) Live Photo paired batch while turning the screen OFF for **30s**, **2 minutes**, and **5+ minutes**:
     - Confirm foreground notification stays visible with Pause/Cancel actions and transfers continue or cleanly transition to **`等待系統排程中`** / **`等待網路中`** (never falsely failing on brief sleep/handover) and auto-resume cleanly.
   - Test **Wi-Fi ↔ 5G handover** and **Airplane Mode 15s → Off**: confirm task enters **`等待網路中`** with partial progress preserved and auto-resumes when network returns with intact playback.
   - Test **Manual Pause** on an active or waiting task: confirm auto-recovery NEVER overrides user `PAUSED`.
   - Test **Screen-Off Local Slideshow Encoding**: if Samsung/Android blocks hardware `MediaCodec` while screen is off, confirm task moves to **`等待系統排程中` (`BACKGROUND_CODEC`)** with staged photos preserved and auto-resumes when returning to foreground!
   - Inspect **設定 → 背景與熄屏下載穩定性（選用）**: confirm live battery/background/notification status and optional Samsung One UI tip display accurately, and verify **複製／匯出診斷報告** includes sanitized monotonic lifecycle events with zero leaked cookies/PATs/signed URLs.
4. **P1 — Cold Parse Responsiveness**:
   - Force-stop & cold-launch YuaDL, paste `https://v.douyin.com/VydVa8AHacg/`, and verify smooth parsing latency.
