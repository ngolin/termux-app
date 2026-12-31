// Local help is compiled into the executable so it also works without the bridge.
static const char overview[] =
    "android-cli · Debian Shell 的 Android 接口\n"
    "用法  android-cli [--stdin] 命令 参数...\n"
    "      android-cli help [主题]    或    android-cli 主题 --help\n"
    "\n"
    "通用调用 · 下方示例只是常用场景\n"
    "  所有权限名都可传给 permission check NAME 和 permission request NAME。\n"
    "  手机文件优先直接读写，缺权限时申请，授权后重试仍失败再考虑选择器。详见 help storage。\n"
    "  先查 declared、runtime 和 granted。普通权限按需申请，所有文件访问需在设置中开启。\n"
    "  intent start 和 intent broadcast 接受完整的系统或第三方 action 名称。\n"
    "  能否执行取决于 Android 权限、目标组件和桥接支持的参数。\n"
    "  常用场景直接看本地示例。其他名称可用以下命令查看用法和参考链接。\n"
    "  android-cli help permission NAME\n"
    "  android-cli help intent ACTION\n"
    "\n"
    "常用场景（在手机上打开 Debian Shell 后执行）\n"
    "  android-cli help app          查询 Debian Shell 或其他可见应用的 APK 版本\n"
    "  android-cli help storage      发现手机存储、SD 卡和 USB 盘，查询读写权限\n"
    "  android-cli help sms          填写短信、确认发送、读取短信\n"
    "  android-cli help phone        打开拨号界面并确认呼叫\n"
    "  android-cli help wechat       将文本分享给微信好友或群聊\n"
    "  android-cli help permission   权限定义、申请和撤销\n"
    "  android-cli help intent       JSON 字段、模式、回执与错误\n"
    "  android-cli help permission CAMERA       相机、麦克风和定位\n"
    "  android-cli help intent VIEW             打开链接\n"
    "  android-cli help intent OPEN_DOCUMENT    选择文件并读取内容\n"
    "  android-cli help intent APPLICATION_DETAILS_SETTINGS  应用设置\n"
    "\n"
    "命令\n"
    "  storage list | storage info PATH\n"
    "  app info [PACKAGE]\n"
    "  permission catalog | list | settings\n"
    "  permission check NAME\n"
    "  permission request NAME [--timeout SECONDS]\n"
    "  sms compose NUMBER [MESSAGE]    sms list [--limit N]\n"
    "  phone dial NUMBER               battery status\n"
    "  intent send JSON\n"
    "  intent start --action ACTION [--for-result] [选项]\n"
    "  intent broadcast --action ACTION [--ordered] [选项]\n"
    "  intent listen --action ACTION [--timeout SECONDS]\n"
    "  document read ID\n"
    "\n"
    "--stdin 读取标准输入直到 EOF，作为最后一个参数。请求共限 16 KiB。\n"
    "普通调用向标准输出写一条 JSON。退出码 0 表示 ok 或 submitted，\n"
    "非零时请检查 status 和标准错误。帮助在本地显示，不发起 Android 操作。\n";

static const char sms[] =
    "短信 · android.intent.action.SENDTO\n"
    "目的  在短信应用中填写收件人和正文，检查内容后点发送。\n"
    "权限  撰写短信无需 READ_SMS 或 SEND_SMS。当前 APK 未声明 SEND_SMS。\n"
    "      READ_SMS 用于读取短信，和撰写分开授权。\n"
    "\n"
    "快捷命令（号码和正文请替换为自己的内容）\n"
    "  android-cli sms compose +12025550123 '我到了，稍后见。'\n"
    "  省略正文可以只填号码。正文包含空格时请用引号。\n"
    "\n"
    "等价的通用 Intent\n"
    "  android-cli --stdin intent send <<'JSON'\n"
    "{\n"
    "  \"mode\": \"activity\",\n"
    "  \"action\": \"android.intent.action.SENDTO\",\n"
    "  \"data\": \"smsto:+12025550123\",\n"
    "  \"extras\": {\"sms_body\": \"我到了，稍后见。\"}\n"
    "}\n"
    "JSON\n"
    "data 使用 smsto: 加收件号码。sms_body 是字符串，能否预填取决于短信应用。\n"
    "submitted 表示系统已受理打开界面的请求。发送和送达状态请在短信应用查看。\n"
    "\n"
    "读取最近的短信（可选）\n"
    "  android-cli permission check READ_SMS\n"
    "  android-cli permission request READ_SMS\n"
    "  android-cli sms list --limit 5\n"
    "--limit 取 1 到 50，默认 10。按时间倒序返回 id、address、body、date_ms。\n"
    "permission_required 表示需要授权。安装来源也可能限制 READ_SMS。\n";

static const char phone[] =
    "电话 · android.intent.action.DIAL\n"
    "目的  将号码填入拨号界面，在手机上核对号码、选择 SIM 卡并点呼叫。\n"
    "权限  DIAL 无需 CALL_PHONE 或读取联系人。当前 APK 未声明直接呼叫所需的\n"
    "      CALL_PHONE，使用 android.intent.action.CALL 可能被系统拒绝。\n"
    "\n"
    "快捷命令\n"
    "  android-cli phone dial +12025550123\n"
    "\n"
    "等价的通用 Intent\n"
    "  android-cli --stdin intent send <<'JSON'\n"
    "{\n"
    "  \"mode\": \"activity\",\n"
    "  \"action\": \"android.intent.action.DIAL\",\n"
    "  \"data\": \"tel:+12025550123\"\n"
    "}\n"
    "JSON\n"
    "data 使用 tel: 加号码，可包含国际区号前缀 +。请替换示例号码。\n"
    "submitted 表示系统已受理打开拨号界面的请求。通话是否接通请查看电话应用。\n"
    "no_handler 表示没有匹配的拨号应用。needs_user_action 时先打开 Debian Shell。\n";

static const char wechat[] =
    "微信 · android.intent.action.SEND\n"
    "目的  把纯文本交给微信，在微信里选好友或群聊，检查内容后点发送。\n"
    "权限  文本分享无需短信、电话、通讯录或存储权限。请先安装并登录微信。\n"
    "\n"
    "通用 Intent\n"
    "  android-cli --stdin intent send <<'JSON'\n"
    "{\n"
    "  \"mode\": \"activity\",\n"
    "  \"action\": \"android.intent.action.SEND\",\n"
    "  \"package\": \"com.tencent.mm\",\n"
    "  \"mime\": \"text/plain\",\n"
    "  \"extras\": {\"android.intent.extra.TEXT\": \"我到了，稍后见。\"}\n"
    "}\n"
    "JSON\n"
    "package 限定微信，mime 声明纯文本，android.intent.extra.TEXT 是正文字符串。\n"
    "标准分享接口由微信提供选择界面，无法按微信号指定收件人或取得送达回执。\n"
    "submitted 只表示系统已受理请求。若返回 no_handler，请检查当前用户下的\n"
    "微信版本是否支持文本分享，也可删掉 package 这一行，从系统候选应用选择。\n";

static const char permission_reference[] =
    "所有权限名均可通过通用命令查询和提交申请。请将 NAME 替换为权限名。\n"
    "  android-cli permission check NAME\n"
    "  android-cli permission request NAME\n"
    "申请前检查 declared=true、runtime=true、granted=false。最终由 Android 决定能否授权。\n"
    "Android Developers · 权限名称和用途\n"
    "  https://developer.android.com/reference/android/Manifest.permission\n"
    "AOSP Android 17 · 权限声明与保护级别\n"
    "  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/core/res/AndroidManifest.xml\n";

static const char intent_reference[] =
    "其他动作也支持用完整 action 字符串传参，包括第三方应用定义的动作。\n"
    "  android-cli intent start --action ACTION [--data URI] [--for-result]\n"
    "  android-cli intent broadcast --action ACTION --package PACKAGE [--ordered]\n"
    "完整 JSON 字段、回执和超时用法见 android-cli help intent。\n"
    "实际执行取决于权限和接收组件。受保护广播限系统发送，listen 仅支持部分电池和电源事件。\n"
    "Android Developers · 常用动作、参数和返回值\n"
    "  https://developer.android.com/guide/components/intents-common\n"
    "  https://developer.android.com/reference/android/content/Intent\n"
    "  https://developer.android.com/reference/android/provider/Settings\n"
    "AOSP Android 17 · Intent 定义和受保护广播清单\n"
    "  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/core/java/android/content/Intent.java\n"
    "  https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/core/res/AndroidManifest.xml\n";

static const char sensors[] =
    "相机、麦克风和定位 · 查看运行时权限\n"
    "  android-cli permission check CAMERA                使用相机\n"
    "  android-cli permission check RECORD_AUDIO          录音\n"
    "  android-cli permission check ACCESS_COARSE_LOCATION  大致位置\n"
    "  android-cli permission check ACCESS_FINE_LOCATION    精确位置\n"
    "这些权限在本版 APK 中均未声明，check 返回 declared=false，request 返回 not_declared。\n"
    "查看设备上的实际授权时请看 granted 字段。\n";

static const char view[] =
    "打开链接 · android.intent.action.VIEW\n"
    "  android-cli intent start --action android.intent.action.VIEW --data https://example.org\n"
    "data 是要打开的 URI。系统选择浏览器或匹配该链接的应用。请先将 Debian Shell 切到前台。\n"
    "submitted 表示系统已受理打开请求，no_handler 表示找不到匹配应用。\n";

static const char open_document[] =
    "选择文件 · android.intent.action.OPEN_DOCUMENT\n"
    "  android-cli intent start --action android.intent.action.OPEN_DOCUMENT --mime text/plain --category android.intent.category.OPENABLE --for-result --timeout 120\n"
    "在手机上选择一个文件。--mime 可改为 '*/*'，--for-result 等待选择结果。\n"
    "系统临时授权读取所选文件，无需申请全盘存储权限。取消选择返回 cancelled。\n"
    "若返回 document_id，将下方 ID 替换为该值，读取 Base64 内容。\n"
    "  android-cli document read ID\n"
    "每份快照上限 1 MiB，应用进程仅保留最近八份。\n";

static const char app_settings[] =
    "应用详情 · android.settings.APPLICATION_DETAILS_SETTINGS\n"
    "  android-cli permission settings\n"
    "  android-cli intent start --action android.settings.APPLICATION_DETAILS_SETTINGS --data package:io.termax.debian\n"
    "第一条打开 Debian Shell 的应用详情。第二条可替换 package: 后的应用包名。\n"
    "在系统界面中手动调整权限，回到终端后用 android-cli permission list 复查本应用授权。\n";

static const char storage[] =
    "手机共享存储 · Android 11 及以上\n"
    "  android-cli storage list                   列出当前用户的存储卷\n"
    "  android-cli storage info /sdcard           查看主卷\n"
    "  android-cli storage info /storage/1234-5678  用实际卷路径或其子路径查询\n"
    "list 返回 volumes，info 返回 volume。按路径匹配卷，不检查指定文件是否存在。\n"
    "path 为 Android 原路径，未挂载时可能为 null。primary 主卷，removable 可移除，\n"
    "emulated 模拟存储。state 为 mounted 或 mounted_ro 时卷已挂载。\n"
    "granted 表示所有文件访问授权。readable/writable 是应用当前对卷根的读写检查，\n"
    "具体文件仍受系统限制。卷不存在返回 not_found。不要依赖 ls /storage 枚举。\n"
    "SD 卡和 USB 盘按 Android 原路径访问。插拔后重新执行 storage list 获取最新路径。\n"
    "  android-cli permission check MANAGE_EXTERNAL_STORAGE\n"
    "  android-cli permission request MANAGE_EXTERNAL_STORAGE --timeout 120\n"
    "这是特殊访问权限。仅在用户同意后从前台申请，在系统设置中手动开启并返回。\n"
    "更改授权后重启本机 Agent、终端和后台服务。主卷别名为 /sdcard。\n"
    "  相册和截图  /sdcard/DCIM/Camera、/sdcard/Pictures/Screenshots、/sdcard/DCIM/Screenshots\n"
    "  下载  /sdcard/Download    文档  /sdcard/Documents，也检查下载目录\n"
    "  ls -lt /sdcard/Download /sdcard/Documents\n"
    "读写直接影响手机文件，所有本机 Agent、脚本和服务共享权限。其他应用私有目录仍受限。\n"
    "即使只有一个文件也先直接读写。缺权限时申请，授权后重试原路径。\n"
    "已有权限仍无法直接访问时，再尝试 android-cli help intent OPEN_DOCUMENT。\n";

static const char permission[] =
    "权限 · Android 授权给 Debian Shell\n"
    "  android-cli permission catalog            列出系统可见的平台权限\n"
    "  android-cli permission list               列出 APK 在清单中声明的权限\n"
    "  android-cli permission check READ_SMS     查询单项，支持完整权限名\n"
    "  android-cli permission request READ_SMS   在前台请求系统授权\n"
    "  android-cli permission settings           打开应用设置，查看或撤销授权\n"
    "\n"
    "权限名可写 READ_SMS 或 android.permission.READ_SMS。\n"
    "known 表示系统识别，declared 表示 APK 已声明，granted 表示已获授权。\n"
    "runtime 表示运行时权限，hard_restricted 表示还受安装来源限制。\n"
    "request 支持已声明的运行时权限及所有文件访问。--timeout 取 1 到 180 秒，默认 60。\n"
    "not_declared 表示清单未声明，unsupported 表示无法通过此方式请求，\n"
    "denied 表示未获授权。请按需申请，同一应用 UID 的进程共享授权。\n"
    "\n"
    "本 APK 声明的权限\n"
    "  MANAGE_EXTERNAL_STORAGE     共享存储读写，详见 android-cli help storage\n"
    "  READ_SMS                     读取短信内容与号码，按需申请\n"
    "  POST_NOTIFICATIONS           Android 13 起申请显示通知\n"
    "  INTERNET                     网络连接，安装时授予\n"
    "  ACCESS_NETWORK_STATE         获取网络状态和 DNS，安装时授予\n"
    "  FOREGROUND_SERVICE           运行前台服务，安装时授予\n"
    "  FOREGROUND_SERVICE_SPECIAL_USE  支持 runit 监管服务，安装时授予\n"
    "\n"
    "短信编辑、拨号和微信文本分享由目标应用确认，无需申请上述运行时权限。\n"
    "直接发送短信的 SEND_SMS、直接拨号的 CALL_PHONE 均未声明。\n"
    "示例  android-cli permission check POST_NOTIFICATIONS\n"
    "      android-cli permission request POST_NOTIFICATIONS\n"
    "其他常用查询见 android-cli help permission CAMERA。\n"
    "按名称查看示例或官方参考链接  android-cli help permission NAME\n";

static const char intent[] =
    "Intent · 将操作和参数交给 Android\n"
    "  android-cli intent send '{\"mode\":\"activity\",\"action\":\"android.intent.action.DIAL\",\"data\":\"tel:+12025550123\"}'\n"
    "  android-cli --stdin intent send < request.json\n"
    "\n"
    "JSON 字段\n"
    "  mode        必填，选择下面四种调用方式\n"
    "  action      动作名称，如 android.intent.action.SEND，可与 component 并用\n"
    "  component   显式目标 PACKAGE/CLASS，和 action 至少提供一项\n"
    "  package     将匹配范围限定到某应用，和 component 互斥\n"
    "  data        带方案的 URI，如 tel: 或 smsto:，禁用 file:、content:、intent:\n"
    "  mime        内容类型，如 text/plain\n"
    "  categories  字符串数组，如 [\"android.intent.category.OPENABLE\"]\n"
    "  extras      键值对象，值支持字符串、布尔值或数字\n"
    "  timeout     等待秒数，整数 1 到 180，默认 60\n"
    "\n"
    "mode 与结果\n"
    "  activity          打开界面，返回 submitted\n"
    "  activity_result   等待目标界面返回 result_code、data，取消时返回 cancelled\n"
    "  broadcast         发送普通广播，返回 submitted\n"
    "  ordered_broadcast 等待有序广播的最终 result_code、data 和 extras\n"
    "两种广播都必须指定 package 或 component。启动界面需 Debian Shell 在前台。\n"
    "submitted 表示系统已受理请求。目标应用决定是否提供结果。\n"
    "发送短信、拨号、分享请分别查看 help sms、help phone、help wechat。\n"
    "打开链接、选择文件和应用设置请查看 help intent VIEW、OPEN_DOCUMENT、APPLICATION_DETAILS_SETTINGS。\n"
    "\n"
    "等价选项\n"
    "  intent start --action ACTION [--for-result]\n"
    "  intent broadcast --action ACTION [--ordered]\n"
    "  共用 --data URI、--mime TYPE、--category NAME（可重复）、--extras JSON、\n"
    "  --package PACKAGE 或 --component PACKAGE/CLASS、--timeout SECONDS。\n"
    "  intent listen --action android.intent.action.BATTERY_CHANGED\n"
    "  listen 等待一次支持的电池或电源事件。unsupported 返回可用动作列表。\n"
    "  document read ID 可读取文件选择器返回的 document_id，内容为 Base64。\n"
    "\n"
    "常见返回值\n"
    "  needs_user_action  请在手机上打开 Debian Shell 后重试\n"
    "  no_handler         没有应用能处理该 Intent\n"
    "  invalid_request    检查字段名、类型、URI 和 JSON 格式\n"
    "  busy               等待正在进行的交互结束\n"
    "  timeout            等待结果超时，已启动的操作可能仍在进行\n"
    "\n"
    "按动作查看示例或官方参考链接  android-cli help intent ACTION\n";

static const char app[] =
    "应用信息 · android-cli app info [PACKAGE]\n"
    "  android-cli app info                   默认查询当前 Debian Shell APK\n"
    "  android-cli app info io.termax.debian  显式指定 Debian Shell 包名\n"
    "\n"
    "成功时 status 为 ok，package 为应用包名，versionName 为版本名称（可能为 null），\n"
    "versionCode 为整数版本号，targetSdk 为应用的目标 Android API 级别。\n"
    "无需运行时授权。查询其他应用时受 Android 默认包可见性限制。\n"
    "not_found_or_not_visible 表示未安装或不可见，不能据此断定应用未安装。\n"
    "包名格式错误或参数过多时返回 invalid_request。失败时退出码为非零。\n";

static const char battery[] =
    "电池状态\n"
    "  android-cli battery status\n"
    "返回系统最近的 BATTERY_CHANGED 事件，无需申请运行时权限。\n";

static const char document[] =
    "读取文件选择器的结果\n"
    "  android-cli document read ID\n"
    "使用 activity_result 返回的 document_id，内容为 Base64。每份上限 1 MiB，\n"
    "应用进程仅保留最近八份，过期返回 not_found。\n";

static const struct {
    const char *name;
    const char *text;
} help_topics[] = {
    {"app", app},
    {"storage", storage},
    {"android.permission.MANAGE_EXTERNAL_STORAGE", storage},
    {"sms", sms},
    {"phone", phone},
    {"wechat", wechat},
    {"permission", permission},
    {"intent", intent},
    {"battery", battery},
    {"document", document},
    {"android.intent.action.SENDTO", sms},
    {"android.intent.action.DIAL", phone},
    {"android.intent.action.SEND", wechat},
    {"android.intent.action.VIEW", view},
    {"android.intent.action.OPEN_DOCUMENT", open_document},
    {"android.settings.APPLICATION_DETAILS_SETTINGS", app_settings},
    {"android.permission.CAMERA", sensors},
    {"android.permission.RECORD_AUDIO", sensors},
    {"android.permission.ACCESS_COARSE_LOCATION", sensors},
    {"android.permission.ACCESS_FINE_LOCATION", sensors},
    {"android.permission.READ_SMS", sms},
    {"android.permission.SEND_SMS", sms},
    {"android.permission.CALL_PHONE", phone},
    {"android.permission.POST_NOTIFICATIONS", permission},
    {"android.permission.INTERNET", permission},
    {"android.permission.ACCESS_NETWORK_STATE", permission},
    {"android.permission.FOREGROUND_SERVICE", permission},
    {"android.permission.FOREGROUND_SERVICE_SPECIAL_USE", permission},
};
