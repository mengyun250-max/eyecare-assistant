# 護眼助手 · EyeCare Assistant

[简体中文](README.md) · [繁體中文](README.zh-Hant.md) · [English](README.en.md) · [日本語](README.ja.md)

預設每 20 分鐘提醒你休息 20 秒。可選擇全螢幕提醒或僅接收通知，無需 Root。

**[↓ 下載 APK · v2.13.375 (797)](https://github.com/mengyun250-max/eyecare-assistant/releases/download/v2.13.375/eye_care_usage_797.apk)** · [GitHub Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest) · `com.eyecare.app`

## 主畫面小工具

倒數與休息達標率 | 調整提醒間隔 | 切換休息背景
--- | --- | ---
<picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_eyecare_preview.png"><img src="res/drawable-xxhdpi/widget_eyecare_preview.png" alt="倒數與休息達標率" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_rhythm_preview.png"><img src="res/drawable-xxhdpi/widget_rhythm_preview.png" alt="調整提醒間隔" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_bg_preview.png"><img src="res/drawable-xxhdpi/widget_bg_preview.png" alt="切換休息背景" width="300"></picture>

## 797 版更新

- **同時暫停影片和音樂。** 開啟媒體暫停後，休息畫面可同時暫停 Telegram 全螢幕影片和背景音樂。休息結束時會逐一檢查播放狀態，盡量只恢復本次暫停的內容。切換曲目或拖曳進度後可能需要手動播放，實際效果取決於播放器和系統。
- **勿擾模式。** 可按星期設定跨夜時段或指定應用程式。提醒前會重新檢查主要視窗和取得焦點的浮動視窗，子母畫面不會單獨觸發浮動視窗的勿擾規則。備用通知也會檢查勿擾設定。
- 歷史紀錄可查看休息次數、時間及略過原因，並可定期清除。休息畫面支援多張背景圖，可拖曳排序。

## 開始使用

1. 安裝 APK，在首頁設定提醒間隔和休息時間。
2. 依權限設定頁面的提示授權。懸浮視窗用於顯示休息畫面，通知權限用於傳送提醒，通知存取權用於控制媒體播放。
3. 無障礙服務可辨識前景視窗，並在辨識出的 Telegram 影片畫面模擬點按。使用情況存取權用於統計和輔助辨識。若計時經常中斷，請檢查背景執行限制。

## 資料與隱私

使用統計、設定和歷史紀錄儲存在本機。檢查更新會連線至 GitHub，下載時可能使用鏡像站。診斷紀錄可能包含套件名稱和播放進度，分享前請先檢查。提醒功能無法取代醫療建議。

<details>
<summary>APK · SHA-256</summary>

`48bf3b1fb6a87ff3be8e6a843340c56c165962ed4cf9571a0dffebb96703e086`

</details>

[更新紀錄](CHANGELOG.md) · [建置與貢獻](CONTRIBUTING.md) · [MIT](LICENSE)
