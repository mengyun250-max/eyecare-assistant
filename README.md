# 护眼助手（EyeCare Assistant）

用眼计时与休息提醒的 Android 应用：按你的使用节奏定时提醒休息，提醒时自动暂停媒体播放，并统计每天真正休息的次数。

- 包名：`com.eyecare.app`
- 当前版本：`2.13.358`（versionCode 780）
- 语言 / 构建：Java + 自研打包脚本（不用 Gradle）

## 功能

- **用眼计时**：累计前台使用时长，按设定间隔（默认 20 分钟）触发休息提醒。
- **休息提醒**：全屏提醒页（可切「低调模式」），展示护眼提示与背景图。
- **媒体暂停**：提醒出现时暂停正在播放的音乐 / 视频，休息结束后恢复。
- **免打扰应用**：按「全部 / 常用 / 游戏 / 已选」管理不打断的应用，支持搜索、全选、清空。
- **历史记录**：按天统计休息次数与时长，支持「加载更多」与清空。
- **自动清理**：按周期自动清理历史数据（每天 / 7 天 / 30 天 / 90 天可选）。
- **背景自定义**：提醒页背景图支持多选、长按拖动排序、删除后可撤销；点空白彻底删除。
- **无 Root / 无外挂权限**：依赖无障碍服务识别前台应用，所有数据本地存储。

## 目录结构

```
src/app/com/eyecare/app/    Java 源码（唯一编译入口）
build_orig.py               打包脚本：javac → d8 → 回填资源 → apksigner
design/                     设计稿与真机截图
libs/                       编译用的 Android 框架/AIDL stub
*.md                        设计与实现记录
```

## 构建

仓库**不包含**签名密钥与历史 APK。

依赖：

- JDK（javac 21 可用，源码按 `-source 8 -target 8` 编译）
- Android build-tools（`d8` / `apksigner`，本机为 `36.0.0`）
- Python 3

准备：一份带资源的 base APK（任一已发布版本即可）和你的 keystore，然后：

```bash
python3 build_orig.py \
  --base path/to/base.apk \
  --src src/app \
  --ks path/to/your.keystore \
  --alias your_alias --ks-pass your_pass --key-pass your_pass \
  --out-dir dist --out eyecare_assistant.apk \
  --version-name 2.13.356 --version-code 773
```

脚本会复用 base APK 的清单与资源，替换 `classes.dex` 并重新签名；每次成功会往 `backup/` 归档一份 APK 并写 `index.tsv`。

## 说明

- 当前版本 `2.13.358`（versionCode 780），源码位于 `src/app`，后续版本在此基础上维护。
- 历史数据与配置全部保存在应用私有目录，不联网、不上传。

## 免责声明

本项目用于个人护眼提醒。休息提醒不构成医疗建议；长时间用眼请遵医嘱。

## 开源协议

本项目使用 MIT License，详见 [LICENSE](LICENSE)。
