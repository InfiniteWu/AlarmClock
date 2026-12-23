# 精确闹钟链路 Spike / 真机验证记录

> 设备：
> - Redmi Note 8（`ginkgo`，MIUI 12.5 / Android 11 / API 30 / arm64-v8a）
> - Xiaomi 12X（`psyche` / 2112123AC，HyperOS OS1.0 V816 / Android 13 / API 33）
>
> 日期：2026-12-15；锁屏修复补充：2026-12-23
> 说明：2026-12-23 经用户在场授权，在 12X 安全锁屏上完成亮屏锁屏与息屏测试闹钟验证；重启、首次解锁、Doze 与 API 34+ 权限矩阵仍待后续验证。

## 构建与自动化测试

| 项目 | 结果 |
| --- | --- |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:assembleRelease`（R8 + 资源压缩，外部 release 签名） | 通过 |
| `./gradlew :app:testDebugUnitTest` | 11 个用例全部通过 |
| 服务端 `npm test` | 5 个用例全部通过 |
| 服务端部署 | `wrangler deploy` 成功，绑定 `alarm.jorinedu.top` |
| `GET https://alarm.jorinedu.top/health` | 200 |
| `GET /api/v1/schedule/latest?year=2026/2027` | 200 + ETag；`If-None-Match` → 304 |
| `GET /admin` | 200 |
| 未授权管理接口 | 401 |
| 上传真实 Excel 预览 | 200；12 月 × 5 班组 × 365 天；计数正确；diff 正确 |
| 发布修改版 → app 同步 → 新闹钟注册 | 通过（revision 2，generation 2，新增 2027-01-04 06:45 常白班闹钟） |
| 回滚 → app 同步 → 闹钟恢复 | 通过（revision 3，generation 3，新增闹钟消失） |

## 真机验证（Redmi Note 8 / API 30）

| 场景 | 结果 |
| --- | --- |
| 安装、首次启动、内置 2026-12 + 2027 数据加载 | 通过；首页显示下次闹钟 12月16日 06:45（1班 白班） |
| 30 天窗口注册 | `dumpsys alarm` 可见 `AlarmClockInfo` 精确闹钟；13 个排班闹钟全部注册 |
| 月历渲染 | 2026-12 数据与图片一致；`学` 显示不设闹钟；夜班跨日说明正确 |
| 自定义「每 4 天」创建 | 通过；生成 12/19、12/23、12/27… 并进入计划 |
| 测试闹钟（2 分钟）响铃 | 通过；到点触发 `AlarmReceiver` → `AlarmService` → `AlarmAudioPlayer`；WakeLock 获取、音频焦点获取、高优先级通知出现 |
| 响铃通知 | 显示「关闭 / 稍后 10 分钟」动作；点击通知内容可打开 `AlarmActivity` |
| `AlarmActivity` | 深色全屏界面，显示时间、标签、关闭/稍后按钮；按钮可用 |
| 稍后提醒 | 通过；状态变为 `SNOOZED`，生成新 `registrationId` 与新 PendingIntent；10 分钟后再次触发 `RINGING`；期间 WakeLock 释放、音频焦点释放 |
| 关闭闹钟 | 通过；状态变为 `DISMISSED`，通知移除，音频/WakeLock 释放 |
| 覆盖安装（`adb install -r`） | `MY_PACKAGE_REPLACED` 收到，进程被拉起并重建计划 |
| 网络同步 | 通过；设备 DNS 刷新后可访问 `alarm.jorinedu.top`，同步写入 meta（revision/etag/lastSyncAt） |
| 测试闹钟设置失败补偿（代码路径） | 已在代码实现：FGS 启动失败/超时标记 MISSED 并发通知 |
| 进程被杀后响铃 | 通过：`am kill` 后到点由系统拉起进程，`AlarmReceiver` → `AlarmService` 响铃（状态 RINGING、WakeLock、音频焦点均正常） |
| RingRecovery（RINGING 残留恢复） | 通过：force-stop 后重新打开 app，发现残留 RINGING 记录并恢复响铃；修复了重复 RING 启动覆盖通知的问题 |
| force-stop 后重新打开 app | 通过：force-stop 后系统清除全部 alarm；重新打开 app 后 13 个未来排班 alarm 全部重建（同步返回 304 也会对账重建） |

## 真机验证（Xiaomi 12X / Android 13 / HyperOS / API 33）

| 场景 | 结果 |
| --- | --- |
| 安装、首次启动 | 通过；默认 1班，加载内置 2026-12 + 2027；13 个排班闹钟注册到 `AlarmManager` |
| 精确闹钟权限 | `USE_EXACT_ALARM` 自动授予（`granted=true`，不可撤销） |
| 全屏通知权限 | `USE_FULL_SCREEN_INTENT` 已授予（`granted=true`） |
| 通知运行时权限 | 初始 `POST_NOTIFICATIONS=false`；首页显示「开启通知」按钮，点击弹出系统运行时授权框，授予后为 `true` |
| 后台冷启动响铃（`am kill` 后到点） | 音频与响铃状态正常：`AlarmReceiver` 拉起进程 → `AlarmAudioPlayer` 获取 WakeLock 与 `USAGE_ALARM` 音频焦点 → 状态 `RINGING` |
| HyperOS 后台 FGS 限制（关键问题） | 即使精确闹钟广播已被系统豁免（`Background started FGS: Allowed ... code:SYSTEM_ALLOW_LISTED`），`AlarmService.startForeground()` 仍被 MIUI 拒绝：`Service.startForeground() not allowed due to bg restriction`；已尝试省电策略“无限制”、自启动/后台弹出界面、deviceidle 白名单以及 `mediaPlayback`/`systemExempted` 类型，直接从广播后台启动 FGS 均被拒绝 |
| 解决方案：全屏通知 + Activity 提升前台 | `startForeground` 被拒后仍单独 `NotificationManager.notify` 高优先级闹钟通知（category=alarm、fullScreenIntent、关闭/稍后动作）；系统通过 full-screen intent 拉起 `AlarmActivity`（应用变为前台）→ Activity 发送 `ACTION_PROMOTE` 启动服务 → `startForeground` 成功。验证：`startForegroundCount=1`、`isForeground=true`、`foregroundId=1001`、`foregroundNoti` 含 2 个动作，`AlarmActivity` 显示并聚焦，未锁屏；直接 `startActivity` 被系统记录 `Background activity start ... allowBackgroundActivityStart: false` 拦截，最终由全屏通知 PendingIntent 拉起 |
| 进程被杀后响铃（新方案） | 通过：`am kill` 后 1 分钟测试闹钟到点，`AlarmReceiver` → `AlarmService` 播音频 → `AlarmActivity` 前台显示 → 服务成为前台服务并显示持续通知；点击「关闭闹钟」后音频停止、服务停止、通知移除 |
| 关闭/稍后与通知动作 | 关闭按钮已验证（Activity 内大按钮）；通知动作与通知栏展开待后续 UI 走查补充 |
| 屏幕超时 | 测试期间临时调为 30 分钟；测试结束已恢复为 `600000` ms（10 分钟） |
| 最终设备状态 | 班组恢复 1班；state 中 13 个未来排班闹钟为 `SCHEDULED` 且 `dumpsys alarm` 可见 13 个 RTC_WAKEUP 精确闹钟；无 `RINGING`/`SNOOZED` 残留；无待触发 debug 测试闹钟 |

### FGS 类型最终决定

- Manifest：`android:foregroundServiceType="mediaPlayback"`；权限：`FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`。**移除** `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`。
- 代码：API 29+ 统一调用 `startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)`。
- 理由：
  1. 服务的实际前台工作是播放闹钟音频（`MediaPlayer` + `USAGE_ALARM`），`mediaPlayback` 语义准确，是普通权限，符合 Google Play 前台服务类型政策；`systemExempted` 保留给系统豁免类场景，普通闹钟 app 不应依赖。
  2. API 33 真机问题根因是 HyperOS 的后台 FGS 限制，与类型无关（`mediaPlayback`/`systemExempted` 均被拒），因此 API 34+ 不再走 `systemExempted` 分支，统一类型降低版本差异。
  3. 兜底链路不依赖特定类型：`startForeground` 抛异常或静默失败时仍单独发全屏闹钟通知；`AlarmActivity` 可见后发送 `ACTION_PROMOTE` 让服务合法进入前台；`stopRinging()` 无论是否曾进入前台都会取消 `NOTIF_ID_ALARM`。
- API 34+ 仍缺真机：需验证 `USE_FULL_SCREEN_INTENT` 被用户关闭后的降级、`mediaPlayback` FGS 从精确闹钟广播启动的合法性与通知显示。

## 锁屏响铃修复验证（2026-12-23，Xiaomi 12X / Android 13 / HyperOS / API 33）

- 问题现象：闹钟在锁屏状态响起时，响铃页无法直接弹出，被系统锁屏界面阻挡，每次都必须先解锁才能显示（并非仅重启后首次解锁前）。
- 根因：`AlarmActivity.onCreate()` 调用了 `KeyguardManager.requestDismissKeyguard(this, null)`；在设置了 PIN/图案/密码的安全锁屏上，该调用会弹出系统解锁凭证界面/要求验证身份，盖住响铃页，导致必须解锁。另起始“正在准备响铃”通知未携带 `fullScreenIntent`，部分 ROM 只在通知首次发布时评估全屏 Intent。
- 修复（v0.2）：
  - 删除 `requestDismissKeyguard()` 调用，仅用 `setShowWhenLocked(true)` + `setTurnScreenOn(true)`（并兼容性添加 `FLAG_SHOW_WHEN_LOCKED | FLAG_TURN_SCREEN_ON | FLAG_KEEP_SCREEN_ON`）让响铃页直接覆盖锁屏，不解锁即可操作关闭/稍后。
  - `buildPreparingNotification()` 从一开始就携带 `fullScreenIntent` 与 `contentIntent`，避免首次通知不带全屏 Intent 导致锁屏下不拉起。
  - 设置页小米建议文案明确提示允许「锁屏显示」和「后台弹出界面」。
- 真机验证（设备安全锁屏 `isSecure=true`，`MIUIOP` 中锁屏显示/后台弹出界面均为 allow）：
  - 亮屏锁屏：1 分钟 debug 测试闹钟到点 → `KeyguardServiceDelegate showing=true`、`showingAndNotOccluded=true`、`mKeyguardOccluded=true`、`mCurrentFocus` 为 `AlarmActivity`、无 Bouncer；截图确认响铃页直接显示在锁屏上（12:40 界面）。不解锁点击「关闭闹钟」→ 状态 `DISMISSED`、服务停止、通知移除（`NotificationManager` 中 id=1001 计数 0），回到锁屏。
  - 息屏锁屏：`mWakefulness=Dozing` 状态下到点 → 自动点亮唤醒为 `Awake`，`AlarmActivity` 直接覆盖安全锁屏并聚焦；不解锁点击关闭成功，回到锁屏。
  - 测试后状态：13 个未来排班精确闹钟仍在；`RINGING`/`SNOOZED`/待触发 debug 闹钟均为 0；`screen_off_timeout=600000` 未变；设备停在锁屏，由用户自行解锁。
  - 说明：本次锁屏实测时因重装包尚未重新授予 `POST_NOTIFICATIONS`，实际由 `AlarmReceiver` 直接 `startActivity` 拉起 `AlarmActivity`（MIUI 后台弹出界面已允许）；测试后已用 `pm grant` 恢复通知权限。全屏通知路径此前已在 12X 解锁状态验证，v0.2 又为起始通知补充了 `fullScreenIntent`；锁屏下“仅靠全屏通知”拉起路径待下次关闭直接启动入口时补测。
- 待补：Redmi Note 8 锁屏响铃、重启后首次解锁前的限制、真正 Doze（非仅息屏）、API 34+ 全屏通知权限被关闭时的降级。

## UI / 图标改版验证（12X）

- 品牌色改为**淡蓝**（`#3F86C9` 主色、淡蓝容器、浅色背景；无绿色品牌色）；`AlarmActivity` 同步改为深蓝黑底 + 淡蓝强调。
- 新自适应矢量图标（`ic_launcher_foreground.xml` + 淡蓝渐变 `ic_launcher_background.xml`）：
  - 最终按用户提供的示范图（`/home/johnwoo/Pictures/Alarm.png`）改为线性闹钟：淡蓝背景 + 深蓝描边；大圆形表盘内填淡蓝白、12 条小时刻度、两根指针与中心轴环；左上/右上两只铃铛仅保留圆罩轮廓（藏在表盘后方，不做完整钟形）；顶部胶囊挂环 + 短连接杆；底部两只短支脚。
- 通知小图标改为专用单色 `ic_notification_alarm.xml`（双铃 + 表盘 + 双支脚），不再复用启动图标前景。
- CRAP 走查调整：
  - 首页：「下次闹钟」淡蓝大卡片为唯一视觉焦点；顶部统一“标题/同步状态 + 刷新”，字号层级明确；开发/测试字段从首页移除。
  - 排班：班组选择统一为等宽分段按钮；月历下方图例改为两行完整显示（不再横向裁切）；详情移除「表内代码」等技术文案，学习日/休息日仅显示用户结论。
  - 设置：班组选择统一等宽按钮避免「2班」换行；提前量标签精简避免折行；权限与小米引导集中展示。
  - 自定义：空状态文案面向用户；保留自定义循环闹钟新建/编辑/删除。
- 测试入口：移除正常 UI 中的「测试闹钟（2 分钟后）」按钮与当前设备/诊断信息；debug 构建提供仅用于 adb 的 `DebugTestReceiver`（`am broadcast -a top.jorinedu.alarmclock.DEBUG_TEST_ALARM --ei minutes 2`），release 构建不包含。

## 已知未覆盖 / 后续

- **锁屏全屏响铃**：2026-12-23 已在 12X（API 33 / HyperOS，安全锁屏）验证亮屏锁屏与息屏两种场景均直接显示 `AlarmActivity` 且无需解锁即可关闭（v0.2 修复）；Redmi Note 8 锁屏场景仍待验证。
- **Doze**：屏幕亮着时 `dumpsys deviceidle force-idle` 停在 INACTIVE；仍未完成真正 Doze 测试（息屏不等于 Doze）。
- **重启后重建 / 首次解锁**：未重启设备（会要求密码）；`BOOT_COMPLETED`/`USER_UNLOCKED` 广播代码已实现并记录，但真机重启验证待后续。
- **API 34+**：`USE_FULL_SCREEN_INTENT` 可关闭降级、`mediaPlayback` FGS 合法性/行为仍缺设备验证。
- **通知动作**：12X 通知栏展开后的「关闭/稍后」按钮点击需 UI 走查补充。
- **电池与后台资源测试**：M5-11 的 24h/72h 对照测试未做。
- **release 签名**：已配置 `~/.alarmclock/release.properties` + keystore；v0.2 使用同一 release 密钥签名，可覆盖安装 v0.1/debug（同一签名）。

## 设备恢复记录

- Redmi Note 8：`screen_off_timeout` 已恢复为 60000。
- Xiaomi 12X：`screen_off_timeout` 已恢复为 600000；班组 1班；13 个排班闹钟已注册。2026-12-23 修复验证后已安装 release v0.2（versionCode 2），重装导致数据重置为默认 1班并已重建 13 个排班闹钟；已恢复 `POST_NOTIFICATIONS` 并确认 `USE_FULL_SCREEN_INTENT`/`USE_EXACT_ALARM` 为已授予；设备停在安全锁屏，等待用户解锁，解锁后建议在权限设置中确认小米「自启动」仍为允许。
