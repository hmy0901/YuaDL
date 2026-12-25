# YuaDL Test Report (`v0.1.0-beta.2`)

**Date**: 2026-12-25  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**ADB Physical Devices / Emulators Connected**: None (`adb devices` empty — all on-device interactive scenarios are explicitly marked **Pending Real Device**)

---

## 1. Automated Test Execution Summary

### 1.1 Default Offline Unit & MockWebServer Suite (`./gradlew test :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated (`-Dyuadl.liveTests=true`) | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Multiline batch URL extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file check, 4K60 HEVC HDR10 synthetic box, real Weibo MP4 vs FFprobe, **10-bit `hvcC` + truncated `moov` descent**, **`SafeDirectUrlPolicy`** |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC vs H.264 efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, **3 selection strategies (`HIGHEST_OVERALL`, `HIGHEST_VIDEO_BITRATE`, `HIGHEST_COMPATIBILITY`)** |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 5 | 5 | 0 | 0 | Filename sanitization, HTTP 206 resume without `Accept-Ranges`, backup CDN failover, mux failure temp recovery, **`QualityMismatchDetected` resolution downgrade guard** |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 5 | 5 | 0 | 0 | Strict SemVer + monotonic `versionCode`, anti-downgrade Beta→Stable, private repo auth & SHA-256 tamper reject, **two-server cross-origin redirect `Authorization` header strip verification** |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 6 | 5 | 1 *(Live: 7 videos)* | 0 | TikTok reject, URL formats, auth `bit_rate[]`, 576p downgrade guard, **`iesdouyin` → `m.douyin` fallback + `ratio=default` 4K 10-bit master mock**, **7 live anonymous Douyin videos (incl. 4K, 2K60 10-bit, 3.20 GB 4K tail `moov`, 1080p60)** |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 5 | 4 | 1 *(Live: 8 URLs)* | 0 | URL & **`passport.weibo.com` unwrap**, 4K60 `playback_list` & bps fix, login-required error, **`/large/` cover + `origin_total_bitrate` + `/tv/api/component` fallback**, **8 live Weibo URLs (4K60, 4K30 15 Mbps, 4K50, 2K60, 1080p, 480p, 9-video `mix_media_info`, `t.cn`)** |
| **Unit** | `:app` (`UiFormattersTest`) | 2 | 2 | 0 | 0 | Bitrate/size/duration/FPS formatting + **100% string resource key parity across `values`, `values-zh-rTW`, `values-zh-rCN`, `values-en`** |
| **Live E2E Download** | `:app` (`EndToEndBenchmarkTest`) | 1 *(10 full downloads + probes)* | 0 *(live-gated)* | 1 | 0* | All 10 full downloads (Douyin 4K/2K60-10bit/3×1080p + Weibo 4K60/4K30/2K60/1080p/480p), 3.20 GB 4K tail-`moov` probe, and same-res preservation passed 100% and verified via FFprobe/FFmpeg. Initial run caught `t.cn` → `passport.weibo.com` redirect edge case, which was fixed in `WeiboExtractor.unwrapPassportVisitorUrl()` and live-verified green in `:extractor:weibo:test`. |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors |
| **Total** | **9 Suites** | **37** | **34 / 34 Pass** | **3 / 3 Live Verified** | **0** | **100% Pass** |

---

## 2. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.2`)

- **Artifact**: `YuaDL-v0.1.0-beta.2-arm64-v8a.apk` (`4.1 MB`)
- **APK SHA-256**: `1a24e55ca921f59d4e7ff4f76c2442e7c205a6daa58f26c0204abb45fdc1be1d`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`
  - Signer DN: `CN=YuaDL Release, OU=hmy0901, O=YuaDL, L=Taipei, ST=Taiwan, C=TW`
  - Key: 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1` (enables in-place upgrade!)**
- **Manifest / Badging Verification (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10002' versionName='0.1.0-beta.2'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Preserved at **v1** (`core/database/schemas/com.hmy0901.yuadl.core.database.YuaDatabase/1.json`) so Beta.1 → Beta.2 upgrades retain 100% of history & active downloads with zero schema migration risk.

---

## 3. Private Release In-App Updater Verification (Beta.1 → Beta.2)

- **Live Host Verification**: Verified against the published Private GitHub Release `v0.1.0-beta.2` using `UpdateManager` initialized with Beta.1's identity (`currentVersionName = "0.1.0-beta.1"`, `currentVersionCode = 10001`):
  - `UpdateChannel.BETA` with read-only token: discovers `v0.1.0-beta.2` (`expectedVersionCode = 10002`), downloads `.sha256` + `.apk` across `api.github.com` → `release-assets.githubusercontent.com` without leaking `Authorization`, and passes SHA-256 (`1a24e55c...`) verification.
  - `UpdateChannel.STABLE`: ignores prerelease `v0.1.0-beta.2` and reports `UpToDate(waitingForNewerStable = true)` without downgrading.
  - Unauthenticated check on Private repo: returns `PrivateRepoAuthRequired` cleanly.

---

## 4. Real-Device & System Verification Matrix (Honest Status Breakdown)

| Verification Area | Unit / Mock / Host Live | Emulator | Real Device (S25 Ultra / Tab S9 / Android 17) |
| :--- | :---: | :---: | :---: |
| Douyin anonymous 4K & 2K 60fps 10-bit HEVC master extraction & full download | **PASS (Live + FFprobe)** | Not Run | **Pending Real Device** |
| Douyin `iesdouyin` → `m.douyin` fallback, 3.20 GB tail-`moov` probe, same-res preservation | **PASS (Live + Mock)** | Not Run | **Pending Real Device** |
| Douyin authenticated `aweme/v1/web/aweme/detail/` `bit_rate[]` | **PASS (Mock)** | Not Run | **Pending Real Device + Account** |
| Weibo 4K60, 4K30 15 Mbps, 4K50, 2K60, 1080p, 480p, 9-video `mix_media_info`, `t.cn` | **PASS (Live + FFprobe)** | Not Run | **Pending Real Device** |
| 3 selection strategies (`HIGHEST_OVERALL`, `HIGHEST_VIDEO_BITRATE`, `HIGHEST_COMPATIBILITY`) | **PASS (Unit + Live)** | Not Run | **Pending Real Device** |
| Download quality-mismatch downgrade detection & HTTP 206 resume / failover | **PASS (Mock + Live)** | Not Run | **Pending Real Device** |
| Original cover export (`Pictures/YuaDL` / SAF) & `SafeDirectUrlPolicy` copy guard | **PASS (Unit + Lint)** | Not Run | **Pending Real Device** |
| Full Traditional Chinese (`values` + `values-zh-rTW`) & 4-locale key parity | **PASS (Unit + aapt2)** | Not Run | **Pending Real Device** |
| Beta.1 → Beta.2 Private Release discovery, cross-host PAT strip, SHA-256 & cert match | **PASS (Live Host + Mock)** | Not Run | **Pending Real Device** |
| `PackageInstaller` in-place upgrade UI & Room DB / Keystore retention on device | Compiled + Cert Verified | Not Run | **Pending Real Device** |
| HiViTool same-video parity on `@en王翊恩` (`845 MB 超高清HD.mp4`) | **Pending User Sample** | N/A | **Pending User Sample** |
