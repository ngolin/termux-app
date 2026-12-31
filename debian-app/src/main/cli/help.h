// Local help is compiled into the executable so it also works without the bridge.
static const char overview[] =
    "android-cli · Debian Shell 的 Android 接口\n"
    "用法  android-cli [--stdin] 命令 参数...\n"
    "      android-cli help [主题]    或    android-cli 主题 --help\n"
    "\n"
    "常用场景（在手机上打开 Debian Shell 后执行）\n"
    "  android-cli help sms          填写短信、确认发送、读取短信\n"
    "  android-cli help phone        打开拨号界面并确认呼叫\n"
    "  android-cli help wechat       将文本分享给微信好友或群聊\n"
    "  android-cli help permission   权限定义、申请和撤销\n"
    "  android-cli help intent       JSON 字段、模式、回执与错误\n"
    "  也可按名称查询，例如 help permission READ_SMS 或 help intent SENDTO。\n"
    "\n"
    "命令\n"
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
    "request 只对已声明的运行时权限发起申请。--timeout 取 1 到 180 秒，默认 60。\n"
    "not_declared 表示清单未声明，unsupported 表示无法通过此方式请求，\n"
    "denied 表示未获授权。请按需申请，同一应用 UID 的进程共享授权。\n"
    "\n"
    "本 APK 声明的权限\n"
    "  READ_SMS                     读取短信内容与号码，按需申请\n"
    "  POST_NOTIFICATIONS           Android 13 起申请显示通知\n"
    "  INTERNET                     网络连接，安装时授予\n"
    "  ACCESS_NETWORK_STATE         获取网络状态和 DNS，安装时授予\n"
    "  FOREGROUND_SERVICE           运行前台服务，安装时授予\n"
    "  FOREGROUND_SERVICE_SPECIAL_USE  支持 runit 监管服务，安装时授予\n"
    "\n"
    "短信编辑、拨号和微信文本分享由目标应用确认，无需申请上述运行时权限。\n"
    "直接发送短信的 SEND_SMS、直接拨号的 CALL_PHONE 均未声明。\n"
    "示例见 android-cli help sms、android-cli help phone、android-cli help wechat。\n";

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
    "  timeout            等待结果超时，已启动的操作可能仍在进行\n";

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
    {"sms", sms},
    {"phone", phone},
    {"wechat", wechat},
    {"permission", permission},
    {"intent", intent},
    {"battery", battery},
    {"document", document},
    {"SENDTO", sms},
    {"DIAL", phone},
    {"SEND", wechat},
    {"READ_SMS", sms},
    {"SEND_SMS", sms},
    {"CALL_PHONE", phone},
    {"POST_NOTIFICATIONS", permission},
    {"INTERNET", permission},
    {"ACCESS_NETWORK_STATE", permission},
    {"FOREGROUND_SERVICE", permission},
    {"FOREGROUND_SERVICE_SPECIAL_USE", permission},
};
