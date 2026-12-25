# YuaDL Test Report (`v0.1.0-beta.4`)

**Date**: 2026-12-25  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**ADB Physical Devices / Emulators Connected**: None (`adb devices` empty — all on-device interactive scenarios are explicitly marked **Pending Real Device**)

---

## 1. Automated Test Execution Summary (`./gradlew test :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC` + truncated `moov`, `SafeDirectUrlPolicy` |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 5 | 5 | 0 | 0 | Filename sanitization, HTTP 206 resume, backup CDN failover, mux failure temp recovery, `QualityMismatchDetected` |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 9 | 9 | 0 | 0 | Public API update without PAT, configured PAT unused when public API succeeds, PAT fallback only on `403`/`429`, transient `503` retry without PAT switch, 6h TTL cache + manual `forceRefresh`, Stable/Beta anti-downgrade, SHA-256 tamper rejection, cross-origin redirect `Authorization` strip |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 6 | 5 | 1 | 0 | Unchanged from verified Beta.2/Beta.3 core (zero regression) |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | **6** | **5** | 1 | 0 | Added `preservesSameResolutionDistinctCodecAndBitrateStreams` (4K60 HEVC HDR10 + 4K60 H.264 SDR both preserved) + extended `hevc`/`av1` `urls` keys |
| **Unit** | `:app` (`UiFormattersTest`) | **3** | **3** | 0 | 0 | Bitrate/size/duration/FPS formatting, **100% key parity across `values`, `values-zh-rTW`, `values-zh-rCN`, `values-en`**, **zero Simplified Chinese wording leakage in `values` & `values-zh-rTW`**, and `AppLanguage.fromLanguageTag(...)` mapping |
| **Live E2E** | `:app` (`EndToEndBenchmarkTest`) | 1 | 0 *(live-gated)* | 1 | 0 | Verified separately via live host FFprobe/FFmpeg/SHA-256/Streamhash run below |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors |
| **Total** | **9 Suites** | **43** | **40 / 40 Pass** | **3** | **0** | **100% Pass** |

---

## 2. Live Media Download, FFprobe, FFmpeg, SHA-256 & Streamhash Verification (`v0.1.0-beta.4`)

All 4 live regression & Weibo highest-quality samples were downloaded directly from official CDNs (anonymous / no login) and verified via `ffprobe`, `ffmpeg -v error -f null -` full decode, `SHA-256`, and `ffmpeg -f streamhash -hash sha256`:

| Sample | Platform | Resolution / FPS | Codec / Profile | Video Bitrate | Audio | File Size | Full Decode | Bit-Exact / Streamhash | SHA-256 (prefix) |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: | :---: |
| `5309402815136304` (`origin_total_bitrate` = 80.91 Mbps) | Weibo | `3840×2160` 60fps | H.264 High | `10,223 kbps` | AAC `128.5 kbps` | `7,429,640 B` (`7.09 MiB`) | **PASS** | **PASS** (`vhash=0, 7326466, 38e6a709947e...`) | `3ed67b1fc4ad` |
| `5359738250595157` (`origin_total_bitrate` = 41.30 Mbps) | Weibo | `3840×2160` 60fps | H.264 High | `10,494 kbps` | AAC `128.0 kbps` | `27,976,532 B` (`26.68 MiB`) | **PASS** | **PASS** | `7f32f3517c6c` |
| `5338655200907501` (same-res dual bitrate: `mp4_hd` vs `mp4_hd_mini`) | Weibo | `640×288` 24fps | H.264 High | `203 kbps` | AAC `64.0 kbps` | `156,816 B` (`153.1 KiB`) | **PASS** | **PASS** | `6e77c3ab9ce2` |
| `7371419627584326947` (Douyin regression) | Douyin | `2160×3840` 30fps | HEVC Main | `6,588 kbps` | AAC `125.5 kbps` | `5,660,126 B` (`5.40 MiB`) | **PASS** | **PASS** | `d1850e36e5c7` |

### Weibo Highest-Quality Deep Research Summary (140 Live Posts × 4 Public Endpoints)
- **Endpoints Probed**: `weibo.com/ajax/statuses/show`, `m.weibo.cn/statuses/show`, `weibo.com/tv/api/component`, `h5.video.weibo.com/api/component`.
- **Key Findings**:
  1. `weibo.com/ajax/statuses/show` provides the complete `playback_list` and richest metadata; `tv/api/component` and `h5.video.weibo.com/api/component` return identical signed `/o0/<id>.mp4` CDN objects; `m.weibo.cn/statuses/show` returns lower quality (no `playback_list`).
  2. `origin_total_bitrate` (observed up to `80.91 Mbps`) is **ingest telemetry only** — no anonymous raw-upload stream bucket exists, and signed CDN URLs (`ssig=`, `Expires=`, `KID=unistore,video`) are cryptographically bound to transcoded `/o0/<id>.mp4` objects.
  3. Across **140 live posts from 9 high-production creators**, **100%** of anonymous streams were `avc1` (H.264 High) SDR (`bt709`), peaking at **4K 60fps (`10.2–10.6 Mbps`)** and **4K 30fps (`15.1 Mbps`)**; **0** anonymous HEVC/AV1/10-bit/HDR streams were exposed (`h265_mp4_hd`, `h265_mp4_ld`, `hevc_mp4_720p` were empty).
  4. Same-resolution distinct-bitrate/codec options are preserved cleanly in `WeiboExtractor`.

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.4`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.4-arm64-v8a.apk` (`4.2 MB`)
- **APK SHA-256**: `9490f2c55b6cd5dad6beef8ead83eb2295e53ce0115d088c1b1701211e53b076`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1`, `v0.1.0-beta.2`, and `v0.1.0-beta.3` (supports in-place upgrade)**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10004' versionName='0.1.0-beta.4'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Preserved unchanged at **v1** (`1.json`) for seamless data retention across Beta.3 → Beta.4 upgrades.

---

## 4. Verification Status Matrix (Verified vs Unverified / Pending Real Device)

| Verification Area | Automated / Host Live | Real Device / User Account |
| :--- | :---: | :---: |
| Weibo 4-endpoint comparison & 140-post anonymous quality census | **PASS (Live)** | N/A |
| Weibo `origin_total_bitrate` non-downloadability & 4K60 FFprobe/FFmpeg/SHA-256/Streamhash | **PASS (Live)** | **Pending Real Device** |
| Weibo **signed-in / VIP** vs anonymous highest-quality comparison | N/A (no user cookies in host env) | **Pending Real Device + User Account** |
| Weibo **HiViTool** same-video highest-quality comparison | N/A (no Weibo HiViTool sample provided) | **Pending User Sample** |
| Douyin anonymous 4K HEVC regression (`7371419627584326947`) | **PASS (Live + Unit)** | **Pending Real Device** |
| Per-app Language (`AppCompatDelegate.setApplicationLocales`, `locales_config`, `autoStoreLocales`) | **PASS (Unit + Lint + `aapt2`)** | **Pending Real Device** |
| 100% string key parity & zero Simplified Chinese wording leakage in `zh-TW` | **PASS (Unit)** | **Pending Real Device** |
| Language switch without interrupting background downloads or losing ViewModel state | Code & Activity lifecycle verified | **Pending Real Device** |
| Android System Settings → App Languages bidirectional sync (Android 13–17) | Manifest & `onResume` sync verified | **Pending Real Device** |
| GitHub Public API no-PAT Beta.3 → Beta.4 update (`10004 > 10003`, ETag 304, SHA-256, cert) | **PASS (Live after release)** | **Pending Real Device** |
| Beta.3 → Beta.4 `PackageInstaller` in-place upgrade & settings/history/login retention | Cert & Room v1 Verified | **Pending Real Device** |
