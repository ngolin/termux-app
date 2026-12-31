---
name: android-cli
description: 在 Debian Shell 中操作这台 Android 手机时使用。任意目录均可运行 android-cli help，查询电量、权限，读取短信、填写短信草稿、拨号、分享给微信、打开链接、选择文件或发送 Intent 并获取回执。
---

# Android 手机操作

使用内置的 `/usr/local/bin/android-cli`。先按任务查看本地帮助，无需安装 ADB。

- 访问手机相册或下载目录，先查看 `android-cli help storage`。若 `$EXTERNAL_STORAGE` 为 `/sdcard`，可以直接操作该目录下的真实文件。仅需单个文件时优先使用系统选择器。
- 查电量，运行 `android-cli battery status`。
- 读取短信或填写短信草稿，查看 `android-cli help sms`。拨号、微信分享分别查看 `android-cli help phone` 和 `android-cli help wechat`。
- 打开链接或选择文件，查看 `android-cli help intent VIEW` 或 `android-cli help intent OPEN_DOCUMENT`。其他操作用 `android-cli help intent ACTION` 查参数和回执。
- 用 `android-cli permission check NAME` 检查权限。仅在任务需要且用户同意时按 `android-cli help permission NAME` 申请权限。

检查 JSON 的 `status`。`needs_user_action` 时请用户在手机上打开 Debian Shell。`submitted` 仅表示已提交请求，发送短信、拨出电话或分享可能仍需用户在目标应用中确认。不要自动重复提交。
