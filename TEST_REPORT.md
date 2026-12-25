# YuaDL Test Report (`v0.1.0-beta.3`)

**Date**: 2026-12-25  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**ADB Physical Devices / Emulators Connected**: None (`adb devices` empty — all on-device interactive scenarios are explicitly marked **Pending Real Device**)

---

## 1. Pre-Public Security & Compliance Audit (`hmy0901/YuaDL` Private → Public)

Executed across full Git history (`git log --all -p`), all branches (`main`, `feat/v0.1.0-beta.2`), all tags (`v0.1.0-beta.1`, `v0.1.0-beta.2`), and all GitHub Release assets prior to visibility conversion:
- **Secrets / Credentials Scan**: **PASS** — Zero PATs, cookies, tokens, `.jks`/`.keystore`, signing passwords, private keys, or personal emails (all commits use `hmy0901@users.noreply.github.com`).
- **Research & Media Exclusion**: **PASS** — Zero tracked research directories (`/data/Antigravity/YuaDL-research`), zero `.apk`/`.mp4`/`.part` binaries, zero unauthorized HiViTool artifacts or reverse-engineered code.
- **License Compatibility**: **PASS** — `AGPL-3.0-only` verbatim `LICENSE`; all runtime APK dependencies are `Apache-2.0`.
- **Result**: Safely transitioned `hmy0901/YuaDL` to **Public**, preserving all commits, tags, and releases.

---

## 2. Automated Test Execution Summary (`./gradlew test :app:lintDebug :app:assembleRelease`)

| Test Category | Module / Suite | Total | Passed (Offline) | Live-Gated | Failed | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Batch share text extraction, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 5 | 5 | 0 | 0 | Truncated file, 4K60 HDR10, real Weibo MP4 vs FFprobe, 10-bit `hvcC` + truncated `moov`, `SafeDirectUrlPolicy` |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 6 | 6 | 0 | 0 | Watermark priority, HEVC efficiency, 4K60 HDR, Douyin 576p guard, manual override/cap, 3 selection strategies |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 5 | 5 | 0 | 0 | Filename sanitization, HTTP 206 resume, backup CDN failover, mux failure temp recovery, `QualityMismatchDetected` |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | **9** | **9** | 0 | 0 | Strict SemVer + monotonic `versionCode` (`10003`), **public API update without PAT**, **configured PAT unused when public API succeeds**, **PAT fallback only on rate limit (`403`/`429`)**, **transient `503` retry without switching to PAT**, **TTL cache + manual `forceRefresh`**, Stable/Beta anti-downgrade, SHA-256 tamper rejection, **cross-origin redirect `Authorization` header strip** |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 6 | 5 | 1 | 0 | Unchanged from verified Beta.2 core (all offline unit/mock tests pass) |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 5 | 4 | 1 | 0 | Unchanged from verified Beta.2 core (all offline unit/mock tests pass) |
| **Unit** | `:app` (`UiFormattersTest`) | 2 | 2 | 0 | 0 | Bitrate/size/duration/FPS formatting + **100% key parity across `values`, `values-zh-rTW`, `values-zh-rCN`, `values-en`** |
| **Live E2E** | `:app` (`EndToEndBenchmarkTest`) | 1 | 0 *(live-gated)* | 1 | 0 | Unchanged from verified Beta.2 (10 FFprobe-verified downloads) |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | — | 0 | Zero blocking Lint errors |
| **Total** | **9 Suites** | **41** | **38 / 38 Pass** | **3** | **0** | **100% Pass** |

---

## 3. Signed ARM64-v8a Release APK Verification (`v0.1.0-beta.3`)

- **Artifact**: `release-artifacts/YuaDL-v0.1.0-beta.3-arm64-v8a.apk` (`4.2 MB`)
- **APK SHA-256**: `ab8ff4059754975b3677d32f5143b813c8fd4cf6658b712719e97d48db7e7eaf`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`, 4096-bit RSA
  - **Signer Cert SHA-256**: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56` — **EXACT MATCH with `v0.1.0-beta.1` and `v0.1.0-beta.2` (supports in-place upgrade)**
- **Badging (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10003' versionName='0.1.0-beta.3'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Database Schema**: Preserved unchanged at **v1** (`1.json`) for seamless data retention across Beta.2 → Beta.3 upgrades.

---

## 4. Live Public Release Update Verification (Beta.2 → Beta.3, NO PAT)

Verified live against the newly published Public Prerelease `v0.1.0-beta.3` on `https://api.github.com/repos/hmy0901/YuaDL/releases` with **zero authentication / no PAT**:
1. **Discovery (`UpdateChannel.BETA`, from `0.1.0-beta.2` / `10002`)**: Unauthenticated `GET /repos/hmy0901/YuaDL/releases` returns HTTP `200`, discovers `v0.1.0-beta.3` (`expectedVersionCode = 10003`), ignores `v0.1.0-beta.2` & `v0.1.0-beta.1`.
2. **Channel Isolation (`UpdateChannel.STABLE`)**: Ignores prerelease `v0.1.0-beta.3`, reports `UpToDate(waitingForNewerStable = true)` without downgrading.
3. **Public Asset Download (`browser_download_url`, NO PAT)**: Downloads both `.sha256` and the full `4.2 MB` `.apk` directly via public URLs, verifies SHA-256 `ab8ff4059754975b3677d32f5143b813c8fd4cf6658b712719e97d48db7e7eaf` exact match, and confirms `apksigner` certificate SHA-256 matches Beta.2 (`3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56`).

---

## 5. Verification Status Matrix (Honest Real-Device Boundary)

| Verification Area | Automated / Host Live | Real Device (S25 Ultra / Tab S9) |
| :--- | :---: | :---: |
| Pre-public Git history, tag & release secret/license scan | **PASS (Verified)** | N/A |
| Public API update without PAT (discovery + `browser_download_url` + SHA-256 + cert) | **PASS (Live + Mock)** | **Pending Real Device** |
| Configured PAT unused when public API succeeds | **PASS (Mock)** | **Pending Real Device** |
| Rate-limit (`403`/`429`) PAT fallback & no-PAT rate-limit error | **PASS (Mock)** | **Pending Real Device** |
| Transient `5xx` retry without switching to PAT | **PASS (Mock)** | **Pending Real Device** |
| Startup 6h interval / ETag TTL cache & manual force-refresh | **PASS (Mock + Logic)** | **Pending Real Device** |
| Cross-origin redirect `Authorization` header strip | **PASS (Mock)** | N/A |
| Beta.2 → Beta.3 `PackageInstaller` in-place upgrade & DB/Keystore retention | Cert & Room v1 Verified | **Pending Real Device** |
| Douyin & Weibo extraction cores | **Unmodified (Zero Regression)** | **Pending Real Device** |
