# YuaDL Test Report (`v0.1.0-beta.6`)

**Date**: 2026-12-31  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**Android Runtime Audit (Honest Block Report)**:
- **Physical ADB Devices**: None (`adb devices` empty).
- **Android 15 x86_64 Emulator (`yuadl_api35_test`)**: **BLOCKED** — `/dev/kvm` ACL restricts access to `root`, `kvm`, and `lightdm` (`mikeyuan` lacks KVM permission) and Android Emulator v37 rejects `-no-accel` on x86_64. Per security & honesty rules, permissions were NOT escalated and on-device `MediaCodec` verification is explicitly marked **BLOCKED / Pending Real Device (Galaxy S25 Ultra / Tab S9)**.
- **`androidTest` Instrumentation Suite**: Compiled cleanly via `./gradlew :app:compileDebugAndroidTestKotlin` (`SlideshowComposerReproTest`), ready to execute immediately once a real Android device is connected via ADB.

---

## 1. Automated Test Execution Summary (`./gradlew test :app:compileDebugAndroidTestKotlin :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC`, `SafeDirectUrlPolicy` |
| **Unit (Expanded)** | `:core:media` (`ImageAndSlideshowTest`) | **5** | **5** | 0 | 0 | Image/audio header parsing, `ORIGINAL_MAX` / `4K` / `1080p` no-upscale planner, hardware `EncoderConstraint` clamping & explicit `PlanAdjustment` (zero silent downgrade), non-degrading `computeInSampleSize`, BT.601 ARGB→I420, **`DiagnosticsSanitizer` secret/cookie/PAT/URL/path redaction** |
| **SQLite Migration (Upgraded)** | `:core:database` (`DatabaseMigrationTest`) | **1** | **1** | 0 | 0 | Verifies `1.json` → `2.json` → `3.json` column parity + executes real `sqlite3` migrations for **both `v1 → v2 → v3` (Beta.1–4) AND `v2 → v3` (Beta.5)** + description backfill query, confirming 100% row retention |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 6 | 6 | 0 | 0 | Resumable >4GB download, Range 206, backup failover, sortable photo/audio/slideshow filenames, `usedUrl` tracking, image integrity checks |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API no-PAT update, configured PAT unused when public API succeeds, PAT fallback only on `403`/`429`, transient `503` retry without PAT switch, 6h TTL cache + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin redirect `Authorization` strip |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 9 | 7 | **2** *(2/2 Live PASS)* | 0 | Photo-note (`~q80` upgrade, duplicate slots, mirror collapse, audio track, no fake video) + live `7725127792552019593` & 7 anonymous 4K/2K60/1080p60 video regressions |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 9 | 7 | **2** *(2/2 Live PASS)* | 0 | Multi-photo (`largest` original), mixed photo+video, `longText` full copy + live `Ryk8t5vwg`, `RxVVSwSvG`, and 8 video regressions |
| **Unit (New + Existing)** | `:app` (`UiFormattersTest`, `DownloadOrchestratorLogicTest`) | **5** | **5** | 0 | 0 | Formatters, **100% key parity across 4 locales (378 keys × 4)**, **zero Simplified Chinese leakage in `values` & `values-zh-rTW`**, `AppLanguage` mapping, **`isLegacyMisclassifiedPhotoNoteVideo()` guard** |
| **Live E2E** | `:app` (`EndToEndBenchmarkTest`) | 1 | 0 *(live-gated)* | 1 | 0 | Covered by live extractor & FFprobe/FFmpeg verifications |
| **Instrumentation Compile** | `:app:compileDebugAndroidTestKotlin` | — | **PASS** | — | 0 | `SlideshowComposerReproTest` compiles cleanly (execution Pending Real Device) |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors (0 errors, 68 non-blocking warnings) |
| **Total** | **12 Suites** | **58** | **53 / 53 Pass** | **5** | **0** | **100% Pass** |

---

## 2. Live Regression & 58-Photo Dataset Verification (`v0.1.0-beta.6`, Anonymous / No Login)

### 2.1 Live Kotlin Extractor Tests (`-Dyuadl.liveTests=true`)
- **Douyin 58-Photo Note (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`, `@en王翊恩`)**: **PASS** (`58` photos, `p0 = 3238×2160 PROBED`, `audio = AAC 57.0s 923,517 B`, `hasPlatformVideo = false`).
- **Douyin Anonymous Video Regressions (7/7 PASS)**: `7371419627584326947` (`2160×3840` 4K HEVC Master), `7691883287798762787` (`1440×2560` 60fps 10-bit HEVC Master 32.64 Mbps), `7717210418007002408` (`3840×2160` 10-bit HEVC Master 15.06 Mbps), `7336481666707229992` (1080p60 HEVC), + 3 1080p masters.
- **Weibo Video, Multi-Photo & Mixed Regressions (10/10 PASS)**: `5359738250595157` (4K60), `1034:4967272104787984` & `http://t.cn/A6WTpbEu` (4K30 15.00 Mbps), `5379056023372977` (4K50), `5379295662049668` (2K60), `1034:4797699866951785` (1080p), `4189191225395228` (480p), `5120561132606436` (9-video mix), `Ryk8t5vwg` (10 photos, `p0 = 4805×6407`), `RxVVSwSvG` (mixed `1440×2560` video + `1909×16378` photo).

### 2.2 Full 58/58 Photo Download + Host FFmpeg/FFprobe Verification *(NOT On-Device MediaCodec)*
- Downloaded & `FFprobe`-verified **58/58 photos** (`52` JPEG + `6` WebP, `26,295,776 B` / `25.08 MiB`, `28` distinct resolutions `1598×1002`..`3240×2160`) + `bgm.m4a` (`923,517 B`, `57.0s`, AAC 44.1 kHz 2ch, SHA-256 `8cec577b0c93351e`).
- Host FFmpeg (`libopenh264` + lossless AAC stream-copy looped to `116.01s`) verified the `ORIGINAL_MAX` planner canvas (`3232×2048`, 30fps, BT.709, `45,500,013 B`, SHA-256 `2d17d41ebe315bc7`, **0 FFmpeg decode errors**).

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.6`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.6-arm64-v8a.apk` (`4.62 MiB`, `4,841,127 bytes`)
- **APK SHA-256**: `a4769316704dadc853c454ca39871b7708c6c02bfaa093c99f3f79333a0aaa59`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`–`beta.5`**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10006' versionName='0.1.0-beta.6'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Non-destructively upgraded **v1 → v2 → v3** (`1.json` → `2.json` → `3.json`, zero data loss verified in real SQLite3).

---

## 4. Verification Status Matrix (Verified vs BLOCKED / Pending Real Device)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| **P0 Slideshow `MediaCodec` + EGL14/GLES2 Surface 58-photo encoding (`IllegalArgumentException` bug acceptance)** | **BLOCKED (No ADB device & `/dev/kvm` ACL)**; Compile + Unit + `androidTest` Compile PASS | **Pending Real Device (Required for Final Bug Acceptance)** |
| Slideshow planner (`ORIGINAL_MAX`/4K/2K/1080p/720p, 6 orientations, no-upscale, hardware clamping, non-degrading `inSampleSize`) | **PASS (Unit + Host FFmpeg 58/58)** | **Pending Real Device** |
| Privacy-sanitized diagnostic reports (`DiagnosticsSanitizer`, copy/SAF `.txt` export) & verified staging preservation | **PASS (Unit + Compile + Lint)** | **Pending Real Device** |
| Download & History Detail Sheets, complete original copy (`SelectionContainer` + Copy All + Weibo `longText`), N/A vs Unknown | **PASS (Compile + Lint + 4-Locale)** | **Pending Real Device** |
| Safe single/batch multi-select delete, active cancel confirmation, shared-file protection, Clear Failed, Staging Cache cleanup | **PASS (Compile + Lint)** | **Pending Real Device** |
| Legacy Beta.4 misclassified Douyin photo-note video retry guard (`isLegacyMisclassifiedPhotoNoteVideo`) | **PASS (Unit)** | **Pending Real Device** |
| Room `v1 → v2 → v3` & `v2 → v3` non-destructive migration & copy backfill | **PASS (Real SQLite3 + Schemas)** | **Pending Real Device** |
| Douyin 58-photo + 4K/2K60-10bit/1080p60 & Weibo 4K60/4K30/2K60/multi-photo/mixed regressions | **PASS (18/18 Live Kotlin + FFprobe)** | **Pending Real Device** |
| 4-locale parity (378 keys × 4) & zero Simplified Chinese leakage in `zh-TW` | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| Public no-PAT Beta.5 → Beta.6 update check (`10006 > 10005`, ETag 304, SHA-256, cert match) | **PASS (Live after release)** | **Pending Real Device (`PackageInstaller` in-place upgrade)** |

---

## 5. Real-Device Verification & Diagnostic Collection Steps (Samsung Galaxy S25 Ultra / Galaxy Tab S9)

1. **In-Place Upgrade Check**: On a device with `v0.1.0-beta.5` installed, open **Settings → Check for Updates** (no PAT needed, Beta channel) or install `YuaDL-v0.1.0-beta.6-arm64-v8a.apk` directly. Confirm existing Downloads, History, Settings, and logins survive cleanly (`v2 → v3` Room migration).
2. **Legacy Failed Task Check**: Locate any old Beta.4 failed Douyin video record in Downloads; verify tapping Retry does NOT re-download broken audio and instead switches to Home to Re-parse. Tap any Download/History card to inspect full copy, details, and multi-select removal.
3. **58-Photo Local Slideshow Verification (`https://v.douyin.com/VydVa8AHacg/`)**:
   - Parse the link on Home → verify full original caption expands/copies cleanly.
   - Tap **本機合成影片（需編碼）** → verify hardware encoder query displays real device HEVC/H.264 encoder, exact canvas preview (`3232×2048` at `ORIGINAL_MAX`), and estimated file size.
   - Start synthesis → confirm card shows **`本機合成（需編碼）`** while downloading/encoding/verifying and switches to **`本機合成（已編碼）`** ONLY after verified completion.
   - Play exported MP4 in Gallery/System Player and check: playable, all 58 photos in exact order, no cropping, audio/video sync, matches chosen resolution/FPS/codec.
4. **If Any Error Occurs (Zero Root / ADB Needed)**:
   - Confirm staging preservation badge (`已保留驗證通過的暫存素材，重試可免重新下載圖片`) appears on the failed card.
   - Tap the failed card → tap **複製診斷報告** or **匯出診斷檔 (.txt)** and share the sanitized `.txt` file for exact hardware stage analysis.
