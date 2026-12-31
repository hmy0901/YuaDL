# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片與圖文下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器、無 FFmpeg 肥大套件依賴。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流、原圖與背景音樂，零轉碼、零升頻、零假數據。

---

## 核心特色（`v0.1.0-beta.7`）

- **原圖 1:1 像素保留、畫布延伸、硬體實測預檢與時長／檔名一致性修正（Beta.7 重點更新 — 實機超 4K MediaCodec 輸出待 Galaxy S25 Ultra / Tab S9 驗證）**
  - **三種明確畫布適配模式與互斥規則**：新增 **保留原圖解析度（1:1 延伸黑底，最高可用原圖尺寸時預設）**、**適應輸出畫布（留黑邊不裁切）**、**填滿畫布（明確置中裁切）**。固定解析度（720p／1080p／2K／4K）與原圖 1:1 模式明確區隔，絕不同時承諾互斥的固定尺寸與原圖 1:1。
  - **Long 防溢位精確比例畫布延伸**：讀取所有選定圖片套用 EXIF 後的真實解碼尺寸取得 `Wmax`、`Hmax`。指定約分比例 `a:b` 時以 `Long` 計算最小滿足 `k >= max(ceil(Wmax/a), ceil(Hmax/b))` 並向上對齊編碼器寬高對齊，輸出 `a*k × b*k`（例如 `3240×2160` 在 `9:16` 下為 **`3240×5760`**、`1920×1080` 在 `9:16` 下為 **`1926×3424`**，不再將長邊鎖定於 `3240` 或硬編碼 4K 上限）；自動比例採用最小對齊外接畫布（`ceil_align(Wmax) × ceil_align(Hmax)`），保留每張原圖（含小圖與奇數尺寸）精確 1:1 像素。
  - **直接分塊 EGL/GLES2 1:1 渲染**：升級 `EglSurfaceRenderer` 與 `AndroidSlideshowComposer` 直接上傳原圖紋理（超過 `GL_MAX_TEXTURE_SIZE` 時自動分塊渲染，免除巨型全畫布軟體 Bitmap 記憶體佔用），採用 `highp` UV、像素對齊 NDC、`GL_NEAREST`（1:1 模式）與 `inSampleSize = 1`／`inScaled = false`／EXIF 無濾波精確像素旋轉；同時明確誠實揭露：原圖／原流直接下載維持零轉碼，本機合成影片仍屬有損視訊編碼。
  - **動態 MediaCodec／EGL 能力查詢、`configure/start` 實測預檢與零靜默降級阻擋**：動態查詢 `VideoCapabilities`（寬高範圍、對齊、`isSizeSupported`、`areSizeAndRateSupported`、碼率範圍）及 `GL_MAX_TEXTURE_SIZE`／`GL_MAX_VIEWPORT_DIMS`，並以真實 `MediaCodec.configure` + `createInputSurface` + `start` 驗證。若裝置無法編碼要求的 1:1 畫布，絕不靜默降級或自動切換高耗能軟體編碼／FFmpeg，而是顯示不支援原因、要求尺寸、維持 1:1 的替代選項（自動比例／調整 FPS／切換編碼器）及經能力查詢的候選縮小尺寸（含最大圖縮放比例與像素保留率），須由使用者明確同意縮小。
  - **幀級精準時長排程與封裝後實測檔名**：根除 Beta.6 `58 × 3.0s = 174s` 過時檔名與 `57000/58 = 982ms → 29 frames → 56.07s` 掉秒問題。改採累積整數幀分配（確保 58 張皆完整出現且順序正確、總幀數精準對應計畫／音樂時長）與有理數 PTS `(frameIndex * 1_000_000L) / fps`；封裝完成後以 `MediaExtractor` + `MediaMetadataRetriever` 實測時長並套用統一四捨五入規則（`DurationRounding.msToDisplaySeconds`）產生最終檔名（含防覆蓋與 MediaStore 實際檔名回讀）、歷史紀錄與詳情。
  - **誠實狀態說明**：建置主機無連接 ADB 實機且 `/dev/kvm` 權限受限無法啟動模擬器，故真實 Android 硬體超 4K `MediaCodec` 輸出仍標示為 **Pending Real Device**，本版以正式簽章診斷候選版發布，待 Galaxy S25 Ultra / Tab S9 實機依 `TEST_REPORT.md` 步驟驗收。
- **既有功能完整保留（Beta.1–Beta.6）**
  - 保留驗證暫存素材快取與設定頁清理（7 天 TTL／1.5 GB 上限）、強化隱私遮蔽診斷報告（新增原圖尺寸／EXIF、要求與實際畫布、逐圖縮放／保留率、編碼器／GL 限制、`configure/start` 結果、實測時長與檔名）、Room 非破壞性遷移（`v1 → v2 → v3 → v4`）。
- **下載與歷史詳情頁、完整原始文案與安全批次刪除（Beta.6 新增）**
  - **完整原始文案**：首頁解析卡片、下載詳情頁與歷史詳情頁皆支援展開／收合完整文案（含微博長文 `longText`）、原生 `SelectionContainer` 部分選取複製與一鍵「複製全文」，保留原始換行、Emoji、Hashtag、標點與原文語言。
  - **下載與歷史詳情頁**：點按任意卡片可檢視完整文案、作者、作品 ID、原作品連結、媒體類型、狀態、實測解析度／編碼／FPS／碼率／大小／時間／檔案位置與錯誤診斷（嚴格區分「不適用」與「未知」），支援開啟／分享現存媒體、開啟原作品、重新解析並下載（解決過期連結並自動補齊舊版紀錄缺失文案）、圖文批次明細與單張重試。
  - **安全移除與長按多選**：歷史刪除預設僅刪紀錄保留實體檔，勾選實體檔刪除時尊重 MediaStore／SAF 權限並自動保護共用檔案；下載頁支援長按多選、批次移除與「清除失敗紀錄」，移除進行中任務前須確認取消並同步清理暫存檔；重試舊版誤判的抖音圖文影片紀錄會自動攔截並導向重新解析。
  - **Room 非破壞性遷移（`v1 → v2 → v3`）**：原地升級完整保留 Beta.1–Beta.5 歷史紀錄、下載佇列、設定與登入資訊。
- **抖音圖文作品與微博多圖／混合貼文完整支援**
  - 精準區分影片、圖文、混合貼文與背景音樂，支援抖音 `img_bitrate` `~q80` 未縮放原圖（實測 `3238×2160` / `3240×2160`）、微博 `largest`（`/large/`）未縮放原圖（實測 `4805×6407` / `6989×5242` / `1909×16378`）與動態 GIF，提供全螢幕滑動預覽、單張／多選／全選批次下載與背景音樂獨立下載。
- **高畫質免登入影片解析引擎（真實平台 FFprobe 驗證）**
  - **抖音（Douyin）**：免登入透過 `ratio=default` 原流來源（`/tos-cn-v-` Master）解鎖 **4K UHD / 2K 60fps 10-bit HEVC / 1080p60 HEVC**，支援多行批次與可選本地 Keystore 加密登入。
  - **微博（Weibo）**：免登入支援最高 **4K 60fps / 4K 50fps / 4K 30fps（15.1 Mbps）/ 2K 60fps** 無浮水印原始 MP4、多影片混排與 `t.cn` 短網址。
  - **三種挑選策略、原生個別 App 語言切換與免 PAT 公開自動更新**：保留綜合最高品質／最高視訊碼率／最高相容性策略、Per-app Language（跟隨系統／繁體中文／简体中文／English）與 GitHub Public Releases 免 PAT 自動更新（選填唯讀 PAT 備援、SHA-256 與同金鑰簽章驗證）。

---

## 專案文件

- [ARCHITECTURE.md](ARCHITECTURE.md) — 模組化架構與資料流設計
- [BUILD_GUIDE.md](BUILD_GUIDE.md) — Debian / Linux 建置、測試與同金鑰簽章指南
- [QUALITY_BENCHMARK.md](QUALITY_BENCHMARK.md) — FFprobe / FFmpeg 實測品質基準與圖文／原圖驗證結果
- [TEST_REPORT.md](TEST_REPORT.md) — 單元測試、Mock、Room 遷移、真實 E2E 與待實機項目報告
- [HIVITOOL_RESEARCH.md](HIVITOOL_RESEARCH.md) — HiViTool 合規研究、Douyin 原流突破與 Weibo 深入實測
- [LEGAL_COMPLIANCE.md](LEGAL_COMPLIANCE.md) — 授權相容性、隱私安全與合規聲明
- [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) — 第三方相依套件與開源研究授權清單
- [IMPLEMENTATION_PLAN.md](IMPLEMENTATION_PLAN.md) — 階段實作進度與後續規劃
- [CHANGELOG.md](CHANGELOG.md) — 版本變更紀錄

---

## 授權條款

本專案採用 **GNU Affero General Public License v3.0 (`AGPL-3.0-only`)** 授權，詳見 [LICENSE](LICENSE)。請僅下載您具有合法存取與使用權限的媒體內容，並遵守相關著作權法規與平台服務條款。
