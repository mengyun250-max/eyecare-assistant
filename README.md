# 护眼助手 · EyeCare Assistant

[简体中文](README.md) · [繁體中文](README.zh-Hant.md) · [English](README.en.md) · [日本語](README.ja.md)

默认每 20 分钟提醒你休息 20 秒。可以用全屏提醒暂时放下手机，也可以只接收通知。无需 Root。

**[↓ 下载 APK · v2.13.375 (797)](https://github.com/mengyun250-max/eyecare-assistant/releases/download/v2.13.375/eye_care_usage_797.apk)** · [GitHub Releases](https://github.com/mengyun250-max/eyecare-assistant/releases/latest) · `com.eyecare.app`

## 桌面小组件

倒计时与休息达标率 | 调整提醒节奏 | 切换休息背景
--- | --- | ---
<picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_eyecare_preview.png"><img src="res/drawable-xxhdpi/widget_eyecare_preview.png" alt="倒计时与休息达标率" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_rhythm_preview.png"><img src="res/drawable-xxhdpi/widget_rhythm_preview.png" alt="调整提醒节奏" width="300"></picture> | <picture><source media="(prefers-color-scheme: dark)" srcset="res/drawable-night-xxhdpi/widget_bg_preview.png"><img src="res/drawable-xxhdpi/widget_bg_preview.png" alt="切换休息背景" width="300"></picture>

## 797 版有什么变化

- **视频和音乐一起暂停。** 开启媒体暂停后，休息页可以同时暂停 Telegram 全屏视频和后台音乐。结束时逐个核对播放状态，尽量只恢复本轮暂停的内容。如果切换了曲目或拖动过进度，可能需要手动继续播放。具体效果取决于播放器和系统。
- **免打扰。** 可以按星期设置跨夜时段，也可以单独选择应用。提醒前重新检查主应用和获得焦点的小窗，画中画不会单独触发小窗免打扰。备用通知也会检查免打扰设置。
- 在历史记录中查看休息次数、时长和跳过原因。可设置定期清理，也可以为休息页添加多张背景图并拖动排序。

## 开始使用

1. 下载并安装 APK，在首页设置提醒间隔和休息时长。
2. 按「权限设置」提示授权。悬浮窗用于显示休息页，通知权限用于发送提醒，通知使用权用于控制媒体会话。
3. 无障碍服务用于识别前台窗口，并可在已识别的 Telegram 视频界面模拟点击。使用情况访问用于用眼统计和辅助识别。计时若经常中断，请检查系统的后台运行限制。

## 数据与隐私

使用统计、设置和历史记录保存在本机。检查更新会访问 GitHub，下载时可能使用镜像。诊断日志可能包含应用包名和播放进度，分享前请检查内容。休息提醒不能替代医疗建议。

<details>
<summary>APK · SHA-256</summary>

`48bf3b1fb6a87ff3be8e6a843340c56c165962ed4cf9571a0dffebb96703e086`

</details>

[更新日志](CHANGELOG.md) · [构建与贡献](CONTRIBUTING.md) · [MIT](LICENSE)
