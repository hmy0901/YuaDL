# YuaDL Build & Verification Guide

## 1. Prerequisites

- **OS**: Linux (tested on Debian 13 trixie x86_64) / macOS / Windows
- **JDK**: OpenJDK 17 (Temurin 17 recommended)
- **Android SDK**: `compileSdk = 36` (`platforms;android-36`, `build-tools;35.0.0`, `platform-tools`)
- **Gradle**: Included via `./gradlew` (Gradle `8.11.1`)

Ensure `local.properties` (excluded from Git) points to your Android SDK:
```properties
sdk.dir=/path/to/android-sdk
```

## 2. Running Automated Tests

### Offline Unit & MockWebServer Tests (Default / CI)
```bash
./gradlew test
```

### Live Platform Extraction Integration Tests (Douyin + Weibo)
Runs real HTTP extraction + MP4 `moov` header probing against live public Douyin and Weibo videos:
```bash
./gradlew :extractor:douyin:test :extractor:weibo:test -Dyuadl.liveTests=true --rerun-tasks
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

> **Security Rule**: NEVER commit `.jks` / `.keystore` files, `keystore.properties`, passwords, or GitHub PATs to Git.

### 4.1 Generate a Consistent Release Signing Keystore (One-Time, Outside Git)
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

### 4.3 Verify APK Signature, Metadata, and SHA-256
```bash
APK="app/build/outputs/apk/release/app-release.apk"
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose --print-certs "$APK"
"$ANDROID_HOME/build-tools/35.0.0/aapt2" dump badging "$APK" | head -n 15
sha256sum "$APK" > "${APK}.sha256"
```

## 5. GitHub Actions CI / Release Setup

For automated tagged releases (`.github/workflows/release.yml`), add these repository Secrets under **Settings → Secrets and variables → Actions**:
- `YUADL_KEYSTORE_BASE64`: `base64 -w 0 "$HOME/.yuadl-signing/yuadl-release.jks"`
- `YUADL_KEYSTORE_PASSWORD`
- `YUADL_KEY_ALIAS`
- `YUADL_KEY_PASSWORD`

Push a tag matching `v*` (e.g. `v0.1.0-beta.1` for prerelease or `v0.1.0` for stable) to build, sign, hash, and publish the release automatically.
