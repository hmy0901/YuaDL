# Third-Party Licenses & Notices

YuaDL is licensed under **AGPL-3.0-only**. All runtime dependencies included in the distributed APK are licensed under **Apache-2.0**, which is compatible with AGPL-3.0.

## Runtime Dependencies (Bundled in APK)

| Dependency | Version | License (SPDX) | AGPL-3.0 Compatible | Source / Maintainer |
| :--- | :--- | :--- | :--- | :--- |
| Kotlin Standard Library | 2.1.21 | Apache-2.0 | Yes | JetBrains |
| Kotlinx Coroutines (Core & Android) | 1.9.0 | Apache-2.0 | Yes | JetBrains |
| Kotlinx Serialization JSON | 1.8.1 | Apache-2.0 | Yes | JetBrains |
| OkHttp & Okio | 4.12.0 | Apache-2.0 | Yes | Square, Inc. |
| AndroidX Core KTX | 1.16.0 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX AppCompat | 1.7.0 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX Activity Compose | 1.10.1 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX Lifecycle (Runtime / Compose / ViewModel) | 2.9.0 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX Navigation Compose | 2.9.0 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX Jetpack Compose BOM (UI, Material3, WindowSizeClass, Icons) | 2025.05.00 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX Room (Runtime / KTX) | 2.8.5 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX WorkManager | 2.10.2 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX DataStore Preferences | 1.1.7 | Apache-2.0 | Yes | Google / AOSP |
| AndroidX DocumentFile | 1.1.0 | Apache-2.0 | Yes | Google / AOSP |
| Coil Compose | 2.7.0 | Apache-2.0 | Yes | Coil Contributors |

## Build & Test-Only Dependencies (Not Distributed in APK)

| Dependency | Version | License (SPDX) | Purpose |
| :--- | :--- | :--- | :--- |
| Android Gradle Plugin | 8.10.1 | Apache-2.0 | Build system |
| KSP (Kotlin Symbol Processing) | 2.1.21-2.0.1 | Apache-2.0 | Room annotation processing |
| JUnit 4 | 4.13.2 | EPL-1.0 | Unit testing |
| OkHttp MockWebServer | 4.12.0 | Apache-2.0 | HTTP protocol & extractor testing |
| Kotlinx Coroutines Test | 1.9.0 | Apache-2.0 | Coroutine unit testing |
| AndroidX Room Testing | 2.8.5 | Apache-2.0 | Database migration testing |

## Out-of-Repo QA / Benchmark Tools (Not Linked or Distributed)

| Tool | Version | License | Usage |
| :--- | :--- | :--- | :--- |
| `yt-dlp` | 2026.12.12 | Unlicense | Isolated research comparison only |
| `FFmpeg` / `FFprobe` (BtbN static build) | 2026-12-24 (LGPL) | LGPL-2.1+ / LGPL-3.0 | Offline media stream & quality verification |
