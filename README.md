# YuaDL

**YuaDL** 是一款專為 Android 12+ 打造的輕量原生高畫質影片、圖文與實況動態照片下載器（Package ID: `com.hmy0901.yuadl`），以 **Kotlin + Jetpack Compose + Material 3 + OkHttp + Room** 開發，無 WebView 套殼介面、無第三方線上解析伺服器、無 FFmpeg 肥大套件依賴。

現階段專注於 **中國版抖音（Douyin，非 TikTok）** 與 **微博（Weibo）**，**預設免登入**即可直接偵測並下載平台合法提供的最高畫質原始串流、未縮放原圖、實況動態照片（Live / Motion Photo）、動態 GIF 與背景音樂，零轉碼、零假數據。

---

## 核心特色（`v0.1.0-beta.9`）

- **P0-A｜智慧自動畫布（Smart Auto）、自然滿版與靜態／動圖／實況統一渲染管線（`v0.1.0-beta.9` 重點新增）**
  - **智慧主要比例聚類（`SMART_DOMINANT_RATIO`，預設）**：修正 Beta.8 在「自動比例＋保留畫質統一顯示」下採用 `Wmax × Hmax` 最小外接畫布，導致橫豎混排相簿產生非標準畫布（如 `3240×3840`）並使直式圖片與實況相片兩側出現多餘黑邊的問題。新版採「1 格 1 票」比例聚類（容差 3.5%，平手時依張數 → 平均可視面積佔比 → 首次出現順序確定性排序），並以長整數安全公式 $k \ge \max(\lceil W_{\max}/a \rceil, \lceil H_{\max}/b \rceil)$ 對齊硬體編碼器邊界——**絕不靜默縮小、絕不裁切、絕不拉伸變形**。
  - **真實混合相簿對比（`7725308479224946662`，100 張實況＋靜態混排）**：Beta.8 舊版外接畫布為 `3240×3840`（`0/100` 張自然滿版、平均可視佔比 `84.2%`）；Beta.9 智慧自動判定主比例 `3:4` 輸出 `3240×4320`（**`72/100` 張自然滿版**、平均可視佔比 **`93.5%`**、原圖解析度保留 `100.0%`）；同時保留 **舊版最大外接畫布（`LEGACY_MIN_ENCLOSING`）** 作為一鍵備援，嚴格 1:1 模式（`PRESERVE_ORIGINAL_PIXELS`）完全不受影響。
  - **靜態圖／GIF／實況 OES 單一統一渲染幾何與完整預覽**：`SlideshowPlanCalculator.computeUnifiedRenderGeometry` 統一靜態分塊、動態 GIF 與實況 MP4 `SurfaceTexture` External OES（含 `GL_NEAREST` 1:1 與 GPU 16-tap Catmull-Rom 雙立方放大著色器）的 NDC 與 UV 座標；`PhotoDimension.fromVideoTrack` 完整解析影片軌道 `crop-left/top/right/bottom`、SAR/PAR 與 `KEY_ROTATION`；合片預覽即時顯示 Auto 判定比例、素材比例分布、必要黑邊說明、平手一鍵切換候選，並於硬體阻擋時**優先推薦硬體支援且保留 100% 原畫質的比例選項**。

- **P0-B｜熄屏／鎖屏／休眠（Doze）背景下載穩定性與安全續傳恢復（`v0.1.0-beta.9` 重點新增）**
  - **全面符合 Android 12–17（`targetSdk 36`）官方規範**：修正 Beta.8 前景服務啟動時因初始空狀態 `(0,0)` 提前自停與重複 collector 洩漏問題；採用 `dataSync|mediaProcessing` 前景服務類型、嚴格有界 `PARTIAL_WAKE_LOCK`（閒置／暫停／逾時／結束立即釋放，絕不永久持鎖）、API 34+ **使用者啟動資料傳輸作業（`DownloadTransferJobService` / UIDT）**、`DownloadRecoveryWorker` 真實等待任務結算、`ConnectivityManager.NetworkCallback` 網路恢復監聽與 `onTimeout` 無 ANR 交接。
  - **可恢復等待狀態與安全斷點續傳**：新增明確且非錯誤樣式的 **`RECOVERING`（自動恢復中）**、**`WAITING_FOR_NETWORK`（等待網路中）**、**`WAITING_FOR_SYSTEM`（等待系統排程中）** 狀態，與使用者手動 `PAUSED` 及終端 `FAILED` 嚴格分離（絕不覆蓋使用者暫停／取消）；單流與分段下載皆採 `.partmeta.json` / `.segmeta.json` + **`If-Range` / 強 `ETag` 驗證器保護**（資源變更時乾淨重下，絕不拼接損壞位元組），支援 HTTP `403`/`410` 時效連結單次合法重新解析同素材，熄屏硬體編碼受限時安全轉為 `WAITING_FOR_SYSTEM` 並保留暫存原圖待回前景自動接續。
  - **隱私遮蔽背景生命週期診斷與選用系統指引**：`BackgroundHealthDiagnostics` 記錄單調時鐘事件軌跡與系統電源／休眠／網路快照（全數經 `DiagnosticsSanitizer` 遮蔽）；設定頁新增完全選用的「背景與熄屏下載穩定性（選用）」狀態卡片與系統電池／應用程式資訊入口（含 Samsung One UI 提示與耗電誠實揭露，絕不強制要求豁免）。

- **P1｜冷啟動解析延遲最佳化（`7725127792552019593`）**
  - 新增遵循 RFC 8305 Happy Eyeballs 交錯排序之 `InterleavedDualStackDns`（優先保留 IPv6 並交錯 IPv4，搭配 120 秒單 IP 失敗冷卻與 3 分鐘健康 IP 記憶，絕不關閉 IPv6 或寫死不可信 DNS）並修正 `MediaInspector.probeRemoteAudio` 重複佔用旗號與雙重請求。實測 58 圖冷啟動解析中位數由 Beta.8 `82,839 ms` 降至 **`3,359 ms`**（熱解析由 `3,915 ms` 降至 **`2,425 ms`**，仍誠實註記公開 CDN 節點波動）。

- **既有核心與誠實驗證狀態（Beta.1–Beta.9）**
  - 完整保留抖音免登入 4K UHD / 2K60 10-bit HEVC / 1080p60 HEVC 原流、抖音 `slidesinfo?aid=6383` 實況圖 4K 50fps HEVC Master、微博 4K60 / 4K50 / 4K30 / 2K60 / 多圖 `largest` 原圖與動態 GIF、高速 2–4 分段與 `VerifiedAssetCache`（19.1× 冷抓取／467× 熱快取）、完整原始文案、下載／歷史詳情頁、原生個別 App 語言切換（4 語系 **472 鍵 × 4** 100% 齊全，零簡體殘留）、免 PAT 公開 GitHub Releases 自動更新，以及 **Room `v1 → v2 → v3 → v4 → v5 → v6` 非破壞性原地升級**。
  - **誠實狀態說明**：建置主機無連接 ADB 實機且 `/dev/kvm` 權限受限，因此真機硬體 `MediaCodec`（智慧 Auto 實況 OES 渲染、GPU 雙立方統一顯示、超 4K）、Samsung 相簿單檔 Motion Photo 1.0 原生播放，以及熄屏／鎖屏／Doze／Samsung One UI 真機下載穩定性皆誠實標示為 **Pending Real Device（Galaxy S25 Ultra / Tab S9）**，詳細實機驗收清單見 [TEST_REPORT.md](TEST_REPORT.md)。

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
