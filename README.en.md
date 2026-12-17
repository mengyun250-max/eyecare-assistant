# EyeCare Assistant

[简体中文](README.md) · [繁體中文](README.zh-Hant.md) · [English](README.en.md) · [日本語](README.ja.md)

Get break reminders on your schedule, pause media automatically during breaks, and see how many breaks you actually take each day.

- Package name `com.eyecare.app`
- Current version `2.13.375` (versionCode 797)
- Download from [GitHub Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest)

## Features

- **Screen time** tracks foreground use and reminds you to rest at a configurable interval, every 20 minutes by default.
- **Break reminders** can appear full screen or as notifications. Show or hide the countdown, title and description independently.
- **Media controls** pause music and video when the reminder appears and resume playback when the break ends.
- **App exceptions** let you choose which apps to leave uninterrupted. Browse All, Frequent, Games or Selected, search by name, select all or clear the selection.
- **History** shows daily break counts and duration. Load more records or clear the list.
- **Automatic cleanup** clears history daily or every 7, 30 or 90 days.
- **Custom backgrounds** support multiple selection and reordering by long-pressing and dragging. Undo a deletion or tap an empty area to make it permanent.
- **No root required.** The accessibility service identifies the foreground app. All data stays on your device.

## Installation

1. Download and install the latest APK from [Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest).
2. Open permission settings on the home screen and follow the prompts to enable accessibility, overlays and notifications.
3. On some phones, allow high background power usage in system settings to keep the timer running.

## Permissions and privacy

The app uses the following permissions to operate.

- **Accessibility** identifies the foreground app for timing and media pause decisions.
- **Display over other apps** shows full-screen break reminders.
- **Notifications and notification access** enable reminders and media playback controls.
- **Usage access** provides foreground app and screen time statistics.
- **High background power usage** helps prevent the system from stopping the timer.

Screen time data, settings and history stay in the app’s private directory. The app connects to GitHub Releases to check for updates at startup and does not upload usage data.

## Development and builds

This project does not use Gradle. See [CONTRIBUTING.md](CONTRIBUTING.md) for the source layout, build instructions and release process.

- [Changelog](CHANGELOG.md)

## Disclaimer

This app provides personal break reminders. These reminders do not constitute medical advice. Follow your clinician’s guidance on prolonged screen use.

## License

Released under the [MIT License](LICENSE).
