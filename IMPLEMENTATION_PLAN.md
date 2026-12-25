# YuaDL Implementation Plan & Roadmap

## Phase 1: `v0.1.0-beta.1` (Completed)

- Built 11-module Kotlin + Compose Material 3 + OkHttp + Room architecture (`com.hmy0901.yuadl`, AGPL-3.0-only, ARM64-v8a, Android 12–17 compliant).
- Delivered initial Douyin (`iesdouyin` + authenticated `aweme/detail` + 576p anti-downgrade) and Weibo (4K60/4K30/2K60/`mix_media_info`/`t.cn`) extractors, `DownloadEngine`, `AndroidKeystoreVault`, `UpdateManager`, and GitHub Actions CI/Release workflows.

## Phase 2: `v0.1.0-beta.2` — Douyin Anonymous 2K/4K/HEVC Breakthrough, Weibo Hardening & Full zh-TW UX (Implemented & Delivered)

| Workstream | Status | Key Deliverables |
| :--- | :--- | :--- |
| 1. P0 Douyin Anonymous High-Quality Discovery | Completed & Live Verified | Unlocked `ratio=default` master bucket (`/tos-cn-v-`) + multi-ratio discovery (`default`, `1080p`, `720p`, `540p`, `4k`) + `iesdouyin.com` → `m.douyin.com` fallback + tail-`moov` bounded Range probing + 10-bit `hvcC` depth detection. Verified live anonymous 4K HEVC, 2K 60fps 10-bit HEVC, 4K 10-bit HEVC (3.20 GB tail `moov`), and 1080p60 HEVC! |
| 2. P0 Weibo Highest-Quality Exploration & Regression | Completed & Live Verified | Audited `ajax/statuses/show`, `tv/api/component`, `h5.video.weibo.com/api/component`, 3 UAs, and 90+ posts; integrated legacy `/tv/api/component` fallback, `media_info` extra key scanning, non-destructive same-resolution dedup, `/large/` cover upgrade, `origin_total_bitrate` honest reporting, and full 4K60/4K30/2K60/1080p/480p/`mix_media`/`t.cn` regression. |
| 3. P0 Selection Strategies & Metadata Honesty | Completed & Tested | Added `HIGHEST_OVERALL`, `HIGHEST_VIDEO_BITRATE`, `HIGHEST_COMPATIBILITY` on both platforms; strict separation of `PROBED` / `DECLARED` / `ESTIMATED` / `UNKNOWN`, video vs total bitrate, and `DownloadResult.QualityMismatchDetected` downgrade protection. |
| 4. P1 Full Traditional Chinese, Cover Save & Safe URL Copy | Completed & Tested | Added explicit `values-zh-rTW/strings.xml`, eliminated hardcoded English strings across UI/errors/notices/notifications/updater, verified 100% key parity across 4 locales, added original cover export (`Pictures/YuaDL` / SAF) and `SafeDirectUrlPolicy`-guarded direct link copy. |
| 5. P1 Private Release Updater & Beta.1 → Beta.2 Upgrade | Completed & Verified | Hardened `UpdateManager` with explicit `noRedirectClient` cross-origin `Authorization` stripping; signed `v0.1.0-beta.2` (`versionCode = 10002`) with the exact same keystore as `v0.1.0-beta.1` (Room schema v1 unchanged); verified Beta.1 → Beta.2 discovery & SHA-256 against the Private GitHub Release. |

## Phase 3: Real-Device Acceptance & Future Enhancements (Next)

1. **Physical Device Acceptance (Galaxy S25 Ultra / Galaxy Tab S9 / Android 17)**:
   - Verify Beta.1 → Beta.2 in-place upgrade via in-app updater (retaining Room DB, settings, and Keystore credentials), full Traditional Chinese visual audit, Share Intent, MediaStore `Movies/YuaDL` & `Pictures/YuaDL` indexing, SAF export, background downloads, and tablet two-pane resizing.
2. **HiViTool Same-Video Parity Check (`@en王翊恩` 845 MB `超高清HD.mp4`)**:
   - Once the user supplies the share URL (and optionally the HiViTool output file), run exact same-video FFprobe & stream-hash comparison against YuaDL Beta.2's anonymous `ratio=default` master output.
3. **Authenticated Account Live Verification**:
   - Verify Douyin and Weibo signed-in sessions on real user accounts for account-gated / creator-exclusive streams.
4. **Future Protocol Support**:
   - Evaluate HLS (`.m3u8`) lossless segment remuxing and Room v1 → v2 automated `MigrationTestHelper` tests when schema changes are introduced.
