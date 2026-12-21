# LINE錄音-奇奇828（v1.0.2）

小米 17／Android 17（不需 Root）自動錄 LINE 通話的 App。

## 畫面

| 主畫面 | 錄音清單 | 運作紀錄 |
|:---:|:---:|:---:|
| <img src="screenshots/main.png" width="240"> | <img src="screenshots/list.png" width="240"> | <img src="screenshots/log.png" width="240"> |

> 以上是依照 v1.0.2 程式碼畫的介面示意圖，名字和數字都是示範資料；實際畫面的字型與按鈕樣式會依手機系統略有不同。

## 運作原理

- **無障礙服務**負責錄音。Android 10 以後，只有無障礙服務能在別的 App 通話時同時使用麥克風。
- 判斷通話開始有三種方式，任何一種觸發都會檢查：
  1. 系統音訊模式變成「網路通話」（即時通知）
  2. 正在播放通話用途的聲音
  3. 每 1.5 秒輪詢一次（前兩種都漏掉時的保險）
- 再用 LINE 的畫面或 LINE 的通話通知確認這通是 LINE。
- 掛斷後 2.5 秒還沒恢復通話才停止，網路不穩時斷斷續續也不會被切成好幾段。
- 開頭 5 秒完全錄不到聲音時，會自動換下一個音源重錄。找到能用的音源後會記住，下次直接用。
- 所有事件都寫進「運作紀錄」，沒錄到時可以看是哪一步出問題。

錄音檔存在：**內部儲存空間 / Recordings / LINE錄音**（AAC .m4a 格式）。

## 編譯 APK

### 方法 A：GitHub（不用裝任何東西）
1. 在 GitHub 建一個**私人** repo，把整個資料夾上傳（`.github` 資料夾也要一起傳）。
2. 到 repo 的 **Actions** 分頁，會自動開始編譯，大約 3–5 分鐘。
3. 編譯完成後點進那次執行，在最下方 **Artifacts** 下載 `LINE-Recorder-APK`，解壓縮就是 APK。

### 方法 B：Android Studio
用 Android Studio 打開這個資料夾 → Build → Build APK(s)。

> 簽章金鑰不放在 repo 裡，而是存在 GitHub 的 Secrets：`KS_B64`（金鑰檔的 base64）和 `KS_PASS`（密碼）。
> 每次推到 main 會自動編譯並發布 Release，App 裡的「檢查更新」就是讀這裡的最新版本。
> 自己用 Android Studio 編譯時，沒有金鑰會改用 debug 簽章，那個 APK 不能覆蓋安裝正式版。

## 手機設定（第一次）

1. 安裝 APK，打開 App，允許麥克風、通知權限。
2. 「無障礙服務」按「前往」→ 找「LINE錄音-奇奇828」→ 開啟。
   - 如果是灰色不能開：設定 → 應用程式 → LINE錄音-奇奇828 → 右上角「⋮」→「允許受限設定」，再回去開。
3. 「通知存取」開啟。
4. 電池不最佳化、小米自啟動、省電策略「無限制」都要設定。
5. 如果有 Cube ACR，先把它的無障礙服務關掉，避免兩個 App 互搶麥克風。
6. 打一通 LINE 測試，然後看「錄音清單」和「運作紀錄」。

## 檔案說明

| 檔案 | 功能 |
|---|---|
| `RecorderAccessibilityService.kt` | 錄音核心：偵測通話、錄音、自動換音源、錄音中紅點 |
| `LineNotificationListener.kt` | 監聽 LINE 通話通知、抓對方名稱 |
| `Support.kt` | 設定、運作紀錄、存檔、通知 |
| `MainActivity.kt` | 主畫面：狀態檢查、設定、麥克風測試 |
| `RecordingsActivity.kt` | 錄音清單：播放、分享、刪除 |
| `LogActivity.kt` | 運作紀錄 |
