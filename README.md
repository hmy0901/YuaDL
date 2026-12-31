# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片、圖文與實況動態照片下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器、無 FFmpeg 肥大套件依賴。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流、未縮放原圖、實況動態照片（Live / Motion Photo）、動態 GIF 與背景音樂，零轉碼、零假數據。

---

## 核心特色（`v0.1.0-beta.8`）

- **P0-A｜抖音實況圖／動態照片完整解析、預覽播放與下載（`v0.1.0-beta.8` 重點新增）**
  - **免登入官方 `slidesinfo?aid=6383` 完整解析**：修正 Beta.7 對 `/share/slides/<id>/` 退回 `/share/note/` 導致全部實況影片遺失的問題。實測 `https://www.iesdouyin.com/share/slides/7725308479224946662/`（`@en王翊恩工作室`）完整辨識 **100 張媒體（66 張實況動態照片 + 34 張靜態原圖）** 與背景音樂，並透過 `/aweme/v1/play/?ratio=default` 解鎖 **4K（`2160×3840`）50fps HEVC 原流 Master 動態 MP4**（相較 720p H.264 預設直連大幅提升畫質）。
  - **真實容器／魔術位元／幀頭辨識與 App 內動態播放**：`ImageHeaderParser` 真實解析 GIF 多幀／延遲、APNG（`acTL`）、WebP（`VP8X`/`ANIM`/`ANMF`）、HEIF（`msf1`/`avis`）與單檔 Motion Photo；全螢幕預覽（`PhotoLightboxDialog`）直接播放實況 MP4（含靜音切換）與動態 GIF，不再僅顯示靜態首幀。
  - **四種明確下載模式與可靠預設輸出**：支援 **完整動態照片（預設）**、**僅原圖靜態檔**、**僅動態影片（MP4）** 與 **原始動圖檔（GIF）**；完整動態照片預設以 **原圖 + 關聯動態 MP4 配對輸出（`pairId` 關聯）** 確保零轉碼最高畫質與跨相簿穩定相容，並於設定頁提供選用 **無損單檔 Android Motion Photo 1.0（實驗性，待 Galaxy S25 Ultra / Tab S9 Samsung 相簿實機驗收）**（完整保留原始 EXIF、SHA-256 驗證內嵌 MP4，不支援時自動回退配對輸出且絕不將靜態圖誤標為動態成功）。

- **P0-B｜本機合成影片「統一照片顯示尺寸（不降畫質）」與動態照片進影片（獨立於實況解析問題）**
  - **四種畫布適配模式（新安裝預設統一顯示，不覆寫既有 Beta.7 設定）**：完整保留 Beta.7 **保留原圖解析度（嚴格 1:1 延伸黑底）**、**適應輸出畫布（留黑邊不裁切）** 與 **填滿畫布（置中裁切）**，並新增第四種模式與新預設 **保留畫質並統一顯示尺寸（`PRESERVE_QUALITY_UNIFIED_DISPLAY`）**。
  - **同比例照片視覺尺寸一致、絕不縮小、絕不裁切**：維持相同最大對齊外接畫布（例如 `9:16` 下 `3240×5760`），大圖嚴格 1:1 不縮小，較小原圖於 GPU 以 **16-tap Catmull-Rom 雙立方著色器**（2px 分塊邊緣延伸 + 像素中心 UV 限制，並附軟體雙立方備援）等比放大至貼齊畫布寬或高，讓所有同比例照片呈現完全一致的視覺尺寸；介面誠實呈現「原始畫質保留 100.0%（不宣稱超過 100%）」與放大張數／倍率區間。
  - **動態照片真實逐幀參與本機合成**：本機合成影片（`AndroidSlideshowComposer`）依原貼文順序真實逐幀解碼實況 MP4（`MediaCodec` → `SurfaceTexture` External OES 著色器）與動態 GIF（純 Kotlin `GifFrameDecoder`），支援循環／裁切對齊每張停留時間與 **動態原音策略（預設靜音動態段保留背景音樂）**；遇尚未支援之動畫容器（WebP／APNG／HEIF）明確回報 `MOTION_CONTAINER_UNSUPPORTED`，絕不靜默退化成靜態首幀。

- **P0-C｜高速下載管線、跨頁驗證快取、階段進度與可觀測遙測**
  - **連線池複用、節點健康排序與並發提升**：全域共用 OkHttp `ConnectionPool(16, 5m)` + `Dispatcher(32/8)` HTTP/2 多工、調校連線／讀取逾時（`10s / 25s`）、`HostHealthTracker` 失敗自動切換健康備援 CDN 鏡像、429/503 `Retry-After` 自適應指數退避，以及圖文／合成前置抓取並發上限可調（預設 **4**，範圍 **1–8**）。
  - **安全有界大檔分段下載（2–4 段）**：僅在伺服器回傳 HTTP 206、`Content-Range` 與強驗證器（`ETag`/`Last-Modified`）並通過 `If-Range` 保護時啟用，支援 `.segmeta.json` 續傳並於任意異常時乾淨回退單流（HTTP 200 伺服器零浪費探測請求）。
  - **共用驗證素材快取（`VerifiedAssetCache`）**：圖文下載、本機合成前置與失敗重試共用 SHA-256 驗證快取（7 天 TTL／1.5 GiB LRU 上限），零重複下載。
  - **實測效能對比（真實網路 3 次中位數）**：
    - 58 張原圖 + BGM（`28.08 MB`，全數 SHA-256 逐位元一致）：冷快取抓取中位數 **`4.52s`（`5.92 MiB/s`）**，較 Beta.7 序列合成抓取（`86.38s`）快 **19.1×**、較 Beta.7 批次（`10.58s`）快 **2.34×**；熱快取重用 **`185 ms`（59/59 命中、0 網路請求，快 467×）**。
    - 16.5 MiB 單檔抖音 1080p HEVC（SHA-256 逐位元一致）：安全 3 分段中位數 **`2.53s`（`6.52 MiB/s`）**，較同時段單流（`4.86s`）快 **1.92×**、較 Beta.7 基準（`4.07s`）快 **1.61×**。
  - **階段化進度與單調時鐘遙測**：下載與詳情頁即時顯示 **解析中／探測中／下載中（速度／ETA）／封裝中／寫入儲存** 與 `TransferTelemetrySummary` 診斷摘要，Room 寫入節流（400ms）避免大批量介面卡頓。

- **P1｜微博動態 GIF 實測保留與 LivePhoto 升級**
  - 升級 `WeiboExtractor`：優先排序 `video_hd` > `video` > `video_src`（含備援 URL 故障轉移），原樣保留未轉碼原始 `.gif`（實測公開貼文 `RyiCHklim` 540×960 `6.37 MB` `.gif`），缺少動態來源時誠實標示 `MOTION_UNAVAILABLE`（真實微博實況樣本待使用者提供公開連結補充實測）。

- **既有核心與誠實驗證狀態（Beta.1–Beta.8）**
  - 完整保留抖音免登入 4K UHD / 2K 60fps 10-bit HEVC / 1080p60 HEVC 原流、微博免登入 4K60 / 4K50 / 4K30 / 2K60 / 多圖 `largest` 原圖、三種挑選策略、完整原始文案、下載／歷史詳情頁、隱私遮蔽診斷匯出、原生個別 App 語言切換（4 語系 **433 鍵 × 4** 100% 齊全）、免 PAT 公開 GitHub Releases 自動更新，以及 **Room `v1 → v2 → v3 → v4 → v5` 非破壞性原地升級**。
  - **誠實狀態說明**：建置主機無連接 ADB 實機且 `/dev/kvm` 權限受限，因此真機硬體 `MediaCodec`（超 4K、GPU 雙立方統一顯示、動態照片 OES 本機合成）與 Samsung 相簿對實驗性單檔 Motion Photo 1.0 之原生實況播放相容性仍誠實標示為 **Pending Real Device（Galaxy S25 Ultra / Tab S9）**，詳細實機驗收步驟見 [TEST_REPORT.md](TEST_REPORT.md)。

---

## 專案文件

- [ARCHITECTURE.md](ARCHITECTURE.md) — 模組化架構、實況／統一合成與高速下載管線設計
- [BUILD_GUIDE.md](BUILD_GUIDE.md) — Debian / Linux 建置、測試與同金鑰簽章指南
- [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md) — FFprobe / FFmpeg 品質基準、實況照片、統一顯示與下載效能對比報告
- [TEST_REPORT.md](TEST_REPORT.md) — 單元測試、Mock、Room 遷移、20/20 真實回歸與實機驗收指南
- [HIVITOOL_RESEARCH.md](HIVITOOL_RESEARCH.md) — HiViTool 合規研究、Douyin 原流突破與 Weibo 深入實測
- [LEGAL_COMPLIANCE.md](LEGAL_COMPLIANCE.md) — 授權相容性、隱私安全與合規聲明
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 第三方相依套件與開源研究授權清單
- [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — 階段實作進度與後續規劃
- [CHANGELOG.md](CHANGELOG.md) — 版本變更紀錄

---

## 授權條款

本專案採用 **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** 授權，詳見 [LICENSE](LICENSE)。請僅下載您具有合法存取與使用權限的媒體內容，並遵守相關著作權法規與平台服務條款。
