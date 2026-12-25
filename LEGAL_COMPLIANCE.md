# Legal, Licensing, Privacy & Security Compliance

## 1. Software License & Dependency Compatibility

- **Project License**: GNU Affero General Public License v3.0 (`AGPL-3.0-only`), included verbatim in [LICENSE](LICENSE).
- **Compatibility Verification**: Every runtime library compiled into the YuaDL Android APK (Kotlin Standard Library, Kotlinx Coroutines/Serialization, AndroidX Core/AppCompat/Compose/Material3/Lifecycle/Navigation/Room/WorkManager/DataStore/DocumentFile, OkHttp/Okio, Coil) is licensed under **Apache License 2.0**.
- Per the Free Software Foundation license compatibility matrix, **Apache-2.0 is one-way compatible with GPLv3 and AGPL-3.0**, allowing Apache-2.0 dependencies to be combined into an AGPL-3.0 application while retaining required Apache-2.0 copyright and NOTICE attributions (documented in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)).
- Research/QA tools (`yt-dlp` under Unlicense; `FFmpeg`/`FFprobe` LGPL build) are strictly external to the repository and are **not** linked, bundled, or distributed with the APK.

## 2. Clean-Room & Closed-Source Research Compliance

1. **No Reverse-Engineered Code**: Zero code, resources, layouts, brand assets, keys, endpoints, or algorithms were copied, translated, or ported from HiViTool or any closed-source app.
2. **No APK Tampering or Redistribution**: No third-party APK was modified, re-signed, uploaded, or committed to Git.
3. **No Access Control Bypass**: YuaDL never bypasses DRM, paywalls, certificate pinning, authentication gates, or platform anti-abuse cryptographic challenges. When content requires sign-in, is private/deleted, or is rate-limited, YuaDL reports the restriction transparently to the user.
4. **No Fake Quality Claims**: YuaDL never upscales, interpolates frames, inflates bitrates, silently downgrades, or fabricates metadata. Probed values (`實測`) are strictly distinguished from platform-declared values (`宣告`), and unknown fields are labeled `未知 / Unknown`.

## 3. User Privacy & Credential Protection

- **Local-Only Encryption**: Optional Douyin/Weibo cookies (obtained only when the user explicitly signs in to their own account via `PlatformLoginActivity`) and optional minimal read-only GitHub PATs are encrypted using an **Android Keystore hardware-backed AES-256-GCM master key** (`AndroidKeystoreVault`) with unique random 12-byte IVs.
- **No Secret Leakage**:
  - `android:allowBackup="false"` prevents cloud backup extraction of local preferences/vault.
  - `SecretRedactor` strips `Cookie`, `Set-Cookie`, and `Authorization` headers before any diagnostic formatting.
  - Zero credentials, keystores, passwords, or PATs exist in Git history or app code.
- **User Control**: Users can sign out and wipe both Android Keystore secrets and WebView cookies at any time from Settings.
- **Intended Use**: YuaDL is intended solely for downloading media the user has lawful permission and rights to access and archive. Users are responsible for complying with applicable copyright laws and platform Terms of Service.

## 4. In-App Update & Private Repository Security

- **Private Repository Handling**: Because `hmy0901/YuaDL` is initialized as a **Private** repository, YuaDL **never** embeds a shared GitHub Personal Access Token in the APK. Instead, users may optionally configure their own minimal read-only fine-grained PAT (stored locally in Android Keystore) or install release APKs manually.
- **Mandatory Integrity Checks Before Installation**:
  1. Strict SemVer + monotonic `versionCode` check (blocks downgrades when switching from Beta back to Stable).
  2. Mandatory streaming **SHA-256** verification against the release `.sha256` asset before accepting any downloaded APK.
  3. **Package ID** verification (`com.hmy0901.yuadl`).
  4. **APK Signing Certificate** SHA-256 digest verification against the currently installed YuaDL signature via `PackageManager.GET_SIGNING_CERTIFICATES`.
  5. Installation is performed via Android `PackageInstaller.Session`, invoking Android's standard user confirmation UI (never claiming silent installation).
