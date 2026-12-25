# HiViTool Research & Douyin / Weibo Highest-Quality Extraction Report (`v0.1.0-beta.2`)

> **Compliance Notice**: This document strictly adheres to clean-room research boundaries. It contains **zero** decompiled source code, **zero** proprietary algorithms, **zero** private API endpoints, **zero** keys/tokens/credentials, and **zero** redistribution of closed-source binaries.

---

## 1. Real-Device Feedback Analysis (`v0.1.0-beta.1` → `v0.1.0-beta.2`)

### 1.1 User Real-Device Observation on Douyin
Following `v0.1.0-beta.1` real-device testing, the user shared a gallery metadata screenshot showing an unauthenticated HiViTool download of a Douyin video:
- **Observed filename**: `1_@en王翊恩_新歌vlog来咯～__#en王翊恩_#en版分身情人_#vlog_1_超高清HD.mp4`
- **Observed gallery specs**: **845 MB**, **3840×2160 UHD**, **HEVC**, **AAC**, **30fps**, duration **6:42** (~17.6 Mbps overall), alongside 7+ selectable formats (`540p`, `720p`, `1080p 90.8 MB`, `1280x720 25.8 MB`, `1024x576 13.9 MB`, `2560x1440 57.64 MB`, `3840x2160 99.38 MB`).
- **Observed Beta.1 shortfall**: `v0.1.0-beta.1` only probed `ratio=1080p` and `ratio=720p` on anonymous Douyin links, yielding at most 2 H.264 formats (max `1080p 1.89 Mbps 90.8 MB`) and completely missing Douyin's 2K/4K/HEVC/60fps/high-bitrate streams!

### 1.2 Legal Boundary & Missing User Sample Status
- **No official HiViTool APK was provided**, and neither the exact Douyin share URL of `@en王翊恩`'s vlog nor the 845 MB / 99.38 MB HiViTool output files were provided.
- Public web search confirmed `@en王翊恩` / `#en版分身情人` exists on Douyin, but did not return a direct verified video ID; we strictly **never fabricate** a video URL.
- **Honest Status**: Exact same-video parity comparison on that specific `@en王翊恩` video remains **`Pending User Sample`**. All Beta.2 claims below are strictly backed by live FFprobe-verified public Douyin and Weibo videos independently discovered and tested on 2026-12-25.

---

## 2. Breakthrough Discovery (`v0.1.0-beta.2`): Douyin Anonymous Master Bucket (`/tos-cn-v-`)

### 2.1 Root Cause of Beta.1's 1080p Ceiling
In `v0.1.0-beta.1`, `DouyinExtractor` only resolved `ratio=1080p` and `ratio=720p` on `https://aweme.snssdk.com/aweme/v1/play/?video_id={uri}&ratio=...&line=0`, which serve Douyin's standard transcode bucket (`/tos-cn-ve-15/` or `/tos-cn-ve-0015c800/`).

### 2.2 Live Discovery Across Public Douyin Videos (No Login Required!)
Probing all public `aweme/v1/play/` ratios (`default`, `4k`, `2160p`, `2k`, `1440p`, `1080p`, `720p`, `540p`, `480p`, `360p`) revealed that **`ratio=default`** resolves directly to Douyin's **master source bucket (`/tos-cn-v-0015c800/`, `/tos-cn-v-0015c004/`, `/tos-cn-v-0015c005/`)** completely anonymously (zero login, zero `a_bogus`, zero access-control bypass):

| Public Douyin Video ID | Beta.1 Best (Anon) | **Beta.2 `ratio=default` Master (Anon, Probed & FFprobe Verified)** | Distinct Streams Found |
| :--- | :--- | :--- | :---: |
| `7371419627584326947` | 1080×1920 H.264 0.54 Mbps (0.49 MB) | **2160×3840 (4K UHD) 30fps HEVC Main, 6.59 Mbps, AAC 126k, 5.40 MB** | **5** (`default`, `1080p`, `720p`, `540p`, `4k`→480p) |
| `7717210418007002408` | 1920×1080 H.264 2.56 Mbps (544.8 MB) | **3840×2160 (4K UHD) 29.97fps HEVC Main 10 (`10-bit`), 15.06 Mbps, AAC 320 kbps, 3.20 GB** | **4** (`default`, `1080p`, `720p`, `540p`) |
| `7691883287798762787` | 1080×1920 H.264 1.02 Mbps (5.46 MB) | **1440×2560 (2K QHD) 60fps HEVC Main 10 (`10-bit`), 32.64 Mbps, AAC 166k, 165.49 MB** | **4** (`default`, `1080p`, `720p`, `540p`) |
| `7336481666707229992` | 1080×1920 30fps H.264 1.56 Mbps (44.6 MB) | **1080×1920 60fps HEVC Main, 9.70 Mbps, AAC 124k, 268.13 MB** | **5** (preserves BOTH 1080p60 HEVC & 1080p30 H.264!) |
| `7710595197226241315` | 1920×1080 30fps H.264 5.50 Mbps (208.4 MB) | **1920×1080 60fps H.264 Main, 17.43 Mbps, AAC 197k, 661.51 MB** | **4** |
| `6961737553342991651` | 1080×1920 H.264 2.41 Mbps (5.99 MB) | **1080×1920 30fps HEVC Main, 6.89 Mbps, AAC 127k, 16.52 MB** | **4** |
| `6953975910773099811` | 720×886 H.264 1.14 Mbps (2.62 MB) | **1080×1330 30fps HEVC Main, 5.64 Mbps, AAC 127k, 11.83 MB** | **3** |
| `6963263655114722595` | 720×1280 H.264 1.71 Mbps (3.33 MB) | **1080×1920 30fps H.264 High, 7.34 Mbps, AAC 111k, 13.40 MB** | **3** |

### 2.3 Engineering Findings Required to Support `/tos-cn-v-` Masters Reliably
1. **Tail `moov` Layout on Multi-GB Masters**: Unlike standard faststart transcodes (`moov` at byte 32), **every** `/tos-cn-v-` master places `moov` at the **tail** after `mdat` (e.g. after 3.35 GB `mdat` on `7717210418007002408`). Beta.2's `DefaultMediaInspector` performs a 64 KB initial probe, computes `mdat.offset + mdat.size`, and fetches the tail `moov` via a bounded HTTP `206` Range request (≤ 2 MB) with ETag/size consistency verification.
2. **10-bit HEVC Detection (`hvcC`)**: Many 2K/4K Douyin masters are **HEVC Main 10 (`yuv420p10le`)**. Beta.2 parses ISO/IEC 14496-15 `hvcC` byte 17 (`bitDepthLumaMinus8`) so 10-bit streams are accurately identified and scored.
3. **`iesdouyin.com` Empty-Shell Fallback**: On several newer videos (`7691883287798762787`, `7710595197226241315`), `www.iesdouyin.com/share/video/{id}/` returned HTTP 200 with a 2.4 KB empty shell missing `_ROUTER_DATA`, whereas `m.douyin.com/share/video/{id}/` immediately returned the full ~72 KB `_ROUTER_DATA`. Beta.2 automatically falls back to `m.douyin.com`.
4. **Honest Edge Case (`7544826794714156329`)**: Not every Douyin video exposes a `/tos-cn-v-` master anonymously — on `7544826794714156329`, `ratio=default` fell back to a 720p transcode while `ratio=1080p` delivered 1080p. Probing **all** distinct ratios and ranking strictly by probed metadata guarantees the real highest-quality stream is always chosen.

---

## 3. Empirical Weibo Highest-Quality Exploration (`v0.1.0-beta.2`)

To verify whether Weibo exposes higher-bitrate, HEVC, AV1, HDR, or alternate streams beyond Beta.1's `ajax/statuses/show` `playback_list`, we audited `yt-dlp` (`weibo.py`), `30466/weibo-core` (`AGPL-3.0`), and live-probed **90+ video posts across 5 high-production accounts** (`7610808848`, `2066652961`, `1642909335`, `1750070171`, `6434760509`) across multiple endpoints and User-Agents:

1. **Endpoint Comparison (`ajax/statuses/show` vs `tv/api/component` vs `h5.video.weibo.com/api/component`)**:
   - On modern posts, all three endpoints return the **exact same underlying Weibo CDN MP4 objects**.
   - On legacy posts where `playback_list` is empty, `/tv/api/component` (`Component_Play_Playinfo.urls`) recovers playable streams — integrated as a fallback in Beta.2.
   - Top-level `media_info` extra keys (`mp4_4k_mp4`, `mp4_2160p_mp4`, `hevc_mp4_hd`, `h265_mp4_hd`, `media_info.urls`) are also scanned and merged non-destructively.
2. **User-Agent Comparison (`Desktop Chrome`, `macOS Safari`, `Android Mobile`)**:
   - All three User-Agents returned identical `playback_list` tiers on tested posts; no hidden anonymous HEVC/AV1/HDR tiers were exposed by UA variation on tested posts.
3. **`origin_total_bitrate` Clarification**:
   - Weibo's `media_info.origin_total_bitrate` (e.g., `41.9 Mbps` on `5359738250595157`, `45.4 Mbps` on `5318769381212810`) reflects the creator's original uploaded file before Weibo transcoding — **not** a downloadable anonymous stream. Beta.2 displays it transparently as non-downloadable reference metadata.
4. **Verified Anonymous Weibo Top Quality**:
   - Up to **4K 60fps** (`3840×2160`, 60fps, 10.6 Mbps), **4K 50fps** (`3840×2160`, 50fps, 7.45 Mbps), **4K 30fps** (`3840×2160`, 30fps, 15.1 Mbps), **4K 25fps** (`3840×2160`, 25fps, 12.75 Mbps), and **2K 60fps** (`2560×1440`, 60fps), all watermark-free progressive MP4s with HTTP 206 resume and `/large/` original cover upgrade.

---

## 4. Summary of Verified vs Pending Items

| Category | Status | Details |
| :--- | :--- | :--- |
| Douyin anonymous 4K & 2K 60fps 10-bit HEVC master extraction & full download | **Verified Live** | Confirmed with `DouyinExtractor` + `DownloadEngine` + `FFprobe` / `FFmpeg` (see [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md)). |
| Douyin `iesdouyin.com` empty-shell → `m.douyin.com` fallback & tail-`moov` probing | **Verified Live** | Confirmed on `7691883287798762787` (2K60 10-bit) and `7717210418007002408` (4K 10-bit 3.20 GB). |
| Douyin authenticated `/aweme/v1/web/aweme/detail/` `bit_rate[]` | **Verified via Mock / Unverified Live** | Parsing verified via MockWebServer; live test requires user Douyin account session. |
| Weibo multi-endpoint/multi-UA exploration + 4K60/4K30/2K60/1080p/480p/`mix_media`/`t.cn` | **Verified Live** | Full downloads + FFprobe + legacy `/tv/api/component` fallback verified. |
| HiViTool exact same-video parity on `@en王翊恩` (`845 MB 超高清HD.mp4`) | **Pending User Sample** | Share URL and 845 MB / 99.38 MB HiViTool files were not provided. |
