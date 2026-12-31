# YuaDL Test Report (`v0.1.0-beta.8`)

**Date**: 2026-12-31  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**Android Runtime Audit (Honest Block Report)**:
- **Physical ADB Devices**: None (`adb devices` empty).
- **Android Emulator**: **BLOCKED** — `/dev/kvm` ACL restricts access to `root` and `kvm` (user `mikeyuan` lacks KVM permission) and x86_64 emulator rejects `-no-accel`. Per security & honesty guidelines, host permissions were NOT escalated and on-device Android `MediaCodec` (GPU 16-tap Catmull-Rom bicubic unified display, Live Photo `SurfaceTexture` OES frame decoding, super-4K `3240×5760`) as well as Samsung Gallery single-file Motion Photo 1.0 compatibility are explicitly marked **Pending Real Device (Galaxy S25 Ultra / Tab S9)**.
- **`androidTest` Instrumentation Suite**: Compiled cleanly via `./gradlew :app:compileDebugAndroidTestKotlin` (`SlideshowComposerReproTest`, covering checkerboard 1:1 geometry, unified display mode, motion photo slideshow assets, and 58-photo Auto/9:16 + blocked-candidate consent tests), ready to run immediately on any connected ADB Android device.

---

## 1. Automated Test Execution Summary (`./gradlew test :app:compileDebugAndroidTestKotlin :app:lintDebug :app:assembleRelease --offline`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live / Perf-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC`, `SafeDirectUrlPolicy` |
| **Unit + 1:1 Tiled Rasterizer** | `:core:media` (`ImageAndSlideshowTest`) | 10 | 10 | 0 | 0 | `3240×2160 → 9:16 = 3240×5760`, `1920×1080 → 9:16 = 1926×3424`, 16×16 alignment, AUTO 1:1, mixed EXIF + odd sizes + small photo, overflow guard, non-silent block + candidates, 58-photo `1,710` frames, pixel-exact tiled NDC rasterization, `DiagnosticsSanitizer` |
| **Unit (Beta.8 NEW)** | `:core:media` (`Beta8MediaAndUnifiedSlideshowTest`) | **6** | **6** | 0 | 0 | `PRESERVE_QUALITY_UNIFIED_DISPLAY` equal-size upscaling (never downscales/crops, retention ≤ 100.0%) vs strict 1:1 preservation, `catmullRomWeight` / `resampleArgbBicubic`, `ImageHeaderParser` real GIF/APNG/WebP/HEIF/MotionPhoto container inspection, pure-Kotlin `GifFrameDecoder` multi-frame LZW decoding, `MotionPhotoPackager` lossless EXIF + SHA-256 MP4 round-trip & invalid input guards |
| **SQLite Migration (Upgraded)** | `:core:database` (`DatabaseMigrationTest`) | **1** | **1** | 0 | 0 | Verifies `1.json → 2.json → 3.json → 4.json → 5.json` schema parity + executes real `sqlite3` migrations for **`v1→v5`**, **`v2→v5`**, **`v3→v5`**, and **`v4→v5`** (`pairId`, `motionType`, `motionOutputMode`, `motionVideoUrl`, `motionBackupUrlsJson`, `telemetrySummary`, `progressStage`, `companionUri`, `companionFileName`), confirming 100% Beta.1–Beta.7 row retention |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 6 | 6 | 0 | 0 | Resumable >4GB download, HTTP 206, backup failover, `probeRangeOrStreamDirect` 0-wasted-request HTTP 200 compatibility, post-mux unified rounding & anti-truncation filenames, image integrity checks |
| **MockWebServer + Cache (Beta.8 NEW)** | `:core:downloader` (`Beta8DownloaderAndCacheTest`) | **5** | **5** | 0 | 0 | Safe bounded 2–4 segment HTTP 206 + `If-Range` + strong `ETag` download & bit-exact SHA-256 parity, HTTP 412/200 clean single-stream fallback, `429`/`503` `Retry-After` backoff, `HostHealthTracker` mirror failover, `VerifiedAssetCache` atomic SHA-256 hit/miss + corruption rejection + LRU/TTL hygiene |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API no-PAT update, configured PAT unused when public succeeds, PAT fallback only on `403`/`429`, `503` retry without PAT, 6h TTL cache + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin `Authorization` strip |
| **MockWebServer + Live (Expanded)** | `:extractor:douyin` (`DouyinExtractorTest`) | **11** | **8** | **3** *(3/3 Live PASS)* | 0 | Photo-note + **Beta.8 mock `slidesinfo?aid=6383` Live Photo extraction** + live `7725308479224946662` (100 items, 66 Live), `7725127792552019593` (58 photos), and 7 anonymous 4K/2K60/1080p60 video regressions |
| **MockWebServer + Live (Expanded)** | `:extractor:weibo` (`WeiboExtractorTest`) | **11** | **8** | **3** *(3/3 Live PASS)* | 0 | Multi-photo (`largest`), mixed photo+video, `longText`, **Beta.8 mock LivePhoto (`video_hd` > `video` > `video_src` + backups) & GIF preservation** + live `RyiCHklim` (GIF), `Ryk8t5vwg`, `RxVVSwSvG`, and 8 video regressions |
| **Unit** | `:app` (`UiFormattersTest`, `DownloadOrchestratorLogicTest`) | 5 | 5 | 0 | 0 | Unified `DurationRounding`, **100% key parity across 4 locales (`433 keys × 4`)**, **zero Simplified Chinese leakage in `values` & `values-zh-rTW`**, `AppLanguage` mapping, `isLegacyMisclassifiedPhotoNoteVideo()` guard |
| **Live E2E & Perf Benchmarks** | `:app` (`EndToEndBenchmarkTest`, `DownloadPerformanceBenchmarkTest`) | **3** | 0 *(live/perf-gated)* | **3** *(Executed separately: PASS)* | 0 | Real-network 3-run Beta.7 vs Beta.8 speed, warm cache, segmented transfer, and P0-A live 4-slot packaging benchmarks |
| **Instrumentation Compile** | `:app:compileDebugAndroidTestKotlin` | — | **PASS** | — | 0 | `SlideshowComposerReproTest` compiles cleanly (execution Pending Real Device) |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | 0 blocking Lint errors (74 non-blocking warnings) |
| **Total** | **15 Suites** | **80** | **71 / 71 Pass** | **9** | **0** | **100% Pass** |

---

## 2. Live Regression, P0-A / P0-B Host Auxiliary & P0-C Real-Network Benchmarks (`v0.1.0-beta.8`, Anonymous / No Login)

### 2.1 Live Kotlin Extractor Regression Suite (`-Dyuadl.liveTests=true --rerun-tasks` — **20 / 20 PASS**)
- **P0-A Douyin Live Photo Slides (`https://www.iesdouyin.com/share/slides/7725308479224946662/`, `@en王翊恩工作室`)**: **PASS** — `100` items (`66` Live Photos + `34` static originals), Slot #1 still `2160×3840`, Slot #1 motion **`2160×3840` 50.0fps HEVC Master (`7,774,068 B`, `master=true`)**, BGM present.
- **Douyin 58-Photo Note (`https://v.douyin.com/VydVa8AHacg/` → `7725127792552019593`, `@en王翊恩`)**: **PASS** — `58` photos (`p0 = 3238×2160 PROBED`), AAC BGM `57,000 ms`, `923,517 B`.
- **Douyin Anonymous Video Regressions (7/7 PASS)**: `7371419627584326947` (`2160×3840` 30fps HEVC Master), `7691883287798762787` (`1440×2560` 60fps 10-bit HEVC 32.64 Mbps), `7717210418007002408` (`3840×2160` 29.97fps 10-bit HEVC 15.06 Mbps), `7336481666707229992` (1080p60 HEVC), `6961737553342991651`, `6953975910773099811`, `6963263655114722595`.
- **P1 Weibo Live Animated GIF (`RyiCHklim` → `5381747434848422`)**: **PASS** — `9` photos including `1` animated GIF (`540×960`, `6,370,328 B`, original `.gif` preserved).
- **Weibo Video, Multi-Photo & Mixed Regressions (10/10 PASS)**: `5359738250595157` (4K60), `1034:4967272104787984` & `http://t.cn/A6WTpbEu` (4K30 15.00 Mbps), `5379056023372977` (4K50), `5379295662049668` (2K60), `1034:4797699866951785` (1080p), `4189191225395228` (480p), `5120561132606436` (9-video mix), `Ryk8t5vwg` (`10` photos, `p0 = 4805×6407`), `RxVVSwSvG` (mixed `1440×2560` video + `1909×16378` photo).

### 2.2 Host FFmpeg/FFprobe Auxiliary Verification *(Explicitly Auxiliary — NOT On-Device Android MediaCodec)*
- **P0-A Real `7725308479224946662` Slot #1 + Motion Slideshow**:
  - Master `ratio=default`: `2160×3840` 50fps HEVC, `110` frames, `2.205s`, audio present, `frameDiffMAE(0.2s→1.5s) = 20.16`, `fileSha = 6adf8d1875348a1b`, `streamhash = 3cb0f01b572bd9bd...`, **0 decode errors**.
  - Direct 720p (`play_addr`): `720×1280` 30fps H.264, `67` frames, `2.233s`, `frameDiffMAE = 20.01`, `fileSha = e4b53904578261b6`.
  - Motion Slideshow Aux: `4.000s`, live segment `frameDiffMAE(0.2s→1.5s) = 20.09`, static segment `frameDiffMAE(2.3s→3.5s) = 0.00`.
  - 4-Slot Paired Download + Lossless Motion Photo 1.0 Packing (`#1`, `#2`, `#30`, `#100`): **4/4 `mp4ShaExact = true`**.
- **P0-B Independent Synthetic 3:2 Set (`3240×2160`, `2160×1440`, `1620×1080` on `3240×5760` canvas)**:
  - `PRESERVE_QUALITY_UNIFIED_DISPLAY`: **All 3 slides decoded at identical `3240×2160`** (`(0,1800)..(3239,3959)`).
  - `PRESERVE_ORIGINAL_PIXELS` (Strict 1:1): Decoded at `3240×2160`, `2160×1440`, `1622×1080` (±2px lossy chroma edge).

### 2.3 P0-C Real-Network Before vs After Performance Summary (`-Dyuadl.perfBench=true`, 3-Run Median)
- **58-Photo + BGM (`7725127792552019593`, `28,076,203 B`, 100% SHA-256 parity)**:
  - Beta.7 Slideshow Sequential (`conc=1`): **`86,380 ms`** (`12,660–145,408 ms`, `0.31 MiB/s`)
  - Beta.7 Batch (`conc=3`, photos only): **`10,578 ms`** (`6,694–11,002 ms`, `2.45 MiB/s`)
  - **Beta.8 Cold Cache (`conc=4`, 58p+BGM)**: **`4,521 ms`** (`4,488–5,237 ms`, **`5.92 MiB/s`**, `0` failures) — **19.1× faster than Beta.7 slideshow / 2.34× faster than Beta.7 batch**
  - **Beta.8 Warm Shared Cache (`VerifiedAssetCache`)**: **`185 ms`** (`182–188 ms`, `59/59` cache hits, `0` network requests) — **467× faster**
- **Single-File 16.5 MiB Douyin HEVC (`6961737553342991651`, `17,318,448 B`, exact SHA-256 `3d3de669d118442a...`)**:
  - Beta.7 Baseline (1-stream): **`4,068 ms`** (`3,993–4,376 ms`, `4.06 MiB/s`)
  - Beta.8 Control (same-window 1-stream): **`4,857 ms`** (`4,803–5,148 ms`, `3.40 MiB/s`)
  - **Beta.8 Safe Segmented (`3` segments, HTTP 206 + `If-Range` + strong `ETag`)**: **`2,534 ms`** (`2,339–2,642 ms`, **`6.52 MiB/s`**, `0` failures) — **1.92× faster than same-window 1-stream / 1.61× faster than Beta.7 baseline**
- **Extract `7725127792552019593` (Honest Variance Disclosure)**: Beta.7 median `34,894 ms` (`2,524–66,034 ms`) vs Beta.8 median `82,839 ms` (`3,915–87,175 ms`; runs 1–2 encountered cold dual-stack IP connect timeouts prior to pool warmup; warmed run 3 = `3,915 ms`).

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.8`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.8-arm64-v8a.apk` (`4.92 MiB`, `5,163,455 bytes`)
- **APK SHA-256**: `0d5bf67290879200263cab477da650f3d71c4c82b002dafca9b765f856a8bab4`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`–`beta.7`**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10008' versionName='0.1.0-beta.8'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdkVersion='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Non-destructively upgraded **v1 → v2 → v3 → v4 → v5** (`1.json`–`5.json`, zero data loss verified in real SQLite3).
- **Sensitive Data Audit**: Diff & release asset scan confirmed zero hardcoded PATs, cookies, private keys, keystore passwords, or signed CDN query strings.

---

## 4. Verification Status Matrix (Verified vs Pending Real Device)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| **P0-A Douyin Live Photos (`7725308479224946662`, `slidesinfo?aid=6383`, 100 items / 66 Live, 4K 50fps HEVC Master, Paired DL + Motion Photo 1.0 SHA-256)** | **PASS (Live + Unit + Host FFprobe/FFmpeg)** | **Pending Real Device (App preview playback, paired files, & Experimental Samsung Gallery Motion Photo 1.0 icon/playback)** |
| **P0-B Unified Display Size (`PRESERVE_QUALITY_UNIFIED_DISPLAY` GPU Catmull-Rom Bicubic, never downscales/crops) & Strict 1:1 Preservation** | **PASS (Unit + Host FFmpeg 3:2 Synthetic Aux)** | **Pending Real Device (Hardware `MediaCodec` + GLES2 bicubic shader output & super-4K)** |
| **P0/P1 Motion Photos in Local Slideshow (`MediaCodec` OES + `GifFrameDecoder` + `MotionAudioPolicy` + unsupported container fail)** | **PASS (Unit + `androidTest` Compile + Host FFmpeg Aux)** | **Pending Real Device (Hardware `MediaCodec` OES decode/encode)** |
| **P0-C High-Speed Pipeline (HTTP/2 pool, `HostHealthTracker`, `conc=4`, Safe 2–4 Seg Range + `If-Range`, `VerifiedAssetCache`, Telemetry, Staged UI)** | **PASS (MockWebServer + Live 3-Run Bench: 19.1× cold / 467× warm / 1.92× seg)** | **Pending Real Device (UI staged progress & real-world Wi-Fi/5G throughput)** |
| **P1 Weibo Animated GIF (`RyiCHklim`) & LivePhoto (`video_hd` > `video` > `video_src`)** | **PASS (Live GIF + Mock LivePhoto)** | **Real Weibo LivePhoto: Pending User Sample** |
| **Room `v1→v5`, `v2→v5`, `v3→v5`, `v4→v5` Non-Destructive Migration** | **PASS (Real SQLite3 + `1.json`–`5.json`)** | **Pending Real Device (In-place Beta.7 → Beta.8 upgrade)** |
| **4-Locale Parity (`433 keys × 4`) & Zero Simplified Chinese Leakage in `zh-TW`** | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| **Public No-PAT Beta.7 → Beta.8 OTA Check (`10008 > 10007`, SHA-256, Cert Match)** | **Verified immediately after GitHub Release** | **Pending Real Device (`PackageInstaller` in-place upgrade)** |

---

## 5. Real-Device Acceptance Steps (Samsung Galaxy S25 Ultra / Galaxy Tab S9)

1. **In-Place Public No-PAT Upgrade (Beta.7 → Beta.8)**:
   - On a device running `v0.1.0-beta.7`, open **設定 → 立即檢查更新** (Beta channel, no PAT needed) and install `v0.1.0-beta.8`, or sideload `YuaDL-v0.1.0-beta.8-arm64-v8a.apk`.
   - Confirm all existing Beta.1–Beta.7 Downloads, History, Settings (including any explicitly saved Beta.7 slideshow fit mode!), and logins survive cleanly (`v4 → v5` Room migration).
2. **P0-A — Douyin Live Photos (`https://www.iesdouyin.com/share/slides/7725308479224946662/`)**:
   - Parse the link on Home → confirm **100 張媒體** with **66 張實況動態照片** badge and BGM.
   - Tap Slot #1 to open full-screen lightbox (`PhotoLightboxDialog`) → confirm live 4K 50fps motion video plays smoothly with audio mute/unmute toggle.
   - Download Slot #1 using default **完整動態照片（預設配對輸出）** → confirm both the `2160×3840` still JPEG and companion `2160×3840` 50fps HEVC MP4 save cleanly and can be played from History Detail Sheet.
   - *(Optional Experimental Test)* In **設定**, switch Motion Photo Output Mode to **單檔 Motion Photo 1.0（實驗性）**, download Slot #1, open it in **Samsung Gallery** and confirm whether the native Motion Photo play icon activates cleanly (and report back!).
3. **P0-B — Unified Photo Display Size vs Strict 1:1 (`https://v.douyin.com/VydVa8AHacg/`)**:
   - Open **本機合成影片（需編碼）** → verify new unset default is **保留畫質並統一顯示尺寸** (while an existing user who explicitly chose Strict 1:1 in Beta.7 keeps their saved choice!).
   - Verify preview shows `100.0%` pixel retention (never `>100%`) plus upscaled count and scale range, and compose a `9:16` or `AUTO` slideshow → verify smaller photos (`2160×1440`, `1598×1002`) match the visual width/height of `3240×2160` photos cleanly with zero downscaling and zero cropping.
   - Switch to **保留原圖解析度（1:1 延伸黑底）** and verify strict 1:1 behavior remains intact.
4. **P0/P1 — Motion Photos in Local Slideshow**:
   - From `7725308479224946662`, select 2 Live Photos + 1 Static Photo → tap **本機合成影片（需編碼）** with **保留動態照片動作** + **靜音動態段並保留背景音樂** → confirm the exported MP4 plays real live motion frames in original order during the Live Photo slides and still frames on the static slide.
5. **P0-C — Download Speed, Shared Cache & Staged Progress**:
   - Batch download all 58 photos from `7725127792552019593` (default concurrency `4`) → observe smooth staged progress (`解析中` / `探測中` / `下載中` / `寫入儲存`) and telemetry summary in Download Detail Sheet.
   - Immediately trigger **本機合成影片** on the same 58 photos → confirm near-instant shared cache hit (`VerifiedAssetCache`) with zero redundant network re-download!
   - Download a large single MP4 (>15 MB, e.g. `6961737553342991651`) with segmented download enabled in Settings → confirm faster transfer and clean playback.
6. **P1 — Weibo Animated GIF (`RyiCHklim`)**:
   - Parse `https://weibo.com/.../RyiCHklim` → confirm animated GIF preview plays inside `PhotoLightboxDialog` and downloads as original `.gif` without static flattening.
