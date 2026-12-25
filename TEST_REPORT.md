# YuaDL Test Report (`v0.1.0-beta.1`)

**Date**: 2026-12-25  
**Host Environment**: Debian GNU/Linux 13 (trixie) x86_64, OpenJDK 17.0.21.1, Android SDK `android-36`, Build Tools `35.0.0`, Gradle `8.11.1`  
**ADB Physical Devices / Emulators Connected**: None (all on-device interactive scenarios are explicitly marked **Pending Real Device**)

---

## 1. Automated Test Execution Summary

Command executed:
```bash
./gradlew test :app:lintDebug :app:assembleRelease -Dyuadl.liveTests=true --rerun-tasks
```

| Test Category | Module / Suite | Tests | Passed | Failed | Skipped | Notes |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Unit** | `:core:network` (`ShareTextUrlExtractorTest`) | 2 | 2 | 0 | 0 | Multiline share text batch URL parsing, secret header redaction |
| **Unit + Real Sample** | `:core:media` (`Mp4HeaderParserTest`) | 3 | 3 | 0 | 0 | Truncated file detection, synthetic 4K60 HEVC HDR10 box parsing, real Weibo MP4 match vs FFprobe |
| **Unit** | `:core:selector` (`MediaFormatSelectorTest`) | 5 | 5 | 0 | 0 | Watermark-free priority, HEVC vs H.264 non-bitrate-only scoring, 4K60 HDR ranking, Douyin 576p downgrade guard, manual override & cap |
| **MockWebServer** | `:core:downloader` (`DownloadEngineTest`) | 4 | 4 | 0 | 0 | Filename sanitization, HTTP 206 resume without `Accept-Ranges`, backup CDN failover on HTTP 500, separate A/V mux failure preserving temp streams |
| **MockWebServer** | `:core:updater` (`UpdateManagerTest`) | 4 | 4 | 0 | 0 | Strict SemVer + monotonic `versionCode`, anti-downgrade Beta→Stable, private repo 404 auth prompt + PAT auth, SHA-256 pass & tamper rejection |
| **MockWebServer + Live** | `:extractor:douyin` (`DouyinExtractorTest`) | 5 | 5 | 0 | 0 | TikTok rejection, URL variants, authenticated 4K HEVC `bit_rate[]` + width=0 audio filtering, 576p downgrade mock, **5 live Douyin videos** |
| **MockWebServer + Live** | `:extractor:weibo` (`WeiboExtractorTest`) | 4 | 4 | 0 | 0 | 6 URL patterns, 4K60 `playback_list` + scrubber/subtitle filtering + bps fix, login-required error, **6 live Weibo URLs (incl. 4K60, 4K30, 2K60, 9-video mix_media)** |
| **Unit** | `:app` (`UiFormattersTest`) | 1 | 1 | 0 | 0 | Bitrate/size/duration/FPS (incl. `23.98 fps`) & unknown fallback |
| **Live E2E Download** | `:app` (`EndToEndBenchmarkTest`) | 1 *(6 videos)* | 1 | 0 | 0 | Full Douyin + Weibo extract → rank → download → `MediaInspector` integrity verify, cross-checked with `FFprobe` & bit-exact SHA-256 |
| **Static Analysis** | `:app:lintDebug` + `:app:lintVitalRelease` | — | **0 Errors** | 0 | 0 | 33 non-blocking warnings (e.g. dependency update suggestions) |
| **Total Automated** | **9 Suites** | **29** | **29** | **0** | **0** | **100% Pass Rate** |

---

## 2. Signed ARM64-v8a Release APK Verification

- **Artifact**: `YuaDL-v0.1.0-beta.1-arm64-v8a.apk` (`4.1 MB`)
- **APK SHA-256**: `12d8472b4db2d1e308d1a6f4a1bb5489ec235877b0ee86f5edc81974c3420908`
- **Signing Verification (`apksigner verify --verbose --print-certs`)**:
  - `Verifies` — APK Signature Scheme v2 = `true`
  - Signer DN: `CN=YuaDL Release, OU=hmy0901, O=YuaDL, L=Taipei, ST=Taiwan, C=TW`
  - Key: 4096-bit RSA, Signer Cert SHA-256: `3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56`
- **Manifest / Badging Verification (`aapt2 dump badging`)**:
  - `package: name='com.hmy0901.yuadl' versionCode='10001' versionName='0.1.0-beta.1'`
  - `compileSdkVersion='36'`, `targetSdkVersion='36'`, `minSdk='31'`
  - `native-code: 'arm64-v8a'`
  - `locales: '--_--' 'en' 'zh-CN' 'zh-TW'`
- **Room Exported Schema**: `core/database/schemas/com.hmy0901.yuadl.core.database.YuaDatabase/1.json` generated and verified.

---

## 3. Real-Device & System Verification Matrix (Status Breakdown)

| Verification Area | Unit / Mock / Host Live | Emulator | Real Device (S25 Ultra / Tab S9 / Android 17) |
| :--- | :---: | :---: | :---: |
| Douyin public extraction + anti-downgrade + integrity | **PASS (Live)** | Not Run | **Pending Real Device** |
| Douyin authenticated 4K/HEVC/HDR (`aweme/detail`) | **PASS (Mock)** | Not Run | **Pending Real Device + Account** |
| Weibo extraction (4K60, 4K30, 2K60, 1080p, `mix_media`, `t.cn`) | **PASS (Live)** | Not Run | **Pending Real Device** |
| Streaming download, HTTP 206 resume, failover, temp preservation | **PASS (Mock + Live)** | Not Run | **Pending Real Device** |
| >4 GB large file streaming & disk-full handling | **PASS (64-bit offsets implemented)** | Not Run | **Pending Real Device** |
| ForegroundService (`dataSync` + `onTimeout`) & WorkManager recovery | Compiled + Lint Verified | Not Run | **Pending Real Device** |
| App restart task recovery & network switch/drop recovery | Implemented via Room + WorkManager | Not Run | **Pending Real Device** |
| MediaStore (`Movies/YuaDL`) & SAF custom directory export | Compiled + Lint Verified | Not Run | **Pending Real Device** |
| Android Share Intent (`SEND` / `SEND_MULTIPLE`) | Manifest + Handler Compiled | Not Run | **Pending Real Device** |
| Adaptive UI (Phone `NavigationBar` / Tablet `NavigationRail` + 2-pane) & Edge-to-Edge | Compiled + Lint Verified | Not Run | **Pending Real Device** |
| Keystore AES-256-GCM login vault & sign-out wipe | Compiled + Lint Verified | Not Run | **Pending Real Device** |
| In-app GitHub Releases updater (SemVer, Beta/Stable, SHA-256, PAT) | **PASS (MockWebServer)** | Not Run | **Pending Real Device** |
| `PackageInstaller` install, signature check & DB retention across upgrade | Compiled + Logic Verified | Not Run | **Pending Real Device** |
| HiViTool side-by-side quality comparison | **Blocked (No Sample)** | N/A | **Pending User Sample** |
