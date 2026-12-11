# 参与开发

这是给维护者的仓库说明，包含目录结构、本机构建、签名和发布流程。普通用户安装请回到 [README.md](README.md)。

## 仓库结构

```text
src/app/com/eyecare/app/   Java 源码，唯一编译入口
build_orig.py              打包脚本：javac → d8 → 回填资源 → apksigner
design/                    设计稿与真机截图
libs/                      编译用 Android 框架 / AIDL stub
update/                    应用内更新元数据与已发布 APK
backup/                    本机构建归档（不提交）
*.md                       设计、实现与发布文档
```

## 构建环境

- JDK：javac 21，可用 `-source 8 -target 8`
- Android build-tools：`d8`、`apksigner`（当前本机 36.0.0）
- Python 3
- 一份带资源的 base APK：任一已发布版本即可
- 自己的 keystore：不要提交到仓库

仓库不包含签名密钥、base APK 和历史构建产物。`update/` 里的 APK 是应用内更新使用的发布产物，属于有意提交的文件。

## 本机构建

```bash
python3 build_orig.py \
  --base path/to/base.apk \
  --src src/app \
  --ks path/to/your.keystore \
  --alias your_alias --ks-pass your_pass --key-pass your_pass \
  --out-dir dist --out eye_care_usage_780.apk \
  --version-name 2.13.358 --version-code 780
```

脚本会复用 base APK 的清单和资源，替换 `classes.dex`，重新签名，并在成功时往 `backup/` 归档一份 APK、写入 `index.tsv`。

## 版本与发布

1. 修改 `README.md` 的当前版本号，并把 `--version-name` / `--version-code` 递增到高于线上版本。
2. 构建正式 APK，安装到真机做回归；确认 v2/v3 签名通过。
3. 把 APK 放到 `update/eye_care_usage_<code>.apk`，同时保留一份到 `dist/`。
4. 计算完整 SHA-256，更新 `update/version.json`：
   - `code`、`name`、`size`、`sha256`、`notes`
   - `apk` 三路下载地址（raw / gh-proxy / jsDelivr）
   - `url` 首选 raw 地址
5. 提交源码、`README.md`、`update/version.json` 和新 APK。
6. 推送 `main` 后创建并推送 `v<版本名>` tag；`.github/workflows/release.yml` 会读取 `update/version.json` 的 `code`，自动创建 GitHub Release 并上传 `update/eye_care_usage_<code>.apk`。
7. 发布后核对 Release 附件的 SHA-256 与本地 `dist/` 产物一致；jsDelivr 可能缓存，以 raw 地址为准。

## 回归检查

至少覆盖：

- 首次启动、已有数据升级启动
- 计时到期、全屏提醒、低调模式
- 媒体暂停与恢复（通知使用权已开 / 未开）
- 背景多选、固定底部删除按钮、撤销、点空白彻底删除
- 无障碍开关与系统实际状态一致
- 应用内检查更新、下载、校验与安装

## 代码约定

- 保持 Java 8 语法兼容，不引入 Gradle / AndroidX 依赖。
- 修改尽量小，避免顺手重构；动构建脚本或配置读写时先做真机验证。
- 不提交 keystore、密码、base APK、`backup/` 和个人数据。
- 新增设计或行为变化时，同步更新对应 `*.md`；面向用户的版本变化写入 `CHANGELOG.md`。

## 提交与 PR

- 一个 PR 只做一件事，说明改了什么、怎么验证的。
- 涉及界面改动附真机截图；涉及构建/签名改动附构建日志或校验结果。
- 不修改与目标无关的文件，不覆盖他人未提交的改动。

## 许可

贡献代码即表示同意以本仓库的 MIT License 发布。
