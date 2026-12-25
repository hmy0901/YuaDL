# Legal, Licensing, Privacy & Security Compliance

## 1. Software License & Dependency Compatibility

- **Project License**: GNU Affero General Public License v3.0 (`AGPL-3.0-only`), included verbatim in [LICENSE](LICENSE).
- **Runtime Dependency Compatibility**: Every runtime library compiled into the YuaDL Android APK (Kotlin Standard Library, Kotlinx Coroutines/Serialization, AndroidX Core/AppCompat/Compose/Material3/Lifecycle/Navigation/Room/WorkManager/DataStore/DocumentFile, OkHttp/Okio, Coil) is licensed under **Apache License 2.0**.
- Per the Free Software Foundation license compatibility matrix, **Apache-2.0 is one-way compatible with GPLv3 and AGPL-3.0**, allowing Apache-2.0 dependencies to be combined into an AGPL-3.0 application while retaining required Apache-2.0 copyright and NOTICE attributions (documented in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)).
- **Open-Source Protocol Research Audit (`v0.1.0-beta.2`)**: Public GitHub repositories reviewed solely to verify publicly documented Douyin/Weibo API parameters and data fields (`yt-dlp` Unlicense, `30466/weibo-core` AGPL-3.0, `Evil0ctal/Douyin_TikTok_Download_API` Apache-2.0, `JoeanAmier/TikTokDownloader` GPL-3.0, `Johnserf-Seed/f2` Apache-2.0) were audited for license compatibility; YuaDL's Kotlin implementation is independently written from scratch without copying third-party source code.
- External research/QA tools (`yt-dlp` Unlicense; `FFmpeg`/`FFprobe` LGPL static build) live strictly outside the Git repository (`/data/Antigravity/YuaDL-research`) and are **not** linked, bundled, or distributed with the APK.

## 2. Clean-Room & Closed-Source Research Compliance

1. **No Reverse-Engineered Code**: Zero code, resources, layouts, brand assets, keys, private endpoints, or proprietary algorithms were copied, decompiled, translated, or ported from HiViTool or any closed-source app.
2. **No APK Tampering or Redistribution**: No third-party APK was modified, re-signed, uploaded, or committed to Git.
3. **No Access Control Bypass**: YuaDL never bypasses DRM, PRO paywalls, certificate pinning, authentication gates, or platform anti-abuse cryptographic challenges. Anonymous high-quality extraction (`Douyin ratio=default` and `Weibo guest visitor`) uses only publicly accessible HTTP endpoints returned directly by the platforms. When content requires sign-in, is private/deleted, or is rate-limited, YuaDL reports the restriction transparently to the user.
4. **No Fake Quality Claims**: YuaDL never upscales, interpolates frames, inflates bitrates, silently downgrades, or fabricates metadata. Probed (`實測`), Declared (`宣告`), Estimated (`估算`), and Unknown (`未知`) values are strictly separated; creator upload bitrate (`origin_total_bitrate`) is never misrepresented as a downloadable stream; and download-time resolution downgrades trigger an explicit mismatch alert (`DownloadResult.QualityMismatchDetected`).

## 3. User Privacy & Credential Protection

- **Anonymous-First & Local-Only Encryption**: YuaDL works without login by default. Optional Douyin/Weibo cookies (obtained only when the user explicitly signs in via `PlatformLoginActivity`) and optional minimal read-only GitHub PATs are encrypted using an **Android Keystore hardware-backed AES-256-GCM master key** (`AndroidKeystoreVault`) with unique random 12-byte IVs.
- **Direct URL Copy Safety Guard (`SafeDirectUrlPolicy`)**: Before allowing "Copy Direct Link", YuaDL inspects both the URL and its associated request headers. Any stream requiring `Cookie`/`Authorization` headers or containing sensitive query parameters (`sessionid`, `sid_tt`, `sub`, `access_token`, `pat`, `uid`, `sec_uid`, etc.) or `userinfo` is strictly blocked from copy. Allowed public CDN URLs display a clear short-lived expiry warning.
- **No Secret Leakage**:
  - `android:allowBackup="false"` prevents cloud backup extraction of local preferences/vault.
  - `SecretRedactor` strips `Cookie`, `Set-Cookie`, and `Authorization` headers before any diagnostic formatting.
  - Zero credentials, keystores, passwords, or PATs exist in Git history or app code.
- **User Control**: Users can sign out and wipe both Android Keystore secrets and WebView cookies at any time from Settings.
- **Intended Use**: YuaDL is intended solely for downloading media the user has lawful permission and rights to access and archive. Users are responsible for complying with applicable copyright laws and platform Terms of Service.

## 4. In-App Update & Private Repository Security

- **Private Repository Handling**: Because `hmy0901/YuaDL` is a **Private** repository, YuaDL **never** embeds a shared GitHub Personal Access Token in the APK. Users may optionally configure their own minimal read-only fine-grained PAT (encrypted locally in Android Keystore) or install release APKs manually.
- **Cross-Origin Redirect Credential Protection**: When fetching private release assets (`.apk` / `.sha256`) from `api.github.com`, `UpdateManager.executeAssetRequestSafely` executes the authenticated API call with redirects disabled (`noRedirectClient`), then follows the `302` redirect to `release-assets.githubusercontent.com` / `objects.githubusercontent.com` on a fresh request with **no `Authorization` header**, verified by two-server MockWebServer tests.
- **Mandatory Integrity Checks Before Installation**:
  1. Strict SemVer + monotonic `versionCode` check (blocks downgrades when switching Beta → Stable).
  2. Mandatory streaming **SHA-256** verification against the release `.sha256` asset before accepting any downloaded APK.
  3. **Package ID** verification (`com.hmy0901.yuadl`).
  4. **APK Signing Certificate** SHA-256 digest verification against the currently installed YuaDL signature via `PackageManager.GET_SIGNING_CERTIFICATES`.
  5. Installation via Android `PackageInstaller.Session`, invoking Android's standard user confirmation UI.
