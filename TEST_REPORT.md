# YuaDL Test Report (`v0.1.0-beta.5`)

**Date**: 2026-12-31  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**ADB Physical Devices / Emulators Connected**: None (`adb devices` empty — all on-device interactive, UI, MediaCodec hardware encoding, and PackageInstaller scenarios are explicitly marked **Pending Real Device**)

---

## 1. Automated Test Execution Summary (`./gradlew test :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC`, `SafeDirectUrlPolicy` |
| **Unit (New)** | `:core:media` (`ImageAndSlideshowTest`) | **2** | **2** | 0 | 0 | PNG/JPEG/WebP VP8X/GIF/MP3 header & trailer parsing, HTML error rejection, `SlideshowPlanCalculator` 16-align, zero-crop aspect preservation, `inSampleSize` OOM guard, music loop/trim/fit/silent, BT.601 ARGB→I420 |
| **SQLite Migration (New)** | `:core:database` (`DatabaseMigrationTest`) | **1** | **1** | 0 | 0 | Verifies `1.json` → `2.json` column parity + executes real `sqlite3` `v1` DDL, inserts legacy Beta.4 row, runs `YuaDatabase.MIGRATION_1_2_STATEMENTS`, confirms 100% row retention (`mediaType='VIDEO'`, `isLocallySynthesized=0`) |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | **6** | **6** | 0 | 0 | Added sortable non-colliding photo/audio/slideshow filenames + `downloadImageAsset` CDN failover & HTML-error integrity rejection |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API no-PAT update, configured PAT unused when public API succeeds, PAT fallback only on `403`/`429`, transient `503` retry without PAT switch, 6h TTL cache + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin redirect `Authorization` strip |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | **9** | **7** | **2** *(2/2 Live PASS)* | 0 | Added photo-note tests (`img_bitrate` `~q80` upgrade, duplicate slot retention, mirror collapse, HTTP `video.play_addr.uri` audio extraction, no fake video, silent photo-note) + live test on `https://v.douyin.com/VydVa8AHacg/` & 7 anonymous 4K/2K60/1080p60 video regressions |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | **9** | **7** | **2** *(2/2 Live PASS)* | 0 | Added multi-photo post test (`largest` original priority, duplicate order preservation, GIF/LivePhoto) + mixed photo+video post separate-card test + live tests on `Ryk8t5vwg`, `RxVVSwSvG`, and 8 video regressions |
| **Unit** | `:app` (`UiFormattersTest`) | 3 | 3 | 0 | 0 | Formatters, **100% key parity across `values`, `values-zh-rTW`, `values-zh-rCN`, `values-en`**, **zero Simplified Chinese wording leakage in `values` & `values-zh-rTW`**, `AppLanguage` tag mapping |
| **Live E2E** | `:app` (`EndToEndBenchmarkTest`) | 1 | 0 *(live-gated)* | 1 | 0 | Verified via live host downloads + FFprobe/FFmpeg/SHA-256 below |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors |
| **Total** | **11 Suites** | **53** | **48 / 48 Pass** | **5** | **0** | **100% Pass** |

---

## 2. Live Kotlin Extractor & Media Verification (`v0.1.0-beta.5`, Anonymous / No Login)

### 2.1 Live Kotlin Extractor Tests (`./gradlew :extractor:douyin:test :extractor:weibo:test --tests "*live*" -Dyuadl.liveTests=true`)
- **User Douyin Photo-Note (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`, `@en王翊恩`)**: **PASS**
  - Classified cleanly as `MediaType.PHOTO_NOTE`, `hasPlatformVideo = false`, `formats = []`, **`58` photos** in original order, Photo #1–#5 upgraded via `img_bitrate` `~q80` to **PROBED `3238×2160` / `3240×2160`**, background music probed as **AAC M4A (`57.0s`, `923,517 B`, `传奇 (弦乐版)（剪辑版）一酥糖`)**.
- **Weibo Multi-Photo (`https://weibo.com/0/Ryk8t5vwg`)**: **PASS**
  - `MediaType.PHOTO_NOTE`, `10` photos in original order, Photo #1 probed live at **`4805×6407` (`7,657,796 B`)** via `largest`.
- **Weibo Mixed Photo + Video (`https://weibo.com/0/RxVVSwSvG`)**: **PASS**
  - Emitted separately as `VIDEO` (`4` formats, top `1440×2560`) and `PHOTO_NOTE` (`1` long original photo `1909×16378`).
- **Douyin Video Regressions (7/7 PASS)**: `7371419627584326947` (`2160×3840` 4K HEVC Master), `7691883287798762787` (`1440×2560` 60fps 10-bit HEVC Master 32.64 Mbps), `7717210418007002408` (`3840×2160` 10-bit HEVC Master 15.06 Mbps), `7336481666707229992` (1080p60 HEVC), + 3 1080p masters.
- **Weibo Video Regressions (8/8 PASS)**: `5359738250595157` (4K60 10.49 Mbps), `1034:4967272104787984` & `http://t.cn/A6WTpbEu` (4K30 15.00 Mbps), `5379056023372977` (4K50), `5379295662049668` (2K60), `1034:4797699866951785` (1080p), `4189191225395228` (480p), `5120561132606436` (9-video mix).

### 2.2 Live Media Downloads, FFprobe, FFmpeg Full Decode & SHA-256 Verification
| Platform / Post | Asset | Declared Dims | FFprobe Actual | Format / Codec | File Size | Full Decode | SHA-256 (prefix) |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| Douyin `7725127792552019593` | Photo #01 (`~q80`) | `2158×1440` | **`3238×2160`** | JPEG | `539,928 B` | **PASS** | `afcefff6403c6c44` |
| Douyin `7725127792552019593` | Photo #02 (`~q80`) | `2158×1440` | **`3238×2160`** | JPEG | `620,594 B` | **PASS** | `d85cefd53cafb25e` |
| Douyin `7725127792552019593` | Photo #05 (`~q80`) | `2160×1440` | **`3240×2160`** | JPEG | `730,468 B` | **PASS** | `4b186475d77b09f2` |
| Douyin `7725127792552019593` | Photo #06 (`url_list`) | `2160×1440` | `2160×1440` | JPEG | `364,538 B` | **PASS** | `7d855e29c59cd605` |
| Douyin `7725127792552019593` | Photo #26 (`url_list`) | `2564×1440` | `2564×1440` | JPEG | `534,293 B` | **PASS** | `1c09624d4d89318d` |
| Douyin `7725127792552019593` | Photo #42 (`url_list`) | `2028×1288` | `2028×1288` | JPEG | `397,870 B` | **PASS** | `eab86729b2e740fb` |
| Douyin `7725127792552019593` | Photo #44 (`url_list`) | `1598×1002` | `1598×1002` | JPEG | `290,012 B` | **PASS** | `c5b88f7162de2a59` |
| Douyin `7725127792552019593` | Background Music | `57s` | `57.00s 44.1kHz 2ch 128kbps` | AAC (M4A) | `923,517 B` | **PASS** | `8cec577b0c93351e` |
| Host FFmpeg Plan Verify *(NOT on-device MediaCodec)* | 5-Photo Slideshow (`2s`/img) | `1616×1080` | `1616×1080 15fps 10.01s` | H.264 + AAC | `1,099,259 B` | **PASS** | `eaad919034ac9cf6` |
| Weibo `Ryk8t5vwg` | Photo #01 (`largest`) | `2048×2730` | **`4805×6407`** | JPEG | `7,657,796 B` | **PASS** | `b20e4f0193c2a4bd` |
| Weibo `Ryk8t5vwg` | Photo #02 (`largest`) | `2048×1536` | **`6989×5242`** | JPEG | `9,129,825 B` | **PASS** | `3a5786f30557144b` |
| Weibo `Ryk8t5vwg` | Photo #03 (`largest`) | `2048×2730` | **`4193×5591`** | JPEG | `7,776,496 B` | **PASS** | `d07244f91f9ba34f` |
| Weibo `RxVVSwSvG` | Mixed Video (`mix[0]`) | `1440×2560` | `1440×2560` | H.264 MP4 | `3,321,537 B` | **PASS** | `369c02c99778b1be` |
| Weibo `RxVVSwSvG` | Mixed Photo (`mix[1]`) | `1909×16378` | **`1909×16378`** | JPEG | `5,731,240 B` | **PASS** | `9fe17d8e077ec556` |

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.5`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.5-arm64-v8a.apk` (`4.4 MB`, `4,588,039 bytes`)
- **APK SHA-256**: `6c3f81dd83ae4cca43f1455b4a227322e605076390866ecd57f0af6cce466d82`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`–`beta.4` (supports in-place upgrade)**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10005' versionName='0.1.0-beta.5'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Non-destructively upgraded **v1 → v2** (`1.json` → `2.json` via explicit `YuaDatabase.MIGRATION_1_2`, zero data loss verified in real SQLite).

---

## 4. Verification Status Matrix (Completed vs Pending Real Device)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| Douyin photo-note (`https://v.douyin.com/VydVa8AHacg/`), 58 photos, `~q80` 3238×2160, M4A BGM, no fake video | **PASS (Live Kotlin + FFprobe)** | **Pending Real Device** |
| Douyin photo-note duplicate slot preservation, mirror collapse, silent photo-note | **PASS (Mock + Unit)** | **Pending Real Device** |
| Weibo multi-photo (`Ryk8t5vwg` 4805×6407 / 6989×5242), GIF (`RyiCHklim`), mixed photo+video (`RxVVSwSvG`) | **PASS (Live Kotlin + FFprobe)** | **Pending Real Device** |
| Douyin 4K/2K60-10bit/1080p60 & Weibo 4K60/4K30/2K60/9-video/`t.cn` regressions | **PASS (Live Kotlin)** | **Pending Real Device** |
| Room `v1 → v2` non-destructive migration & legacy history preservation | **PASS (Real SQLite + Schema)** | **Pending Real Device** |
| Photo/audio/slideshow sortable filenames, `ImageHeaderParser`, CDN failover & integrity checks | **PASS (Unit + Mock)** | **Pending Real Device** |
| Slideshow planner (`SlideshowPlanCalculator` aspect preservation, OOM `inSampleSize`, music loop/trim) & Host FFmpeg verification | **PASS (Unit + Host FFmpeg)** | N/A |
| On-device Android `MediaCodec` + `MediaMuxer` slideshow encoding (`AndroidSlideshowComposer`) | Compile + Lint Verified | **Pending Real Device** |
| Photo gallery thumbnails, `HorizontalPager` swipe lightbox, multi-select, batch cancel/retry UI on Phone & Tablet | Compile + Lint Verified | **Pending Real Device** |
| MediaStore (`Pictures/YuaDL`, `Movies/YuaDL`, `Music/YuaDL`) & SAF export + `ACTION_VIEW`/`ACTION_SEND` MIME routing | Compile + Lint Verified | **Pending Real Device** |
| 4-locale string parity, zero Simplified Chinese leakage in `zh-TW`, Per-app Language | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| GitHub Public API no-PAT Beta.4 → Beta.5 update (`10005 > 10004`, ETag 304, SHA-256, cert) & `PackageInstaller` upgrade | **PASS (Live after release)** | **Pending Real Device** |
