---
name: android-cli
description: 在 Debian Shell 中操作这台 Android 手机时使用。任意目录均可运行 android-cli help，直接读写手机文件、相册、下载、文档、SD 卡和 USB 盘，查询电量、权限，读取短信、填写短信草稿、拨号、分享给微信、打开链接、选择文件或发送 Intent 并获取回执。
---

# Android 手机操作

使用内置的 `/usr/local/bin/android-cli`，无需安装 ADB。

## 相册、截图、下载和文档

**直接操作文件优先，即使只看一张照片或一份文档。** 已知路径就直接使用文件工具或 Debian 命令。路径不明时先查下面的目录。不要先打开相册、文件管理器或系统选择器，也不要因为缺少 `READ_MEDIA_IMAGES` 就断定文件不可读。

- **相册和照片**：先查 `/sdcard/DCIM/Camera`，再查 `/sdcard/DCIM` 和 `/sdcard/Pictures`。例如“看最近的照片”可运行 `ls -lt /sdcard/DCIM/Camera | head` 按修改时间找候选，再用支持图片的 `read` 工具直接打开目标原图。修改时间不一定是拍摄时间。
- **截图**：查看 `/sdcard/Pictures/Screenshots` 和 `/sdcard/DCIM/Screenshots`，直接读取匹配的图片。
- **下载**：优先查看 `/sdcard/Download`。例如“找刚下载的文件”可运行 `ls -lt /sdcard/Download | head`。用户要求保存到下载目录时直接写入此处。
- **文档**：优先查 `/sdcard/Documents`，再查 `/sdcard/Download`。例如 `find /sdcard/Documents /sdcard/Download -type f -iname '*合同*'`。直接读写文档路径，PDF、Word、Excel 等使用相应的本地解析工具。缺解析工具时不要误判为存储权限问题。
- **SD 卡和 USB 盘**：运行 `android-cli storage list`，按返回的 `path` 查找相应子目录。主卷别名是 `/sdcard`。Android 可能禁止列出 `/storage`，但仍允许访问具体卷。

## 遇到访问问题时

1. **缺权限时申请权限**。遇到访问被拒绝或共享目录不可见，运行 `android-cli permission check MANAGE_EXTERNAL_STORAGE`。若 `granted=false`，说明所有本机 Agent 和服务将能读写共享文件，经用户同意后在前台运行 `android-cli permission request MANAGE_EXTERNAL_STORAGE --timeout 120`。请用户在系统设置开启并返回。若用户拒绝，停止申请并说明限制。
2. **授权后重试原路径**。重新检查授权。旧会话没有挂载时，请用户重新打开相关终端或重启本机 Agent，再直接读写。用 `android-cli storage info /sdcard` 或实际卷路径检查挂载和读写状态。核实路径、文件名和设备是否仍连接，避免重复写入。只读卷不能靠重复申请权限变为可写。
3. **已有权限且直接访问仍失败，才尝试其他方式**。例如用 `android-cli help intent OPEN_DOCUMENT` 查看系统选择器用法，选取文件后用 `android-cli document read ID` 读取。不要一开始就弹出选择器。用户明确指定使用选择器时遵循其要求。

文件操作直接影响手机。只执行用户要求的操作，写入时核对目标路径，不覆盖无关文件。详细参数见 `android-cli help storage`。

## 其他 Android 操作

- 查电量，运行 `android-cli battery status`。
- 读取短信或填写短信草稿，查看 `android-cli help sms`。拨号、微信分享分别查看 `android-cli help phone` 和 `android-cli help wechat`。
- 打开链接或选择文件，查看 `android-cli help intent VIEW` 或 `android-cli help intent OPEN_DOCUMENT`。其他操作用 `android-cli help intent ACTION` 查参数和回执。
- 用 `android-cli permission check NAME` 检查权限。仅在任务需要且用户同意时按 `android-cli help permission NAME` 申请权限。

检查 JSON 的 `status`。`needs_user_action` 时请用户在手机上打开 Debian Shell。`submitted` 仅表示已提交请求，发送短信、拨出电话或分享可能仍需用户在目标应用中确认。不要自动重复提交。
