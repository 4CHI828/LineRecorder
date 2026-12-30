# 通話錄音-奇奇828（v1.3.25）

> 舊名稱「LINE錄音-奇奇828」，v1.3.2 起改名。

自動錄 LINE 通話的 Android App，**不需要 Root**，在小米 17（Android 17）上使用。也能錄其他通話軟體和普通電話；搭配 Shizuku，用藍芽耳機也錄得到對方的聲音。

**下載：** 到[最新版](https://github.com/4CHI828/LineRecorder/releases/latest)選一個

| | 完整版 | 精簡版 |
|---|---|---|
| 檔名 | `CallRecorder-chi828-v…apk` | `CallRecorder-lite-chi828-v…apk` |
| 大小 | 約 14 MB | 約 2.6 MB |
| 轉文字 | 離線模型（另外下載，三種可選）或手機內建 | 只有手機內建 |
| 錄音、Shizuku 等其他功能 | 相同 | 相同 |

兩版是同一個 App，可以直接互相覆蓋安裝，錄音和設定都會留著；也可以在「設定 → 關於 → App 版本」切換。更新時會自動抓同一版。

## 畫面

| 首頁 | 錄音＋播放列 | 設定 | 深色模式 |
|:---:|:---:|:---:|:---:|
| <img src="screenshots/home.png" width="180"> | <img src="screenshots/list.png" width="180"> | <img src="screenshots/settings.png" width="180"> | <img src="screenshots/dark.png" width="180"> |

| 耳機通話錄對方 | 轉成文字 | 逐字稿 | 聯絡人頁 |
|:---:|:---:|:---:|:---:|
| <img src="screenshots/shizuku.png" width="180"> | <img src="screenshots/transcribe.png" width="180"> | <img src="screenshots/transcript.png" width="180"> | <img src="screenshots/contact.png" width="180"> |

| 多選＋標籤 | 通知按鈕＋桌面小工具 | 設定精靈 |
|:---:|:---:|:---:|
| <img src="screenshots/select.png" width="180"> | <img src="screenshots/widget.png" width="180"> | <img src="screenshots/setup.png" width="180"> |

> 以上是依照 v1.3.13 程式碼畫的介面示意圖，名字、數字和逐字稿都是示範資料；實際畫面會依手機系統略有不同。

## 第一次使用

1. 安裝 APK，打開 App，照「設定精靈」一步一步完成。
2. 開啟**無障礙服務**：找「通話錄音-奇奇828」→ 開啟。如果是灰色不能開，到應用程式資訊 → 右上角「⋮」→「允許受限設定」，再回來開。
3. 開啟**通知存取**，存檔時才會有對方的名字。
4. 電池不最佳化、小米自啟動、省電策略「無限制」都要設定，不然服務會被系統關掉。
5. 如果有裝 Cube ACR，先關掉它的無障礙服務，避免兩個 App 搶麥克風。
6. 首頁顯示「**待命中**」就可以了。打一通 LINE 測試，再聽聽看錄音。

## 用耳機也錄到對方（Shizuku，選擇性）

用耳機時，對方的聲音直接傳到耳機，不經過手機喇叭，麥克風幾乎只收得到自己。裝 [Shizuku](https://shizuku.rikka.app/) 之後，可以直接從系統拿到對方的聲音，掛斷後跟麥克風的聲音合成一個檔。

1. 安裝 Shizuku，照它的說明用「無線偵錯」啟動。
2. 在 App 的「設定 → 錄音 → 耳機通話錄對方（實驗）」授權並打開。
3. 首頁的 Shizuku 卡片變成**綠色**就準備好了。點卡片可以按「測試」。

要注意：

- 需要 Android 14 以上。已在小米 17 用藍芽耳機打 LINE 確認錄得到對方，其他手機不保證。
- 普通電話也支援（v1.3.10，要另外打開「也錄普通電話」）：直接錄電話線路，能不能用要看手機。
- **手機重新開機後，要再啟動一次 Shizuku。** 忘記的話會跳通知提醒，點通知或首頁的紅色卡片就會打開 Shizuku。
- 要在通話**開始前**就準備好，通話中才啟動的那一通通常錄不到對方。
- 沒裝或沒啟動時，麥克風照常錄音；用耳機通話會跳通知提醒。
- Shizuku 給的權限很高，只授權給你信任的 App。
- 不用 Shizuku 的話，用聽筒或擴音通話，兩邊都錄得到。

## 功能

### 錄音
- 自動錄 LINE；可以另外打開 WhatsApp、Messenger、Instagram、Telegram 等通話軟體，以及普通電話。
- 檔名自動用對方的名字。普通電話會從通話紀錄找聯絡人名稱或號碼（需要「通話紀錄」和「聯絡人」權限）。
- 錄音對象：全部都錄、只錄名單內的人，或名單內的人不錄（兩種名單分開存）。「不錄」要名字相同才算；「只錄」名字裡包含名單上的字也會錄。
- 認不出是哪個 App 的通話也先錄起來，之後認出不是要錄的才刪掉（可以關掉）。
- 錄音品質：高品質／標準／省空間。
- 通知按鈕：錄音中可以「標記重點」或「這通不要錄」，錄完可以「加星號」或「刪除」。
- 下拉快速設定的「通話錄音」按鈕，可以手動開始／停止。

### 不漏錄、不弄丟
- App 錄到一半被系統關掉，下次啟動會自動救回已經錄到的部分。
- 錄到一半沒聲音會重新接上麥克風，不行再換音源，接在同一個檔案裡。
- 每 15 分鐘檢查錄音服務，被關掉時跳通知；手機空間不足也會提醒。
- 每一步都寫進「運作紀錄」，沒錄到時查得到原因。

### 播放
- 聲波播放列、倍速、前後跳 10 秒、跳過靜音，切換分頁會繼續播放。
- 書籤：聲波上有橘色標記，點書籤跳過去，長按刪除。
- **放大**：播放時只拉高小聲的部分，原始檔不變。也可以在錄音選單選「放大小聲的一方」另存一份。
- 截取片段，另存成新錄音或直接分享。

### 轉成文字（實驗）
- 播放時按播放列的「**轉文字**」，會從停頓的地方一句一句辨識，並顯示剩餘時間；轉好後可以複製、分享，也搜尋得到。
- **點句子**就從那裡播放，播到哪句會標出來；**長按句子**可以修改或刪除（v1.3.17）。
- **說話的人**可以自己改：長按一句選「我」、對方或不標；「更多 → 標說話的人」可以一句一句點著換，也可以整份對調。
- **整理重點**：「更多 → 整理重點」把逐字稿和整理說明一起交給你選的 AI App（Claude、ChatGPT、Gemini…）。只傳文字，不傳錄音；不按就不會傳。
- 逐字稿頁上方可以**搜尋**，▲▼ 跳到上一個、下一個。在錄音清單搜到的，打開逐字稿會直接跳到那一句。
- **常錯字更正**（設定 → 工具）：一行一組「錯的字=對的字」，以後轉成文字會自動更正，也可以更正以前的。
- **離線模型（建議，只有完整版有）**：下載後完全離線，**聲音不會傳出去**。都不支援台語。在「設定 → 工具 → 離線語音模型」選要下載哪個、用哪個，也可以刪除：

  | 模型 | 下載／安裝後 | 特色 |
  |---|---|---|
  | SenseVoice（快速） | 163 MB／239 MB | 最快，平常用這個就夠 |
  | Qwen3-ASR（高精準） | 878 MB／987 MB | 短句、含糊的話比較準，有標點，時間約 6 倍以上 |
  | FireRedASR2（國語） | 838 MB／1.2 GB | 國語和中國各地口音，沒有標點，時間約 8 倍以上 |

- 下載兩個以上時，逐字稿頁「更多 → 重新轉換」可以選用哪個模型再轉一次。
- 沒下載模型時，可以用手機內建的語音辨識（Android 13 以上）；離線辨識不能用時會改用一般語音辨識，**聲音可能會傳到語音服務的伺服器**。
- **標出誰在講話**（v1.3.13）：用耳機通話、而且 Shizuku 有錄到對方時，每句前面會標「我」或對方的名字。聽筒、擴音和以前的錄音沒有分開錄，不會標。
- 逐字稿存在手機裡，也可以按「存成文字檔」另存到「Documents / 通話錄音」。

### 整理
- 星號、備註、標籤（可自訂）、重新命名，可以用名字、備註、標籤、逐字稿搜尋。
- 刪除的錄音先放在**回收桶**（設定 → 工具 → 回收桶），30 天內可以還原，星號、備註、逐字稿都還在。自動清理刪掉的不會進回收桶。
- 沒抓到名字時，錄完的通知會多一個「**補名字**」，從以前錄過的人裡面選。
- 往右滑加星號、往左滑刪除；長按多選，一次刪除、分享或加標籤。
- 聯絡人頁：點頭像，看跟這個人的所有通話、通數和總時長。
- 統計：每天通話量、各通話軟體、最常通話的人。
- 自動清理：只保留最近 N 天，加星號的不刪。

### 其他
- 桌面小工具、26 種配色（12 種亮色）、設定頁的大項目可以收起來、深色模式、右上角 A− / A+ 調整字體大小。
- 設定備份／還原：設定、名單、星號、備註、標籤、書籤、逐字稿存成一個檔案，換機時匯入。手機上已經有的逐字稿不會被蓋掉。錄音檔要自己另外複製。
- 有新版時，右上角會出現紅色「**更新**」，按一下直接下載安裝。

錄音檔存在 **內部儲存空間 / Recordings / 通話錄音**（.m4a）。v1.3.1 以前錄的在 Recordings / LINE錄音，App 會一起顯示。

> 錄音前請先了解當地的法律，必要時先告知對方。

## 運作原理

- **無障礙服務**負責錄音。Android 10 以後，一般 App 在別的 App 通話時會被系統靜音，無障礙服務可以同時使用麥克風。
- 偵測通話有三種方式：系統音訊模式改變、正在播放通話用途的聲音、每 1.5 秒檢查一次。再用通話通知或畫面判斷是哪個 App。
- 掛斷 2.5 秒後才停止，網路斷斷續續不會被切成好幾段。
- 錄音中先寫成隨時中斷都能用的 AAC 暫存檔，掛斷後才轉成 m4a，不重新壓縮。
- 開頭 5 秒完全沒聲音會自動換音源，找到能用的會記住。
- 耳機通話時，由 Shizuku 的 shell 程序向系統取得通話播放的聲音。隱藏功能的呼叫方式參考 [scrcpy](https://github.com/Genymobile/scrcpy)（Apache License 2.0）。

## 檔案說明

| 檔案 | 功能 |
|---|---|
| `RecorderAccessibilityService.kt` | 錄音核心：偵測通話、錄音、自動補救、錄音中紅點 |
| `Vault.kt`、`Adts.kt` | 錄音暫存、合成 m4a、救回中斷的錄音 |
| `FarVoice.kt`、`FarService.kt`、`FarDsp.kt` | 透過 Shizuku 錄對方的聲音、混音 |
| `Leveler.kt`、`Louder.kt` | 放大小聲的一方 |
| `Transcriber.kt`、`SpeechPrep.kt` | 轉成文字 |
| `TranscriptActivity.kt`、`TranscriptText.kt` | 逐字稿：點句播放、修改、存成文字檔 |
| `FixWords.kt` | 常錯字更正 |
| `TrashActivity.kt` | 回收桶 |
| `Speakers.kt` | 分辨是自己還是對方在講話 |
| `Asr.kt`、`ModelDialog.kt`、`AsrService.kt`、`Bzip2.kt`、`Hant.kt` | 離線語音模型：下載、辨識、簡體轉繁體 |
| `LineNotificationListener.kt`、`CallNames.kt` | 監聽通話通知、分辨對方名稱 |
| `Support.kt` | 設定、運作紀錄、存檔、通知 |
| `Player.kt`、`Media.kt` | 播放列、聲波、截取片段 |
| `MainActivity.kt` | 首頁 |
| `RecordingsActivity.kt`、`ContactActivity.kt`、`StatsActivity.kt` | 錄音清單、聯絡人頁、統計 |
| `SettingsActivity.kt`、`SetupActivity.kt` | 設定、設定精靈 |
| `LogActivity.kt` | 運作紀錄 |
| `Updater.kt`、`Backup.kt` | 更新、設定備份／還原 |
| `WidgetProvider.kt`、`RecTileService.kt`、`ActionReceiver.kt` | 桌面小工具、快速設定按鈕、通知按鈕 |
| `WatchdogJob.kt` | 定時檢查錄音服務 |

## 使用的開放原始碼

- [Shizuku-API](https://github.com/RikkaApps/Shizuku-API)
- [scrcpy](https://github.com/Genymobile/scrcpy)（Apache License 2.0）：系統音訊擷取的做法
- [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)（Apache License 2.0）和 [ONNX Runtime](https://github.com/microsoft/onnxruntime)（MIT）：離線語音辨識引擎
- [SenseVoice](https://github.com/FunAudioLLM/SenseVoice)、[Qwen3-ASR](https://github.com/QwenLM/Qwen3-ASR)（Apache License 2.0）、[FireRedASR2](https://github.com/FireRedTeam/FireRedASR2S)（Apache License 2.0）：語音模型，由 App 從 sherpa-onnx 的官方發布頁下載，依其模型授權使用
- [OpenCC](https://github.com/BYVoid/OpenCC)（Apache License 2.0）：簡體轉繁體字典
