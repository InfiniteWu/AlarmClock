# AlarmClock

面向倒班人群的 Android 闹钟应用。两类闹钟共用一套精确调度内核：

1. **排班表闹钟**：读取企业 Excel 排班表，按用户班组自动生成白班、中班（连续夜班）、常白班（08:00–17:00）闹钟；排班表更新后自动同步并重排。
2. **自定义循环闹钟**：每 N 天同一时间（如每 4 天 06:30），解决系统闹钟不支持自定义周期的问题。

## 当前状态

实现阶段（2026-12-15，锁屏修复 2026-12-23）：Android app（单模块）与服务端 Worker 已实现，已部署到 `https://alarm.jorinedu.top`；Redmi Note 8（API 30）真机验证完成；Xiaomi 12X（Android 13 / HyperOS / API 33）核心链路（含后台冷启动响铃、前台服务提升、安全锁屏/息屏直接显示响铃页）已验证；UI/图标已改版为淡蓝品牌色。Doze、重启与 API 34+ 仍待验证。

- [架构设计 0.2.5](docs/ARCHITECTURE.md)
- [排班数据格式 0.2.5](docs/SCHEDULE_FORMAT.md)
- [任务拆分 0.2.5](docs/TASKS.md)
- [Spike / 真机验证记录](docs/SPIKE.md)
- [服务端说明](server/README.md)

### 已实现功能

- 排班数据：内置 2026-12（图片补充）与 2027（Excel 解析）标准 `ScheduleSnapshot`；多年度、`GapKind` 分类
- 排班闹钟：白班 06:45、中班/连续夜班 20:45、常白班 06:45（默认提前 75 分钟，可调）；`学`/`休`/`息` 不设闹钟；`夜` 不单独设闹钟
- 自定义循环闹钟：每 N 天、锚点日期、自定义时间，统一 30 天窗口
- 调度：`AlarmManager.setAlarmClock()`；`occurrenceId`/`registrationId` 双 ID；`plan/state.json` 原子提交 + 事务日志（PREPARED/APPLYING/VERIFIED/COMMITTING/COMMITTED/CLEANING）+ Reconciler
- 响铃：`AlarmReceiver`（goAsync、校验、补偿）→ `AlarmService`（`mediaPlayback` FGS，API 29+ 统一；后台被 ROM 拒绝时以全屏通知拉起 `AlarmActivity` 并通过 `ACTION_PROMOTE` 进入前台）→ `AlarmAudioPlayer`（USAGE_ALARM、震动、WakeLock 释放）→ `AlarmActivity`；通知关闭/稍后；`RingRecovery`
- UI/图标：淡蓝品牌色；线性风格自适应矢量图标（圆形表盘 + 12 刻度 + 指针 + 顶部胶囊挂环 + 两个圆罩铃铛 + 两个短支脚，参考用户示范图）；通知单色小图标；首页 / 排班 / 自定义 / 设置按 CRAP 整理；开发诊断信息与测试闹钟按钮移出普通 UI（debug 构建保留 adb 测试入口）
- 同步：`GET /api/v1/schedule/latest` + ETag/304；WorkManager 12h 同步 + 24h 维护；更新后事务式重排与本地通知
- 权限：精确闹钟、通知、全屏通知、电池优化状态检查与设置跳转；小米自启动/权限编辑入口
- 服务端：Excel 解析/校验/预览 diff/发布/回滚/导入；KV + R2；管理页面 `/admin`；单管理员发布约束

### 构建与测试

```bash
cd AlarmClock
GRADLE_USER_HOME="$PWD/.gradle-home" ./gradlew :app:assembleDebug
GRADLE_USER_HOME="$PWD/.gradle-home" ./gradlew :app:testDebugUnitTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n top.jorinedu.alarmclock/.MainActivity

cd server
npm test
npx wrangler deploy
node scripts/seed.js
```

### 后续验证与发布

- 锁屏响铃已在 12X 安全锁屏（亮屏锁屏 + 息屏）验证通过（v0.2 修复 `requestDismissKeyguard` 误用）；Doze 与重启后首次解锁重建仍待验证
- Xiaomi 12X 通知动作展开/点击走查；电池与后台资源 24h/72h 对照测试
- API 34+：`USE_FULL_SCREEN_INTENT` 可关闭降级、`mediaPlayback` FGS 合法性/行为（仍缺设备）

0.2 的关键修订：

- 每个 occurrence 独立状态，不再用全局 generation 丢弃有效闹钟
- 调度事务「先建新、后删旧」+ 崩溃重放 + Reconciler 对账
- 多年度排班快照，30 天窗口跨年正常
- 未知班次代码拒绝发布/应用，不再当休息
- 同步周期 6h → **12h**（可选 24h），304 不重建
- WakeLock 按音频生命周期持有并强制释放
- 先做精确闹钟 Spike，再投入 UI/服务端

0.2.2 业务口径（已定稿）：

- `常` = 常白班 **08:00–17:00**，默认开启（闹钟 06:45）
- 默认提前量 **75 分钟**，白/中/常统一，用户可按班次覆盖
- `学` 不设闹钟，按 `REST` 处理
- `中` + `夜` 是同一连续班次；**闹钟只由 `中` 生成，`夜` 不单独设闹钟**（中班闹钟 20:45）
- APK 直接分发，未来上 Google Play，**不上国内商店**；推送若做只用 FCM
- 真机：Redmi Note 8（API 30）+ Xiaomi 12X（Android 13 / HyperOS / API 33）；API 34+ 仍需补测
- 接受「首次解锁前不保证恢复闹钟」的第一阶段方案
- Cloudflare 账号与自有域名已具备，wrangler OAuth 已登录并验证权限；自定义域名 `alarm.jorinedu.top`；数据不要求境内留存

0.2.3 设计修订：

- 响铃 FGS 改用 **`systemExempted`**（`FOREGROUND_SERVICE_SYSTEM_EXEMPTED`），不再用 `mediaPlayback`
- 新增 `registrationId`：参数变化注册全新 PendingIntent，成功后才取消旧注册，失败旧闹钟仍有效
- Receiver `goAsync` 异步校验；补全 `EXTRA_TRIGGER_AT` 与持久化 `AlarmPayload`
- 同一时刻多来源闹钟合并为 `sources` 列表
- 健康度改为「计划完整性 + 注册完整性」两层判断
- 精确闹钟权限撤销不依赖广播，改靠前台/注册前检查
- WakeLock 与实际音频播放对齐（最长 10 分钟，按需续期）
- 服务端先写不可变版本，再更新 latest 指针
- 新增 M5-11 电池与后台资源专项测试

0.2.4 补充数据：

- 2026 年 12 月排班数据：`data/2026-12.json`（来源排班照片转录，不单独提供 Markdown 排班表）
- 机器可读数据：`data/2026-12.json`
- 说明：图片中的 12 月是 **2026-12**，与 2027 年 1 月 1 日 4班 `中→夜` 衔接一致
- 2026-12 统计：白/中/夜/休各 31、息 18、常 8、学 5，共 155 格
- 跨年边界：4班 2026-12-31 `中` 闹钟 20:45；5班 2027-01-01 `中` 闹钟 20:45；1班 2027-01-01 `白` 闹钟 06:45
- 2026 年度快照为标准 `ScheduleSnapshot`，只包含 12 月并带 `coverage.complete=false`；缺失月份按 `GapKind` 分类处理

0.2.5 评审修订：

- Receiver `goAsync` 明确 8 秒预算、1 秒等锁上限；RINGING 写入后服务未启动可由 `RingRecovery` 恢复，不依赖 `onDestroy`
- 调度事务增加 `COMMITTING`/`CLEANING`：`plan/state.json` 同一原子文件提交计划与 occurrences；提交点后旧注册失效，清理失败可重试
- 同一时刻多来源合并规则确定化：主来源固定优先级、铃声取主来源、震动任一来源开启即开启、稍后取主来源
- 2026-12 改为标准 `ScheduleSnapshot`；缺口分 `YEAR_MISSING` / `MONTH_MISSING` / `TEAM_DATA_MISSING` / `DATA_INVALID`
- 9.6 每日维护移除旧版固定数量健康度描述
- FGS 调用区分 API 29–33 与 API 34+ 两条路径

0.2.6 实现修订（2026-12-15，真机验证后）：

- 响铃 FGS 类型统一为 **`mediaPlayback`**（`FOREGROUND_SERVICE_MEDIA_PLAYBACK`），移除 `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`；API 33 HyperOS 拒绝后台 `startForeground` 的根因是 ROM 后台限制，与类型无关；兜底方案为「高优先级全屏通知 → `AlarmActivity` → `ACTION_PROMOTE` 提升服务为前台」，并始终保留普通通知与停止时取消通知
- UI 改版：淡蓝品牌色、新自适应闹钟矢量图标（双铃 + 双支脚与表盘相连）、单色通知图标、CRAP 走查、普通 UI 隐藏开发/测试信息（debug 构建保留 adb 测试接收器）
- 12X（API 33 / HyperOS）核心响铃链路、通知权限、后台冷启动、安全锁屏/息屏响铃验证通过；Doze/重启/API34+ 仍未验证，详见 `docs/SPIKE.md`
- 年界缺数据可推断，表内 `中/夜` 矛盾标记 `DATA_INVALID` 不自动生成
- KV 发布明确单管理员/单发布流程，`baseRevision` 不是原子 CAS
- M5-11 细化电池测试对照条件（batterystats reset、24h/72h、记录触发次数等）

## 样板排班表

原始排班 Excel 不随仓库提供；已解析为内置排班数据（`app/src/main/assets/schedules/2027.json`、`data/2026-12.json`）。

- 12 个月 × 5 个班组，365 天无缺失
- 班次代码：白、中、夜、休、息、学、常
- 班次时间（表尾备注）：白 08:00–22:00；中 22:00–24:00；夜 00:00–08:00
- **关键规则**：`中`（D 日 22:00）+ `夜`（D+1 日 00:00–08:00）是同一个连续夜班，闹钟在 D 日 22:00 前响；`夜` 不单独设闹钟。详见架构文档。

## 技术栈（计划）

- Android：Kotlin 2.5.0 / Compose BOM 2026.12.00 / AGP 9.5.3 / Gradle 9.6.0 / compileSdk 37.1 / minSdk 29
- 服务端：Cloudflare Workers + KV + R2（FCM 仅作第二版可选增强）
- 调度：`AlarmManager.setAlarmClock`（精确闹钟，离线、Doze 可用）
