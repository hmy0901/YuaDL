# YuaDL Build & Verification Guide

## 1. Prerequisites

- **OS**: Linux (tested on Debian 13 trixie x86_64) / macOS / Windows
- **JDK**: OpenJDK 17 (Temurin 17 recommended)
- **Android SDK**: `compileSdk = 36` (`platforms;android-36`, `build-tools;35.0.0`, `platform-tools`)
- **Gradle**: Included via `./gradlew` (Gradle `8.11.1`, AGP `8.10.1`, Kotlin `2.1.21`)

Ensure `local.properties` (excluded from Git) points to your Android SDK:
```properties
sdk.dir=/path/to/android-sdk
```

## 2. Running Automated Tests

### Offline Unit & MockWebServer Tests (Default / CI)
Runs all pure-JVM + Android unit tests (including 4-locale `strings.xml` key parity, `SafeDirectUrlPolicy`, 10-bit `hvcC` & truncated `moov` parsing, 3 selection strategies, download quality-mismatch guard, and cross-origin PAT stripping):
```bash
./gradlew test
```

### Live Platform Extraction & End-to-End Download Benchmark (Douyin + Weibo)
Runs real anonymous extraction, tail-`moov` Range probing, and full E2E downloads across Douyin (4K, 2K 60fps 10-bit, 1080p60) and Weibo (4K60, 4K30 15 Mbps, 2K60, 1080p, 480p, `mix_media_info`, `t.cn`):
```bash
./gradlew :extractor:douyin:test :extractor:weibo:test :app:testDebugUnitTest -Dyuadl.liveTests=true --rerun-tasks
```

### Android Lint
```bash
./gradlew :app:lintDebug
```

## 3. Building Debug APK (ARM64-v8a)

```bash
./gradlew :app:assembleDebug
```
Output: `app/build/outputs/apk/debug/app-debug.apk`

## 4. Building Signed Release APK (ARM64-v8a)

> **Security & Upgrade Rule**:
> - NEVER commit `.jks` / `.keystore` files, `keystore.properties`, passwords, or GitHub PATs to Git.
> - **Always reuse the EXACT SAME release keystore** across all versions (`v0.1.0-beta.1` → `v0.1.0-beta.2` → `v0.1.0-beta.3` → future releases) so Android allows in-place upgrades and YuaDL's `AndroidApkInstaller` signing certificate check passes!

### 4.1 One-Time Keystore Generation (Only for New Forks, Outside Git)
```bash
keytool -genkeypair -v \
  -keystore "$HOME/.yuadl-signing/yuadl-release.jks" \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -alias yuadl-release
```

### 4.2 Provide Signing Credentials via Environment Variables (or Git-Ignored `keystore.properties`)
```bash
export YUADL_KEYSTORE_FILE="$HOME/.yuadl-signing/yuadl-release.jks"
export YUADL_KEYSTORE_PASSWORD="<your-store-password>"
export YUADL_KEY_ALIAS="yuadl-release"
export YUADL_KEY_PASSWORD="<your-key-password>"

./gradlew :app:assembleRelease
```

### 4.3 Verify APK Signature, Certificate Consistency, Badging, and SHA-256
```bash
APK="app/build/outputs/apk/release/app-release.apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$APK"
"$ANDROID_HOME/build-tools/35.0.0/aapt2" dump badging "$APK" | head -n 20
sha256sum "$APK" > "${APK}.sha256"
```
Confirm that:
- `package: name='com.hmy0901.yuadl' versionCode='10003' versionName='0.1.0-beta.3'`
- `native-code: 'arm64-v8a'`
- `locales:` includes `'en' 'zh-CN' 'zh-TW'`
- Signer #1 certificate SHA-256 matches `v0.1.0-beta.1` & `v0.1.0-beta.2` (`3fa5c7632c75c90181cccb91fdacb6579ea24f3981890667de796cb53d3f4d56`).

## 5. GitHub Actions CI / Release Setup

For automated tagged releases (`.github/workflows/release.yml`), add these repository Secrets under **Settings → Secrets and variables → Actions**:
- `YUADL_KEYSTORE_BASE64`: `base64 -w 0 "$HOME/.yuadl-signing/yuadl-release.jks"`
- `YUADL_KEYSTORE_PASSWORD`
- `YUADL_KEY_ALIAS`
- `YUADL_KEY_PASSWORD`

Push a tag matching `v*` (e.g., `v0.1.0-beta.2` for prerelease or `v0.1.0` for stable) to build, sign, hash, and publish the release automatically.
