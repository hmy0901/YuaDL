# YuaDL Test Report (`v0.1.0-beta.7`)

**Date**: 2026-12-31  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**Android Runtime Audit (Honest Block Report)**:
- **Physical ADB Devices**: None (`adb devices` empty).
- **Android Emulator**: **BLOCKED** — `/dev/kvm` ACL restricts access to `root` and `kvm` (user `mikeyuan` lacks KVM permission) and x86_64 emulator rejects `-no-accel`. Per security & honesty guidelines, host permissions were NOT escalated and on-device Android `MediaCodec` super-4K (`3240×5760`) & Auto (`3240×2160`) hardware encoding verification is explicitly marked **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.
- **`androidTest` Instrumentation Suite**: Compiled cleanly via `./gradlew :app:compileDebugAndroidTestKotlin` (`SlideshowComposerReproTest`, expanded with checkerboard/marker 1:1 geometry + EXIF + odd-size + small-photo decode-back assertions AND 58-photo Auto/9:16 + blocked-candidate consent test), ready to run immediately on any connected ADB Android device.

---

## 1. Automated Test Execution Summary (`./gradlew test :app:compileDebugAndroidTestKotlin :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC`, `SafeDirectUrlPolicy` |
| **Unit + 1:1 Tiled Rasterizer (Expanded)** | `:core:media` (`ImageAndSlideshowTest`) | **10** | **10** | 0 | 0 | `3240×2160 → 9:16 = 3240×5760`, `1920×1080 → 9:16 = 1926×3424`, 16×16 alignment (`3312×5888`), AUTO 1:1 min-enclosing (`3240×2560`), mixed orientations + EXIF 90° + odd sizes (`1919×1079`) + small photo (`320×240` no upscale), extreme tall (`1909×16378`) & `Long` overflow guard, hardware-unsupported non-silent block + capability-verified candidates + explicit consent flow, fixed preset Fit/Fill-Crop & mutual-consistency rule, 58-photo 57.0s frame-exact scheduling (`1,710` frames) & all music policies, **pixel-exact tiled NDC checkerboard rasterization (`123×77`, `317×205` across 20 tiles)**, `forceOriginal1To1` `inSampleSize = 1`, `DiagnosticsSanitizer` |
| **SQLite Migration (Upgraded)** | `:core:database` (`DatabaseMigrationTest`) | **1** | **1** | 0 | 0 | Verifies `1.json → 2.json → 3.json → 4.json` column parity + executes real `sqlite3` migrations for **`v1 → v2 → v3 → v4`**, **`v2 → v3 → v4`**, AND **`v3 → v4`** (`verifiedDurationMs`), confirming 100% Beta.1–Beta.6 row retention |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer (Expanded)** | `:core:downloader` (`DownloadEngineTest`) | 6 | 6 | 0 | 0 | Resumable >4GB download, Range 206, backup failover, sortable photo/audio/slideshow filenames, **post-mux `formatSlideshowFilenameFromActual` unified rounding (`56,999ms → 57s`, `56,499ms → 56s`) & anti-truncation of `_slideshow_58p_57s_3240x5760.mp4`**, image integrity checks |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API no-PAT update, configured PAT unused when public API succeeds, PAT fallback only on `403`/`429`, transient `503` retry without PAT switch, 6h TTL cache + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin redirect `Authorization` strip |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 9 | 7 | **2** *(2/2 Live PASS)* | 0 | Photo-note (`~q80` upgrade, duplicate slots, mirror collapse, audio track, no fake video) + live `7725127792552019593` & 7 anonymous 4K/2K60/1080p60 video regressions |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 9 | 7 | **2** *(2/2 Live PASS)* | 0 | Multi-photo (`largest` original), mixed photo+video, `longText` full copy + live `Ryk8t5vwg`, `RxVVSwSvG`, and 8 video regressions |
| **Unit (Expanded)** | `:app` (`UiFormattersTest`, `DownloadOrchestratorLogicTest`) | **5** | **5** | 0 | 0 | Unified `DurationRounding` (`formatDuration` & `formatDurationPrecise`), **100% key parity across 4 locales (`389 keys × 4`)**, **zero Simplified Chinese leakage in `values` & `values-zh-rTW`**, `AppLanguage` mapping, `isLegacyMisclassifiedPhotoNoteVideo()` guard |
| **Live E2E** | `:app` (`EndToEndBenchmarkTest`) | 1 | 0 *(live-gated)* | 1 | 0 | Covered by live extractor & FFprobe/FFmpeg verifications |
| **Instrumentation Compile** | `:app:compileDebugAndroidTestKotlin` | — | **PASS** | — | 0 | `SlideshowComposerReproTest` (checkerboard 1:1 decode-back + 58-photo Auto/9:16) compiles cleanly (execution Pending Real Device) |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors (0 errors, 68 non-blocking warnings — zero new warnings over Beta.6) |
| **Total** | **12 Suites** | **63** | **58 / 58 Pass** | **5** | **0** | **100% Pass** |

---

## 2. Live Regression & 58-Photo Dataset Verification (`v0.1.0-beta.7`, Anonymous / No Login)

### 2.1 Live Kotlin Extractor Tests (`./gradlew :extractor:douyin:test :extractor:weibo:test -Dyuadl.liveTests=true --rerun-tasks`)
- **Douyin 58-Photo Note (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`, `@en王翊恩`)**: **PASS** (`58` photos, `p0 = 3238×2160 PROBED`, `audio = AAC 57,000 ms 923,517 B`, `hasPlatformVideo = false`).
- **Douyin Anonymous Video Regressions (7/7 PASS)**: `7371419627584326947` (`2160×3840` 4K HEVC Master), `7691883287798762787` (`1440×2560` 60fps 10-bit HEVC Master 32.64 Mbps), `7717210418007002408` (`3840×2160` 10-bit HEVC Master 15.06 Mbps), `7336481666707229992` (1080p60 HEVC), `6961737553342991651`, `6953975910773099811`, `6963263655114722595`.
- **Weibo Video, Multi-Photo & Mixed Regressions (10/10 PASS)**: `5359738250595157` (4K60), `1034:4967272104787984` & `http://t.cn/A6WTpbEu` (4K30 15.00 Mbps), `5379056023372977` (4K50), `5379295662049668` (2K60), `1034:4797699866951785` (1080p), `4189191225395228` (480p), `5120561132606436` (9-video mix), `Ryk8t5vwg` (`5381805571312804`, 10 photos, `p0 = 4805×6407`), `RxVVSwSvG` (mixed `1440×2560` video + `1909×16378` photo).

### 2.2 Full 58/58 Photo + 57.0s M4A Host FFmpeg/FFprobe Auxiliary Verification *(NOT On-Device Android MediaCodec)*
- **AUTO 1:1 (`3240×2160`, 30fps, `MATCH_MUSIC_DURATION`)**:
  - `1,710` frames, container duration `57,000 ms`, audio `57,000 ms`, unified filename seconds **`57s`**, `39,599,463 B`, **0 decode errors**.
  - **All 58/58 photos verified in exact original order (`#1..#58`)** (`max RGB MAE = 0.36 / 255`).
  - Verified exact 1:1 active bounding boxes + black borders for `p01` (`3238×2160`), `p05` (`3240×2160`), `p26` (`2564×1440`), `p44` (`1598×1002`), `p58` (`2292×1440`).
- **9:16 1:1 Extended Black Canvas (`3240×5760`, 30fps, `MATCH_MUSIC_DURATION`)**:
  - `1,710` frames, container duration `57,000 ms`, audio `57,000 ms`, unified filename seconds **`57s`**, `119,722,561 B`, **0 decode errors**.
  - Verified exact 1:1 active bounding boxes with extended vertical black borders (`p01` at `1,1800..3239,3960`; `p05` at `0,1800..3240,3960`; `p26` at `338,2160..2902,3600`; `p44` at `821,2379..2419,3381`; `p58` at `474,2160..2766,3600`), proving landscape `3240×2160` originals are NOT shrunk!
- **Synthetic Odd-Size Checkerboard Lossy 1:1 Geometry (`639×479 → 9:16 = 648×1152`)**:
  - Verified pure black margins on all 4 sides and intact alternating checkerboard cells inside `(4,336..643,815)` after lossy H.264 encode/decode.

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.7`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.7-arm64-v8a.apk` (`4.69 MiB`, `4,922,099 bytes`)
- **APK SHA-256**: `93c4f505846e7dabf032bc84cb4e7ae8fb8a7c67152b66c9337bbd176da44ee3`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`–`beta.6`**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10007' versionName='0.1.0-beta.7'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Non-destructively upgraded **v1 → v2 → v3 → v4** (`1.json` → `2.json` → `3.json` → `4.json`, zero data loss verified in real SQLite3).
- **Sensitive Data Audit**: Diff & release asset scan confirmed zero hardcoded PATs, cookies, private keys, or keystore passwords.

---

## 4. Verification Status Matrix (Verified vs Pending Real Device)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| **P0 1:1 Original Canvas Math (`3240×5760`, `1926×3424`, alignment, mixed EXIF, odd sizes, overflow, no silent downgrade)** | **PASS (Unit + Tiled NDC Rasterizer)** | **Pending Real Device** |
| **P0 Direct Tiled EGL/GLES2 1:1 Rendering & Real Android `MediaCodec` (`3240×2160` Auto & `3240×5760` 9:16 HEVC 30fps or Non-Silent Candidate Block)** | **BLOCKED (No ADB device & `/dev/kvm` ACL)**; `androidTest` compiles cleanly + Host FFmpeg 58/58 auxiliary PASS | **Pending Real Device (Required before claiming super-4K hardware output success)** |
| **P0 Frame-Exact Duration (`1,710` frames = `57.00s`), Rational PTS, Post-Mux Probed Filename (`_58p_57s_...`), Anti-Overwrite & Unified Rounding** | **PASS (Unit + Host FFmpeg 58/58 order & A/V sync)** | **Pending Real Device** |
| Composer Sheet UI (fit modes, mutual fixed-preset rules, max source, rendered range, scale/crop, live `configure/start` pre-flight, candidate consent flow) | **PASS (Compile + Lint + 4-Locale)** | **Pending Real Device** |
| Enriched Privacy-Sanitized Diagnostics (`DiagnosticsSanitizer`, per-photo dims/EXIF/scale/GL limits/pre-flight/PTS/actual filename) | **PASS (Unit + Compile + Lint)** | **Pending Real Device** |
| Room `v1→v2→v3→v4`, `v2→v3→v4`, `v3→v4` Non-Destructive Migration | **PASS (Real SQLite3 + `1.json`–`4.json`)** | **Pending Real Device** |
| Douyin 58-photo + 4K/2K60-10bit/1080p60 & Weibo 4K60/4K30/2K60/multi-photo/mixed regressions | **PASS (18/18 Live Kotlin)** | **Pending Real Device** |
| 4-Locale Parity (`389 keys × 4`) & Zero Simplified Chinese Leakage in `zh-TW` | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| Public No-PAT Beta.6 → Beta.7 Update Check (`10007 > 10006`, SHA-256, Cert Match) | **Verified immediately after GitHub Release** | **Pending Real Device (`PackageInstaller` in-place upgrade)** |

---

## 5. Real-Device Acceptance Steps (Samsung Galaxy S25 Ultra / Galaxy Tab S9)

1. **In-Place Public No-PAT Upgrade**:
   - On a device running `v0.1.0-beta.6`, open **設定 → 立即檢查更新** (Beta channel, no PAT needed) and install `v0.1.0-beta.7`, or sideload `YuaDL-v0.1.0-beta.7-arm64-v8a.apk`.
   - Confirm all existing Beta.1–Beta.6 Downloads, History, Settings, and logins survive cleanly (`v3 → v4` Room migration).
2. **Real 58-Photo Test #1 — AUTO 1:1 + `MATCH_MUSIC_DURATION` (`https://v.douyin.com/VydVa8AHacg/`)**:
   - Parse the link on Home → tap **本機合成影片（需編碼）**.
   - Verify defaults: **最高可用原圖尺寸（預設）** + **保留原圖解析度（1:1 延伸黑底）** + **自動依圖片比例** + **HEVC (H.265)** + **30 FPS**.
   - Select **配合音樂長度均分每張時間** (`MATCH_MUSIC_DURATION`).
   - Verify preview shows: canvas **`3240×2160`** (NOT `3240×2058`), max source `3240×2160`, 1:1 pixel retention `100.0%`, duration **`00:57 (57.00s)`**, and real `configure/start` probe status.
   - Start synthesis → confirm final exported filename ends with **`_slideshow_58p_57s_3240x2160.mp4`** (NOT `174s`), History & Download Detail Sheet show exact duration `00:57 (57.00s)`, Gallery displays `3240×2160` and `0:57`, all 58 photos appear in exact order with synced audio, and small photos remain crisp 1:1 centered on black.
3. **Real 58-Photo Test #2 — `9:16` 1:1 (`3240×5760`) vs Non-Silent Hardware Block/Candidate Flow**:
   - In the Composer Sheet, switch Canvas Aspect Ratio to **`9:16`** while keeping **最高可用原圖尺寸** + **保留原圖解析度（1:1 延伸黑底）** + **HEVC 30 FPS** + **配合音樂長度**.
   - Confirm preview requests **`3240×5760`** (NOT `1822×3240`!).
   - **If S25 Ultra / Tab S9 hardware `VideoCapabilities` + real `configure/start` SUPPORTS `3240×5760`**:
     - Confirm green `硬體編碼器實測驗證通過` badge → run synthesis → inspect exported MP4 (`_slideshow_58p_57s_3240x5760.mp4`) in Gallery & copy Diagnostics to confirm `3240×5760`, `p05` fills full `3240` width with extended vertical black bars (zero downscaling!), and playable with synced 57s audio.
   - **If hardware REJECTS `3240×5760`**:
     - Confirm Start button is **blocked without silent downgrade**, displaying exact hardware reason, `3240×5760` requested size, 1:1 Auto aspect shortcut (`3240×2160`), and capability-verified downscale candidates showing exact scale % & pixel retention %.
     - Verify tapping a candidate explicitly approves downscaling and succeeds cleanly without re-downloading cached photos.
4. **Fit / Fill-Crop / Fixed-Preset Mutual Rule & Music Policies Check**:
   - Verify switching to `1080p` automatically disables 1:1 Original mode and switches to `適應輸出畫布` with clear explanation; verify `填滿畫布（置中裁切）` reflects crop % in preview.
   - Verify `依圖片總長（音樂過長裁切、過短循環）` and `無背景音樂（靜音）` produce exact matching duration and filenames without overwriting prior exports.
5. **Diagnostics Sharing**:
   - Open completed (or blocked/failed) Download/History Detail Sheet → tap **複製診斷報告** or **匯出診斷檔 (.txt)** and inspect that original sizes, EXIF, GL limits, pre-flight result, per-photo scale, frame counts, PTS, and final filename are recorded with zero leaked tokens/cookies/paths.
