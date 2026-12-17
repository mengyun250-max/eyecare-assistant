# 護眼助手 · EyeCare Assistant

[简体中文](README.md) · [繁體中文](README.zh-Hant.md) · [English](README.en.md) · [日本語](README.ja.md)

初期設定では 20 分ごとに 20 秒の休憩をお知らせします。全画面の休憩表示と通知のみのモードを選べます。Root 権限は不要です。

**[↓ APK をダウンロード · v2.13.375 (797)](https://github.com/mengyun250-max/eyecare-assistant/releases/download/v2.13.375/eye_care_usage_797.apk)** · [GitHub Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest) · `com.eyecare.app`

## ホーム画面のウィジェット

残り時間と休憩達成率 | タイマーの設定 | 休憩画面の背景
--- | --- | ---
<picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_eyecare_preview.png"><img src="res/drawable-xxhdpi/widget_eyecare_preview.png" alt="残り時間と休憩達成率" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_rhythm_preview.png"><img src="res/drawable-xxhdpi/widget_rhythm_preview.png" alt="タイマーの設定" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_bg_preview.png"><img src="res/drawable-xxhdpi/widget_bg_preview.png" alt="休憩画面の背景" width="300"></picture>

## ビルド 797 の変更点

- **動画と音楽を同時に一時停止。** メディア制御を有効にすると、休憩画面の表示時に Telegram の全画面動画とバックグラウンドの音楽を一時停止できます。休憩後は各プレーヤーの状態を確認し、今回停止したものだけを再開します。曲や再生位置を変更した場合は手動での再開が必要になることがあります。動作は端末やプレーヤーによって異なります。
- **通知を控える時間帯とアプリ。** 曜日ごとに日付をまたぐ時間帯を指定できます。リマインダーの直前にメイン画面とフォーカスのある小窓を確認します。ピクチャーインピクチャーだけでは小窓の除外ルールは適用されません。代替通知にも設定が反映されます。
- 履歴で休憩の回数や長さ、スキップの理由を確認できます。履歴の自動削除や背景画像の並べ替えにも対応しています。

## 使い方

1. APK をインストールし、ホーム画面で通知の間隔と休憩時間を設定します。
2. 権限設定を開きます。他のアプリの上に表示する権限は休憩画面に、通知権限はリマインダーに、通知へのアクセスはメディア制御に使います。
3. ユーザー補助サービスは前面のアプリを判別し、Telegram の動画画面を認識するとタップ操作を行うことがあります。使用状況へのアクセスは統計と前面アプリの判別に使います。タイマーが止まる場合はバックグラウンド実行の制限を確認してください。

## プライバシー

使用統計、設定、履歴は端末に保存されます。更新確認時には GitHub に接続し、ダウンロードにはミラーを使う場合があります。診断ログにはパッケージ名や再生位置が含まれることがあるため、共有前にご確認ください。本アプリは医療上の助言に代わるものではありません。

<details>
<summary>APK · SHA-256</summary>

`48bf3b1fb6a87ff3be8e6a843340c56c165962ed4cf9571a0dffebb96703e086`

</details>

[変更履歴](CHANGELOG.md) · [ビルドと開発への参加](CONTRIBUTING.md) · [MIT](LICENSE)
