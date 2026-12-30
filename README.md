# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片與圖文下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器、無 FFmpeg 肥大套件依賴。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流、原圖與背景音樂，零轉碼、零升頻、零假數據。

---

## 核心特色（`v0.1.0-beta.6`）

- **本機合成影片重構、高畫質硬體能力查詢與無 Root 診斷報告（Beta.6 重點更新 — 實機 MediaCodec 驗收待 Galaxy S25 Ultra / Tab S9 驗證）**
  - **EGL14/GLES2 Surface 主管線與硬體能力查詢**：重構 `AndroidSlideshowComposer` 與 `SlideshowPlanCalculator`，動態查詢裝置 `MediaCodecInfo.VideoCapabilities`（自動排除 `.secure`/DRM 編碼器並核對解析度／對齊／FPS／碼率上限），優先走 `COLOR_FormatSurface` + EGL14/GLES2（`EGLExt.eglPresentationTimeANDROID`）單通道視音訊封裝，並保留安全邊界檢查之 `ByteBuffer` 備援。
  - **最高畫質設定與誠實預覽**：支援 **最高可用原圖尺寸（預設，不無意義放大）**、**4K**、**2K**、**1080p**、**720p**、6 種畫布比例（自動／9:16／3:4／16:9／3:2／1:1）、**HEVC (H.265) / H.264 (AVC)**、**24/30/60 FPS（預設 30）**、**自動高品質或手動碼率（5–100 Mbps，依硬體上限調整）**、預估檔案大小與硬體相容調整提醒（絕不靜默降級、絕不偽造 HDR/10-bit）。
  - **驗證暫存素材保留與快取管理**：合成失敗後於內部暫存目錄保留已驗證 SHA-256 的圖片與音訊（`manifest.json`），重試可直接復用免重抓 58 張原圖；設定頁新增「清理暫存素材」入口並附 7 天 TTL／1.5 GB 上限自動維護（絕不動到已匯出相簿或 SAF 檔案）；介面僅於完成並通過輸出驗證後才顯示「本機合成（已編碼）」。
  - **App 內可複製／匯出隱私遮蔽診斷報告**：無需 Root 或 ADB 即可複製或透過 SAF 匯出 `.txt` 診斷報告，以繁體中文標示失敗階段與建議操作、保留原始例外堆疊並自動遮蔽 Cookie／Token／PAT／簽章 URL 參數與私人路徑。
  - **誠實狀態說明**：由於建置主機無 ADB 實機且 `/dev/kvm` 無模擬器存取權限，Android 真實 `MediaCodec` 合成流程標記為 **BLOCKED / Pending Real Device**，待於 Galaxy S25 Ultra / Tab S9 實機以本診斷候選 APK 完成 58 張實測後才宣稱 Bug 正式修復。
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
