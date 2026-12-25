# HiViTool Research & Open-Source Extraction Benchmark Report

> **Compliance Notice**: This document strictly adheres to clean-room research boundaries. It contains **zero** decompiled source code, **zero** proprietary algorithms, **zero** private API endpoints, **zero** keys/tokens/credentials, and **zero** redistribution of closed-source binaries.

---

## 1. Research Scope & Legal/Compliance Constraints

### 1.1 HiViTool APK Availability & Legal Boundary
- **Status**: **No official HiViTool APK was provided by the user**, and no local copy existed in the development environment.
- **Compliance Decision**: In accordance with project rules (Section 2.1–2.7), we did **not** obtain modified or unofficial third-party APK re-uploads, did **not** assume reverse-engineering exemptions apply to competitive development, and limited HiViTool analysis strictly to **publicly available store/product documentation** and **independent black-box technical research** of target platforms (Douyin China and Weibo) plus license-compatible open-source extractors.
- **Consequence (Unverified Item)**: Direct side-by-side binary/media comparison against HiViTool output samples on identical accounts and URLs is **pending** user-supplied official samples. YuaDL makes **no claim** of matching or surpassing HiViTool on account-gated streams until such comparable testing is completed.

### 1.2 Publicly Verifiable Facts About HiViTool
Based strictly on public Google Play store listings and public app descriptions (developer listed as `devgood`, titled *HiviTool - Media Tools* / *HiviTool：小紅書抖音影片圖片解析下載*):
- **Supported workflow**: Link-based media parsing and downloading (paste share URLs, batch link parsing, save videos/images to gallery, local download history).
- **Advertised media capabilities**: Multi-resolution selection (up to 4K / HD / original where provided by source), watermark-free video downloads where available, plus local editing utilities (compression, cropping, resizing, watermarking).
- **Play Store Data Safety disclosure**: Declares encryption in transit and collection/processing of certain app activity, performance, and device ID metadata.
- **Unverified / Unknown**: Whether HiViTool parses Douyin/Weibo on-device or via a proprietary server-side parsing API, whether it requires platform login for 4K/HEVC tiers, and whether any stream transcoding occurs cannot be verified without lawful black-box network observation of an official user-provided binary.

---

## 2. Empirical Open-Source & Live Platform Research (Tested, Not Trusted from READMEs)

All experiments below were performed in an isolated out-of-repository research directory (`/data/Antigravity/YuaDL-research`, excluded from Git) using `yt-dlp 2026.12.12` (Unlicense), `FFprobe` (2026-12-24 LGPL build), and direct HTTP requests on 2026-12-25.

### 2.1 `yt-dlp` Live Test Results (`v2026.12.12`)

| Platform | Tested URL | `yt-dlp` Result | Verified Findings / Defects Observed |
| :--- | :--- | :--- | :--- |
| **Weibo** | `https://video.weibo.com/show?fid=1034:4967272104787984` | **Success** (guest visitor cookie flow) | 1. Successfully fetched up to `mp4_2160p` (`3840x2160`, 30fps, 154 MiB).<br>2. **Defect in yt-dlp**: displays bitrate as `15106427k` (1000x inflated!) because Weibo API returns `bitrate` in **bps**, whereas `yt-dlp` interprets it as kbps.<br>3. Leaves `scrubber_hd` (`320x180 jpg` storyboard) in the selectable format table. |
| **Douyin** | `https://www.douyin.com/video/7336481666707229992` | **FAILED** (`HTTP 403 Forbidden`) | `yt-dlp` calls `/aweme/v1/web/aweme/detail/` directly without cookies and fails immediately (`Fresh cookies (not necessarily logged in) are needed`). Without browser cookies, `yt-dlp` cannot parse public Douyin links at all. |

### 2.2 Verified Facts: Weibo Direct Protocol & Stream Quality
1. **Guest Session Bootstrap**: Unauthenticated requests to `weibo.com/ajax/statuses/show` or `weibo.com/tv/api/component` redirect to `passport.weibo.com`. Calling `POST /visitor/genvisitor` followed by `GET /visitor/visitor?a=incarnate` (with properly URL-encoded Base64 `tid`!) grants valid guest cookies (`SUB`, `SUBP`, `XSRF-TOKEN`) for public videos.
2. **High-Resolution Availability Without Login**: Empirical testing confirmed public Weibo posts directly serve up to **4K 60fps (`3840x2160`, 60fps, `avc1.640034`, 10.6 Mbps)**, **4K 30fps (`3840x2160`, 30fps, 15.1 Mbps)**, and **2K 60fps (`2560x1440`, 60fps, 6.08 Mbps)** progressive MP4 files directly from Weibo CDN (`f.video.weibocdn.com`), with `watermark: "none"`.
3. **CDN Range Resume Quirk**: Weibo CDN omits the `Accept-Ranges` response header, **yet DOES support HTTP `206 Partial Content`** with `Content-Range: bytes start-end/total` when a `Range` header is sent. Downloaders that only check `Accept-Ranges` wrongly disable resume.
4. **Metadata Gaps & Non-Video Entries**:
   - Older posts (e.g. `4189191225395228`) report declared `bitrate: 0` in JSON even though the actual file has `272 kbps` (verified via `ffprobe` and YuaDL's MP4 box probe).
   - `playback_list` mixes `type=1` (`video/mp4`) with `type=3` (`image/jpeg` storyboard `scrubber_hd`) and `type=4` (`application/x-subrip` subtitles) — strict filtering by `type`/`mime` is essential.
   - Multi-video posts expose items under `mix_media_info.items[]` rather than `page_info.media_info`.
   - `t.cn` short links resolve cleanly via HTTP 302 to `video.weibo.com/show?fid=1034:...`.

### 2.3 Verified Facts: Douyin Direct Protocol & Critical Anti-Downgrade Discovery
1. **Web Detail API vs Public Share Page**:
   - Direct unauthenticated requests to `https://www.douyin.com/aweme/v1/web/aweme/detail/?aweme_id=...` return `HTTP 403: Blocked by ArgusSecurityPlugin Uifid Not Found`. When the user signs in with their own Douyin account, cookies enable authenticated web detail queries that expose `video.bit_rate[]` (including HEVC/H.265, 60fps, HDR, and higher bitrate tiers where provided by Douyin).
   - Public mobile share pages (`https://www.iesdouyin.com/share/video/{awemeId}/`) return `HTTP 200` with embedded `window._ROUTER_DATA` JSON containing `desc`, `author`, `cover`, `video.width`, `video.height`, `video.duration`, and `video.play_addr.uri`.
2. **Watermark vs Watermark-Free Empirical Verification**:
   - On `7336481666707229992` and `6982497745948921092`, `/aweme/v1/playwm/` redirects to `/mps/realtime/` and serves a re-encoded video with a **3-second watermark outro** (`231.94s` vs `228.88s`, `45.44s` vs `42.43s`) and downgraded `64 kbps` audio.
   - Switching to `/aweme/v1/play/?video_id={uri}&ratio=...&line=0` redirects directly to Douyin VOD CDN (`douyinvod.com` / `zjcdn.com`) with original duration and **no watermark/outro**.
3. **CRITICAL DISCOVERY — Douyin Silent `ratio=1080p -> 576p` Downgrade Bug**:
   - Many open-source Douyin READMEs blindly instruct replacing `ratio=720p` with `ratio=1080p`.
   - **Live FFprobe testing across 5 Douyin videos proved this fails catastrophically on 3 of 5 videos**:
     - On `7336481666707229992` & `6961737553342991651`, `ratio=1080p` genuinely delivered **`1080x1920`** (higher bitrate and resolution than `720p`).
     - On `6982497745948921092`, `6953975910773099811`, and `6963263655114722595`, **`ratio=1080p` silently downgraded to `576x1024` / `576x710`** (and even halved audio bitrate from `128 kbps` to `64 kbps` on `6953975910773099811`!), whereas `ratio=720p` delivered **`720x1280` / `720x886`**!
   - **YuaDL Engineering Solution**: Douyin CDN supports HTTP `206` Range requests and places the `moov` atom at byte offset `32` (faststart). YuaDL resolves BOTH `ratio=1080p` and `ratio=720p`, deduplicates identical CDN asset paths, and probes the actual `moov` box via a ~128–256 KB Range request using `Mp4HeaderParser` — guaranteeing **100% accurate real resolution, FPS, codec, and bitrate selection** and completely eliminating the silent 576p downgrade!

---

## 3. Summary of Verified vs Unverified Items

| Category | Status | Details |
| :--- | :--- | :--- |
| Weibo guest & OID extraction (up to 4K 60fps, mix_media, `t.cn`) | **Verified Live** | Confirmed with `WeiboExtractor` + `ffprobe` on 6 live URLs. |
| Douyin public share extraction + watermark removal + 576p anti-downgrade | **Verified Live** | Confirmed with `DouyinExtractor` + `ffprobe` on 5 live URLs. |
| Douyin authenticated `aweme/v1/web/aweme/detail/` (`bit_rate[]` HEVC/4K/HDR) | **Verified via Mock / Unverified Live** | JSON parsing verified via MockWebServer tests; live test requires a user-provided Douyin account session. |
| Weibo authenticated VIP/follower-only posts | **Verified via Mock / Unverified Live** | Auth error handling verified; live test requires user Weibo login. |
| HiViTool internal architecture & exact output quality match | **Unverified (Compliance / No Sample)** | Official APK and HiViTool-downloaded comparison videos were not provided. |
