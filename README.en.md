# EyeCare Assistant

[简体中文](README.md) · [繁體中文](README.zh-Hant.md) · [English](README.en.md) · [日本語](README.ja.md)

Take a 20-second break every 20 minutes by default. Choose a full-screen break or a notification. No root access required.

**[↓ Download APK · v2.13.375 (797)](https://github.com/mengyun250-max/eyecare-assistant/releases/download/v2.13.375/eye_care_usage_797.apk)** · [GitHub Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest) · `com.eyecare.app`

## Home screen widgets

Countdown and break goals | Timer presets | Break backgrounds
--- | --- | ---
<picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_eyecare_preview.png"><img src="res/drawable-xxhdpi/widget_eyecare_preview.png" alt="Countdown and break goals" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_rhythm_preview.png"><img src="res/drawable-xxhdpi/widget_rhythm_preview.png" alt="Timer presets" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_bg_preview.png"><img src="res/drawable-xxhdpi/widget_bg_preview.png" alt="Break backgrounds" width="300"></picture>

## What’s new in build 797

- **Pause video and music together.** With media control enabled, the break screen can pause full-screen Telegram video alongside background music. It checks each player before resuming media it paused. If you switch tracks or seek, you may need to press play yourself. Support varies by player and device.
- **Quiet hours and app exceptions.** Schedule overnight periods by weekday or select apps to leave uninterrupted. Before a reminder, the app checks the main window and any focused floating window. Picture-in-picture alone does not trigger the floating-window exception. Fallback notifications also respect quiet settings.
- Review break counts, duration and skipped reminders in history. You can schedule automatic cleanup and drag to reorder your break backgrounds.

## Getting started

1. Install the APK and set your reminder interval and break duration.
2. Open permission settings. Display over other apps enables the break screen. Notification permission lets the app send reminders. Notification access lets it control media sessions.
3. Accessibility identifies the foreground window and can simulate taps in a recognized Telegram video viewer. Usage access provides statistics and helps identify the active app. If timing stops, check background activity restrictions.

## Privacy

Usage statistics, preferences and history stay on your device. Update checks contact GitHub and downloads may use mirrors. Review diagnostics before sharing them, as they may include package names and playback positions. Reminders are no substitute for medical advice.

<details>
<summary>APK · SHA-256</summary>

`48bf3b1fb6a87ff3be8e6a843340c56c165962ed4cf9571a0dffebb96703e086`

</details>

[Changelog](CHANGELOG.md) · [Build and contribute](CONTRIBUTING.md) · [MIT](LICENSE)
