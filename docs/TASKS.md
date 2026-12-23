# AlarmClock 任务拆分

> 版本：0.2.5（评审修订）
> 状态：开发中 —— Redmi Note 8（API 30）与 Xiaomi 12X（API 33 / HyperOS）核心链路已验证；UI/图标已改版为淡蓝；12X 安全锁屏响铃已验证；待 Doze、重启、API 34+ 验证。
> 关联：[架构设计](ARCHITECTURE.md) · [排班数据格式](SCHEDULE_FORMAT.md) · [验证记录](SPIKE.md)
>
> **实施进度**：M0 完成（骨架 + Spike）；M1 完成并已部署 `alarm.jorinedu.top`（KV/R2/管理页/解析/发布/回滚/种子数据）；M2 完成（模型/排班数据/班次块/计划/存储/排班/月历/设置/首页）；M3 完成 Redmi 可验证部分（调度事务/Receiver/Service/Activity/RingRecovery/Reconciler/权限/健康度/OEM 引导），12X API 33 后台冷启动与 FGS 提升已验证，锁屏/Doze/重启待补测；M4 完成（同步/WorkManager 12h/维护 24h/ETag/304/多年度/更新通知）；M5 部分完成（自定义循环、设置、淡蓝 UI/图标改版、CRAP 走查、debug-only 测试入口；电池测试待做、API 34+ 待测）；M6 未做（可选）。详见 [SPIKE.md](SPIKE.md)。
>
> 口径：`常` = 常白班 08:00–17:00（默认开启）；默认提前量 75 分钟（用户可覆盖）；`学` 不设闹钟；闹钟只由 `中` 生成，`夜` 不单独设闹钟；APK 直发 + 未来 Google Play；测试机为 API 30 + API 33 HyperOS；接受首次解锁前不保证恢复。
>
> 每个任务完成标准：代码 + 测试 +（涉及设备的）真机验证 + 必要文档更新。
> 工期是顺利情况下的编码估算，**不含**国产 ROM 测试、权限矩阵、异常恢复和返工；可靠性验收单独预留。

---

## M0 项目骨架 + 精确闹钟 Spike（1.5–2 天）

> 评审第 20 条：先把系统链路验证掉，再投入 UI 和服务端。核心风险不是 Compose，也不是 Excel，而是目标手机能否可靠完成 `AlarmManager → Receiver → FGS → 音频 → 锁屏`。

- [ ] **M0-01 Gradle 工具链**
  - 创建 `gradlew`、`gradle/wrapper/*`，`distributionUrl` 指向 Gradle 9.6.0
  - 准备 `.gradle-home`（可从现有项目复制 9.6.0 dist），或使用全局缓存
  - 验收：`GRADLE_USER_HOME="$PWD/.gradle-home" ./gradlew --version` 显示 9.6.0

- [ ] **M0-02 根构建文件**
  - `settings.gradle.kts`：`rootProject.name = "AlarmClock"`，`include(":app")`
  - `build.gradle.kts`：只声明插件 alias，不 apply `org.jetbrains.kotlin.android`
  - `gradle/libs.versions.toml`：AGP 9.5.3、Kotlin 2.5.0、Compose BOM 2026.12.00、compileSdk 37 + minor 1、minSdk 29、targetSdk 36
  - 验收：配置阶段无报错

- [ ] **M0-03 app 模块**
  - `app/build.gradle.kts`：`com.android.application` + `org.jetbrains.kotlin.plugin.compose` + `org.jetbrains.kotlin.plugin.serialization`
  - `namespace` / `applicationId` = `top.jorinedu.alarmclock`
  - `AndroidManifest.xml`、`MainActivity`、Compose 主题、空首页
  - 验收：`assembleDebug` 通过

- [ ] **M0-04 真机安装**
  - `adb install -r app/build/outputs/apk/debug/app-debug.apk`
  - 启动无崩溃
  - 验收：Redmi Note 8（API 30）显示首页

- [ ] **M0-05 精确闹钟 Spike（关键）**
  - 最小实现：`setAlarmClock` → `AlarmReceiver` → `AlarmService.startForeground`（**API 29+ 统一 `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`，Manifest 声明 `mediaPlayback` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`；0.2.6 已验证后修订**）→ `MediaPlayer(USAGE_ALARM)` → 全屏 Activity；ROM 拒绝后台 `startForeground` 时以全屏通知拉起 Activity 后 `ACTION_PROMOTE`
  - 验证：
    1. 设 2 分钟后响铃
    2. 锁屏
    3. 结束 app 进程（不是强行停止）
    4. Doze（`adb shell dumpsys deviceidle force-idle`）
    5. Receiver 是否触发
    6. FGS 是否启动
    7. 音频是否播放
    8. 关闭/稍后是否可用
  - 在 Redmi Note 8（API 30）与 Xiaomi 12X（Android 13 / HyperOS / API 33）上验证 API 29–33 路径；API 34+ 需在真机/云真机单独验证 `mediaPlayback` FGS 与全屏降级，结果分开记录
  - 同时记录：精确闹钟权限行为、通知权限、锁屏界面、HyperOS 自启动/省电/后台弹出设置
  - 结果写入 `docs/SPIKE.md`（设备、ROM、权限、现象、问题）
  - 验收：两条路径分别通过；API 34+ 未补测前不能视为全版本通过；不通过则先解决系统链路，不进入 M1

- [ ] **M0-06 工程卫生**
  - `.gitignore`（`.gradle/`、`.gradle-home/`、`build/`、`local.properties`、`*.apk`、`server/node_modules/`、`.wrangler/`、`docs/SPIKE.md` 是否提交由团队决定）
  - `local.properties` 使用项目内 `.android-sdk`（参考 yilinreading）
  - `README.md` 与 docs 链接
  - 可选：`git init` + 首次提交

---

## M1 服务端解析与发布（1.5–2 天）

> 第一版只做「解析 → 校验 → 预览 → 发布 → 读取」，不做设备 token、FCM、MiPush、在线状态。

- [ ] **M1-01 Worker 骨架**
  - `server/wrangler.toml`、`package.json`、`tsconfig.json`
  - KV binding `SCHEDULE_KV`、R2 binding `SCHEDULE_R2`
  - `GET /health`
  - 验收：`npx wrangler dev` 本地可访问

- [ ] **M1-02 类型与 schema**
  - `server/src/types.ts`：`ScheduleSnapshot`、`MonthSchedule`、`ShiftTemplate`、`ValidationIssue`
  - 与 [SCHEDULE_FORMAT.md](SCHEDULE_FORMAT.md) 第 2 节一一对应
  - 验收：TypeScript strict 通过

- [ ] **M1-03 Excel 解析器**
  - `server/src/parser/parseSchedule.ts`
  - 动态定位 `日期` 行、`N班` 行、月份标签；忽略 AH–AO
  - 读取表尾备注
  - 验收：对样板 xlsx 输出 12 月 × 5 班组 × 365 天

- [ ] **M1-04 校验器**
  - `server/src/parser/validate.ts`
  - 第 4.1 节必须项 → 422；第 4.2 节 warning
  - **未知班次代码 → 422，不允许当休息**
  - **merge 必须有 baseRevision；无基础版本的部分月份上传 → 422**
  - 错误带 month/team/day/cell
  - 验收：缺天、未知代码、重复班组、无基线 merge 等用例全部覆盖

- [ ] **M1-05 fixture 测试**
  - 仓库不保存原始排班 Excel；测试由 `app/src/main/assets/schedules/2027.json` 动态生成等价工作簿
  - `server/test/parser.test.ts`
  - 断言：白/中/夜各 365，休 362，息 247，常 61，学 60，总 1825
  - 断言：364 对 `中→夜`；01-01 4班夜、12-31 4班中边界
  - 2026-12 补充数据（`AlarmClock/data/2026-12.json`）：155 格，白/中/夜/休各 31、息 18、常 8、学 5；4班 12-31 中 + 2027-01-01 夜
  - 验收：`npm test` 全绿

- [ ] **M1-06 版本/存储**
  - `server/src/store/kv.ts`、`r2.ts`
  - 规范化哈希 `version`；`revision` 递增；`latest`/`versions` 键
  - R2 保存原始 xlsx
  - staged 存 KV，TTL 1 小时，记录 `baseRevision`
  - 验收：同内容重复发布 revision 不变

- [ ] **M1-07 diff**
  - `server/src/parser/diff.ts`
  - 与 `baseRevision` 对应版本逐日逐班组对比；summary + changes（最多 200 条）
  - 验收：修改一个代码能准确报出 date/team/from/to

- [ ] **M1-08 admin API**
  - `POST /admin/api/schedule/preview`（file/mode/year/baseRevision）
  - `POST /admin/api/schedule/publish`（stagedId/baseRevision/note）
  - `POST /admin/api/schedule/rollback`
  - `ADMIN_TOKEN` 鉴权；5 MB 限制
  - 发布写入顺序：先写不可变历史版本与 R2 原始文件并确认成功，最后更新 latest 指针
  - 发布时校验 latest revision 未变化；冲突 → `409 BASE_VERSION_CHANGED`。明确这只是应用层检查，不是 KV 原子 CAS
  - 第一版约束：单管理员、单发布流程；staged 记录 `consumedAt`/`publishedRevision`，同一 stagedId 只消费一次（重复 publish 幂等或 409）
  - 失败不覆盖 latest
  - 验收：预览 → 发布 → 回滚全流程通过；基线变化被拒；重复提交不重复递增 revision

- [ ] **M1-09 读取 API**
  - `GET /api/v1/schedule/latest?year=2027`
  - `ETag` / `If-None-Match` → 304
  - `GET /api/v1/schedule/versions?year=2027`
  - 按年度独立存储
  - 验收：curl 200/304/404 正确

- [ ] **M1-10 简单 admin 页面**
  - `server/public/admin.html`：token 输入、上传、预览 diff、确认发布、版本列表/回滚
  - 显示 `baseRevision`、warnings、代码计数
  - 发布按钮提交后禁用直到返回，防重复提交；展示“单管理员/单发布流程”提示
  - 不引入前端框架；同源 fetch
  - 验收：浏览器完成一次发布；基线冲突时有明确提示

- [ ] **M1-11 部署**
  - 部署到 staging Worker；绑自有域名 `alarm.jorinedu.top`（`wrangler.toml` 的 `[[routes]] custom_domain = true`；账号、域名、wrangler OAuth 已检查，见架构 8.9）
  - 上传真实样板表，保存返回 JSON 作为 app fixture
  - 验收：`https://alarm.jorinedu.top/health` 可访问；从目标网络（手机 4G/Wi-Fi）能拉到 JSON；记录延迟

- [ ] **M1-12 KV 一致性验证**
  - 发布后立即连续读取，观察边缘节点旧版本窗口
  - 确认 app 侧 ETag + 下次同步可收敛
  - 验收：记录实测结果，不把「发布即所有设备可见」写进产品承诺

---

## M2 多年度领域模型与排班 UI（2.5–3 天）

- [ ] **M2-01 数据模型**
  - `app/src/main/java/top/jorinedu/alarmclock/core/model/`
  - `ShiftKind`、`ShiftTemplate`、`ScheduleSnapshot`、`MonthSchedule`、`ShiftBlock`、`PlannedAlarm`、`AlarmSourceRef`、`AlarmPayload`、`ScheduledOccurrence`、`AlarmStatus`、`IntervalAlarm`、`AlarmCapability`、`CoverageGap`、`GapKind`（无 `STUDY`）
  - `ScheduledOccurrence` 含 `occurrenceId`、`registrationId`、完整 `payload`、`sources`、`serviceHeartbeatAt`；`ScheduleSnapshot` 含 `coverage`；`shiftTemplates` 用 `Map<String, ShiftTemplate>` 原始键
  - `CoverageGap` 含 `kind`（YEAR_MISSING / MONTH_MISSING / TEAM_DATA_MISSING / DATA_INVALID），不能折叠为单一类型
  - 2026-12 也使用标准 `ScheduleSnapshot`（`months` 仅 12 月、`coverage.complete=false`）
  - `ShiftBlock` 使用 `startDate` / `endDate` / `sourceDates`，不再用单个 `sourceDate`
  - kotlinx.serialization，`ignoreUnknownKeys = true`
  - 验收：能反序列化 M1 产出的 JSON；未知模板键可忽略；未知代码测试抛错

- [ ] **M2-02 多年度仓库**
  - `data/schedule/ScheduleRepository.kt`
  - `Map<Int, ScheduleSnapshot>` + 每年 meta/ETag
  - 按年度原子落盘；某年失败不影响其他年度
  - 跨年查询：给定日期范围返回连续序列；缺口按 `GapKind` 分类返回（缺年度/缺月份/缺班组/数据非法）
  - 2026-12 标准快照（`coverage.complete=false`、`months=[12]`）可加载；缺失 1–11 月为 `MONTH_MISSING`
  - 验收：同时加载 2026-12/2027；缺 2028 时 2027 正常；四种缺口分类各有测试

- [ ] **M2-03 班次块构建器**
  - `domain/schedule/ShiftBlockBuilder.kt`
  - 规则见架构文档 3.4 / 6.2
  - 关键：`中 D + 夜 D+1` 只生成一个 NIGHT 块，起点 D 22:00；闹钟生成只依据 NIGHT 块开始日 D（`中` 的日期），绝不为 `夜` 日期本身设闹钟
  - 处理年初/年末边界、跨月/跨年；年界孤立 `夜` 仅在**前一年度快照缺失**时反推前一日 `中`
  - **区分缺数据与数据矛盾**：年初 `夜` 且上一年数据明确不是 `中`、或年中 `夜` 前一日不是 `中` → 标记 `DATA_INVALID`，不自动生成正常夜班闹钟
  - 未知代码不得当 REST；抛出可识别错误
  - 验收：单元测试覆盖 5 个班组 × 12 个月无异常，另含边界推断与矛盾数据用例

- [ ] **M2-04 班次块测试**
  - `app/src/test/.../ShiftBlockBuilderTest.kt`
  - 用例：
    - 1班 01-02 中 + 01-03 夜 → 01-02 22:00–01-03 08:00，startDate=01-02，endDate=01-03
    - 4班 01-01 夜 → 2026-12-31 22:00–2027-01-01 08:00
    - 4班 2026-12-31 中 + 2027-01-01 夜（使用 `data/2026-12.json`）→ 2026-12-31 中班块，闹钟 2026-12-31 20:45
    - 4班 12-31 中 → 2027-12-31 22:00–2028-01-01 08:00
    - 休/息不生成
    - 常白班 08:00–17:00 默认生成（闹钟 06:45）
    - `学` 不生成闹钟，按 `REST` 处理
    - 年初 `夜` + 上一年快照缺失 → 反推前一日 `中` 并记录 YEAR_MISSING
    - 年初 `夜` + 上一年快照明确不是 `中` → `DATA_INVALID`，不生成推断闹钟
    - 年中 `夜` 前一日不是 `中` → `DATA_INVALID`，不按正常夜班生成
  - 验收：全部通过；断言不会为 `夜` 单独生成一个 22:45 的闹钟

- [ ] **M2-05 计划构建器**
  - `domain/schedule/AlarmPlanBuilder.kt`
  - 统一 30 天窗口（`SCHEDULING_WINDOW_DAYS` 常量）
  - 提前量（默认 75 分钟）；过去时间过滤
  - 同一时刻多来源合并为一个 occurrence，按架构 6.2 规则表确定性生成 `sources`、`primarySource`、合并标签、主来源铃声、任一来源震动、主来源稍后
  - `sources` 排序与 `primarySource` 选择不依赖 List 插入顺序；相同输入必须得到相同 `AlarmPayload`/`registrationId`
  - 计算两层 ID：`occurrenceId`（来源集合 + 触发时间）与 `registrationId`（载荷变化即改变）
  - 自定义每 N 天也生成窗口内全部次数，不再只生成 3 次
  - 跨年窗口从多年度快照取数；缺口按 `GapKind` 分类
  - 验收：给定固定 `Clock`，输出稳定、可断言；改变来源插入顺序结果不变

- [ ] **M2-06 计划测试**
  - `AlarmPlanBuilderTest.kt`
  - 用例：白/中、常开关、`学` 不生成、跨日、窗口边界、提前量 0/75/180（默认 75）、同时刻多来源合并与冲突规则、来源顺序变化结果不变、载荷变化 registrationId 变化、自定义 4 天、2027-12-20 跨年、缺 2028 快照
  - 2026-12 + 2027 跨年：4班 2026-12-31 20:45；5班 2027-01-01 20:45；1班 2027-01-01 06:45；3班 2026-12-31 06:45
  - 2026 标准快照只有 12 月：缺失 1–11 月为 `MONTH_MISSING`，不崩溃；四种 GapKind 各有测试
  - 验收：全部通过

- [ ] **M2-07 本地存储分层**
  - `data/schedule/`：标准 Snapshot + meta
  - `data/plan/`：`state.json`（唯一权威：committedPlan + occurrences + committedTransactionId）、`transaction.json`
  - 不再拆分 `committed.json` / `occurrences.json`
  - `data/alarm/`：`interval.json`
  - `data/settings/`：DataStore（班组、启用类型、提前量、铃声、稍后、时区、同步周期）
  - `data/overrides/`：覆盖
  - 全部 `AtomicFile`；文件损坏可回退并提示
  - 验收：进程重启后数据仍在；单独写坏 `transaction.json` 不影响 `state.json` 与快照；`state.json` 损坏可恢复并提示

- [ ] **M2-08 排班 UI**
  - `ui/schedule/ScheduleScreen.kt`：月历网格、班组选择、图例、今天高亮
  - 夜班块视觉：`中` 和 `夜` 同色/连接；点击显示「夜班（跨日）」及起止日期
  - 常白班 08:00–17:00 标识；`学` 显示为不设闹钟
  - 验收：2027 年 1 月 1班数据与 Excel 一致

- [ ] **M2-09 设置 UI（基础）**
  - 班组、班次开关、提前量、稍后分钟数、时区说明
  - `常` 显示「常白班 08:00–17:00」且默认开启；`学` 不作为可配置班次展示
  - 提前量默认 75 分钟，可按班次分别覆盖
  - 验收：修改后计划重建（此时可先只更新首页，不接 AlarmManager）

- [ ] **M2-10 首页（只读）**
  - 下次闹钟卡片：日期/时间/班次/倒计时
  - 数据版本/最后同步/加载状态/覆盖缺口
  - 验收：夜班显示「1月2日 20:45 · 夜班 22:00–次日08:00」

- [ ] **M2-11 fixture 联调**
  - 将 M1 生成的 JSON 放入 `app/src/test/resources` 和 `app/src/debug/assets`（或通过 adb push）
  - 验收：离线加载并正确显示全年

---

## M3 调度事务与响铃（4–5 天）

> 本阶段是可靠性核心。先完成事务/对账，再做响铃界面，最后跑设备矩阵。

- [ ] **M3-01 AlarmScheduler 接口**
  - `platform/alarm/AlarmScheduler.kt`（接口）+ `AlarmManagerScheduler.kt`
  - `setAlarmClock` + `AlarmClockInfo` + immutable PendingIntent
  - `data` URI 为 `alarmclock://registration/<registrationId>`；`registrationId` 与业务 `occurrenceId` 分离，参数变化即换 ID；`requestCode` 仅辅助
  - 捕获 `SecurityException`，不静默降级
  - 验收：`dumpsys alarm` 能看到 app 的 alarm clock；参数变化生成新 PendingIntent

- [ ] **M3-02 occurrence 存储**
  - `ScheduledOccurrence` 持久化在 `plan/state.json`，含 `occurrenceId`、`registrationId`、`status`、`payloadHash`、完整 `AlarmPayload`、`sources`、`ringingStartedAt`、`serviceHeartbeatAt`、`snoozedUntil`
  - 状态迁移原子写（与 committedPlan 同一 state 文件）；互斥锁只保护短临界区（<100ms）
  - 验收：进程被杀后状态和响铃载荷可恢复；并发的状态迁移不重复通过校验

- [ ] **M3-03 调度事务**
  - `PlanTransactionStore` + `AlarmScheduler.apply()`
  - 流程：读 `state.json` → 生成新计划 → 写事务 PREPARED → 注册新 registrationId（APPLYING）→ VERIFIED → **COMMITTING 原子写 `state.json`（plan+occurrences 同一文件）** → COMMITTED → CLEANING 逐个取消旧 registrationId 并记录结果 → DONE 删除事务
  - **先建新、提交 state、再清理旧**：参数变化用新 `registrationId` 注册新 PendingIntent；state rename 是唯一提交点
  - `RINGING`/`SNOOZED` 保护项不被覆盖、不被取消
  - 幂等重放；启动/同步/响铃后检查未完成事务；每个阶段崩溃按架构 6.5 表恢复
  - 验收：注入第 N 个注册失败，旧闹钟仍可响；**每个状态点杀进程、state rename 前后、逐个取消失败后均能恢复**；参数变化且后续注册失败时旧 PendingIntent 仍可响

- [ ] **M3-04 SchedulerReconciler**
  - 比较 `state.json` 中「应有 occurrences」与「已注册记录/PendingIntent/健康状态」
  - 缺失补注册、多余取消、异常标记；补做未完成的旧 registrationId 清理
  - 触发：启动、重启解锁、权限恢复、同步、设置变化、响铃结束、每日维护
  - 验收：手动删除/PendingIntent 丢失后可恢复并提示；未完成 CLEANING 的事务可继续清理

- [ ] **M3-05 AlarmReceiver**
  - `onReceive()` 只解析身份字段并 `goAsync()`；后台专用执行器处理，主线程不做 IO/不等锁
  - 硬时间预算 8 秒（等锁 ≤1s、读取校验 ≤2s、持久化 ≤1s、其余留给启动 FGS）；`PendingResult.finish()` 在 finally
  - 逐 occurrence 校验 `plan/state.json`：`occurrenceId`、`registrationId`、`payloadHash`、`EXTRA_TRIGGER_AT`、状态、±15 分钟偏差
  - 互斥锁只保护短临界区（<100ms）；同步/调度不得持锁做网络/复制/长注册；锁超时不无限阻塞
  - 完整响铃参数从持久化 `AlarmPayload` 读取；不因全局 generation 不匹配丢弃闹钟
  - 通过后原子写 `RINGING` + `ringingStartedAt` 再启动 FGS；FGS 启动失败恢复状态或标 MISSED + 提示
  - `RingRecovery`：处理「RINGING 已写但 FGS 未启动」（进程被杀）：15 分钟内尝试重启 FGS 一次，否则标 MISSED + 提示；不依赖 `onDestroy()`
  - Service `onStartCommand` 再次校验 registrationId/状态，不匹配立即 `stopSelf()` 不播放
  - 陈旧/重复/已取消：忽略并触发对账；超过 15 分钟标记 MISSED
  - 验收：`adb shell am broadcast` 可拉起 Service；重复投递只响一次；**故障注入：校验中杀进程、RINGING 写入后服务启动前杀进程、锁竞争、FGS 启动失败、服务未能进前台**（与 M5-06 共用用例）

- [ ] **M3-06 AlarmService + AlarmAudioPlayer**
  - 立即 `startForeground(id, notification, FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)`（API 29+ 统一）；Manifest 声明 `mediaPlayback` 与 `FOREGROUND_SERVICE_MEDIA_PLAYBACK`；ROM（HyperOS）拒绝后台 `startForeground` 时仍单独发全屏闹钟通知，由 `AlarmActivity` 触发 `ACTION_PROMOTE` 在前台合法提升服务；`stopRinging()` 始终取消通知
  - `onStartCommand` 再校验 state，不匹配立即 stopSelf；响铃期间更新 `serviceHeartbeatAt`
  - 高优先级 channel + fullScreenIntent + 关闭/稍后 action
  - `USAGE_ALARM` 音频、震动
  - WakeLock：只在音频播放期间持有，覆盖实际播放时段；音频最长 10 分钟，需要时仅在播放期间续期；关闭/稍后/结束/onDestroy/异常退出都释放并记录日志
  - 音频独立组件，Activity 生命周期不影响播放
  - 捕获 `ForegroundServiceStartNotAllowedException`，失败标记 MISSED 并通知
  - 验收：API 30/33 与 API 34+ 两条路径分别通过；锁屏也能响；切换应用/熄屏音频继续；WakeLock 无泄漏且与 10 分钟上限一致

- [ ] **M3-07 AlarmActivity**
  - `setShowWhenLocked` / `setTurnScreenOn`（禁止调用 `requestDismissKeyguard`，安全锁屏上会弹出解锁凭证界面遮挡响铃页）
  - 关闭/稍后；大按钮；无响应超时
  - 验收：锁屏全屏显示；关闭后停止响铃

- [ ] **M3-08 响铃状态恢复**
  - `RINGING` 进程被杀：15 分钟内恢复界面；超时标记 `MISSED`
  - 重启：`RINGING` → `MISSED`；过期 `SNOOZED` → `MISSED`，未过期重新注册
  - 稍后提醒复用同一 occurrence，更新 `snoozedUntil`，每次生成新 `registrationId` 和新 PendingIntent；不新建 occurrence ID
  - `RINGING`/`SNOOZED` 不被同步/重排取消，等用户处理
  - 同一 occurrence 不允许重复响铃
  - 验收：杀进程/重启/连续稍后后状态正确，不重复播放

- [ ] **M3-09 重建 Receiver**
  - `BootReceiver`、`TimeChangeReceiver`、`PackageReceiver`
  - 对应架构文档 6.8 重建矩阵
  - `BOOT_COMPLETED` 后首次解锁重建；`ACTION_USER_UNLOCKED` 再次对账
  - 验收：重启/改时间/升级后 `dumpsys alarm` 自动恢复

- [ ] **M3-10 权限能力管理**
  - Manifest（Play 兼容，不做国内商店 flavor）：`SCHEDULE_EXACT_ALARM(maxSdk=32)`、`USE_EXACT_ALARM`、`RECEIVE_BOOT_COMPLETED`、`WAKE_LOCK`、`VIBRATE`、`POST_NOTIFICATIONS`、`USE_FULL_SCREEN_INTENT`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`
  - 不上国内商店，不接 MiPush/国内厂商推送
  - `AlarmCapability`：精确闹钟、通知、全屏、FGS 分开检查
  - `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` 只当授予广播：收到后重新检查权限再重建；不依赖它发现撤销
  - 每次回到前台、每次注册前重新检查权限并捕获 `SecurityException`；API 31–32 撤销后显示阻断提示；API 33+ `USE_EXACT_ALARM` 自动授予且用户不可撤销
  - 验收：API 30 + API 33（HyperOS）真机通过；API 34+ 缺口明确记录

- [ ] **M3-11 权限引导 UI**
  - 精确闹钟特殊访问；通知运行时权限；全屏通知设置；FGS 说明
  - 检查闹钟音量是否为 0、是否处于 DND 阻断，提供跳转说明
  - 拒绝后的降级提示，不静默失败
  - 验收：拒绝 → 首页警告；授予 → 自动重建；音量/DND 异常有提示

- [ ] **M3-12 健康度与缺口**
  - `AlarmHealth` 两层判断：计划完整性（按排班/设置计算应有 occurrence）+ 注册完整性（应有 vs 已注册记录）
  - 不以固定数量为唯一标准；连续休息/只开少量班次时不误报；3 天无班次但表中有班次才警告
  - 首页健康卡片；排班缺口按 `GapKind` 分类展示（缺年度/缺月份/缺班组/数据非法），缺下一年不误判为休息
  - 验收：删除全部调度后能提示并重建；休息日不误报；缺 2028 显示 YEAR_MISSING；2026 缺 1–11 月显示 MONTH_MISSING 且不误报

- [ ] **M3-13 设备验证（基础）**
  - 设 2 分钟后闹钟：亮屏/锁屏/后台/被杀（非 force-stop）
  - Doze：`dumpsys deviceidle force-idle`
  - 飞行模式
  - 重启
  - 验收：全部响铃；无 ANR/崩溃；结果记录

- [ ] **M3-14 小米 OEM 引导**
  - `platform/permissions/OemSettings.kt`
  - 自启动、省电无限制、锁定后台、后台弹出界面、锁屏显示
  - 已知 Intent + try/catch 兜底 + 图文步骤
  - 验收：Redmi Note 8 与 Xiaomi 12X（HyperOS）上都能跳到对应页面；找不到时跳应用详情

- [ ] **M3-15 错过/陈旧处理**
  - 启动时检测计划时间已过但未响；提示并重建
  - force-stop 后的恢复提示
  - 响铃被系统中断的提示
  - 验收：force-stop 再打开 → 首页提示 + 重建

---

## M4 多年度同步与更新（2–2.5 天）

- [ ] **M4-01 同步客户端（按年度）**
  - `data/schedule/ScheduleApi.kt`
  - GET latest?year=Y；`If-None-Match`；200/304/404/错误处理
  - 每年独立 ETag；超时、重试、User-Agent；默认公开读取，不强制 `X-App-Key`
  - 验收：本地 Worker 联调 200/304/404

- [ ] **M4-02 同步仓库**
  - `meta-Y.json`：version/etag/lastSync/lastError
  - 校验 → 临时文件 → rename → 更新 meta
  - 未知代码拒绝整个年度快照；保留旧版本
  - 验收：断网/损坏 JSON/未知代码不破坏旧快照

- [ ] **M4-03 WorkManager**
  - `platform/sync/ScheduleSyncWorker.kt`
  - 周期 **12 小时**（用户可选 12/24）+ 启动一次性 + 手动刷新
  - 约束网络；退避；唯一工作名；同一时间只允许一个同步
  - 前台检查：距上次成功 > 6 小时才同步
  - 验收：`adb shell dumpsys jobscheduler` 可见；重启后仍注册

- [ ] **M4-04 多年度同步编排**
  - 计算窗口覆盖年度；同步当前年 + 下一年
  - 404 下一年：显示缺口，保留当前年闹钟
  - 新年份发布后自动补齐
  - 验收：2027-12-20 场景；缺 2028 时 2027 闹钟不丢

- [ ] **M4-05 应用更新与重排**
  - diff 旧/新快照 → 走调度事务（先建新后删旧）
  - 304 不解析、不重建
  - 通过调度事务原子更新 `plan/state.json`；重建首页
  - 验收：只改一个班次 → 只重排对应闹钟；304 无副作用

- [ ] **M4-06 同步与响铃并发**
  - 响铃期间落盘新快照但不立即替换当前 occurrence
  - 关闭/稍后后再应用
  - 同步与调度串行化
  - 验收：同步恰逢响铃不取消、不漏响

- [ ] **M4-07 本地更新通知**
  - 低优先级 channel「排班更新」
  - 文案：新增/修改/取消数量 + 下次闹钟
  - 验收：后台同步后出现通知，不响铃

- [ ] **M4-08 同步状态 UI**
  - 版本、最后同步、错误、离线、缺下一年、覆盖缺口
  - 手动刷新/重试
  - 验收：飞行模式显示离线；恢复后自动更新

- [ ] **M4-09 设置项**
  - 服务器地址（默认生产）、可选 app key（默认关闭）、自动同步开关、同步周期 12/24
  - 导出/导入 JSON（调试/离线应急）
  - 验收：改 baseUrl 后同步指向新地址

- [ ] **M4-10 端到端联调**
  - 本地 `wrangler dev` → 上传样板 → app 同步 → 排班/闹钟更新
  - 上传修改版 → 预览 diff → 发布 → app 收到更新
  - 预览后再次发布造成 baseRevision 冲突 → 409 → 重新预览
  - 回滚 → app 同步回旧版
  - 验收：全流程无手工干预（除管理员发布）

- [ ] **M4-11 安全/限制**
  - 5 MB 限制、MIME/扩展名、admin 鉴权、错误不回显敏感信息
  - app 端不日志输出完整排班表
  - 验收：未授权上传 401/403

- [ ] **M4-12 每日维护 Worker**
  - `platform/sync/ScheduleMaintenanceWorker.kt`
  - 24 小时周期，无网络约束，唯一工作名 `schedule-maintenance`
  - 用本地快照补 30 天窗口、健康检查、重放未完成事务、运行 Reconciler
  - 失败不取消现有闹钟；记录 `lastMaintenanceAt`
  - 验收：断网、多天不打开 app 后，未来闹钟数量仍足够；不足时提示

---

## M5 自定义循环、完善与验收（2.5–3 天）

- [ ] **M5-01 自定义每 N 天**
  - `domain/schedule/IntervalCalculator.kt` + UI + 调度
  - 锚点日期、间隔、时间；统一 30 天窗口
  - 验收：每 4 天 06:30 的接下来 5 次日期正确；窗口内全部注册

- [ ] **M5-02 手动覆盖**
  - 请假/换班：`overrides.json`
  - 表更新冲突策略：代码变了则失效并提示；代码没变保留
  - 验收：覆盖后计划正确；同步后不丢

- [ ] **M5-03 首页/排班完善**
  - 下次闹钟、健康卡片、警告卡片、空状态、错误文案
  - 跨日夜班说明、常白班 08:00–17:00 标识、`学` 不设闹钟说明、缺口日期
  - 验收：产品走查通过

- [ ] **M5-04 响铃体验**
  - 大按钮、深色、TalkBack、音量键稍后（可选）、数学题（可选）
  - 验收：锁屏/半睡状态可操作

- [ ] **M5-05 权限/电池状态页**
  - 汇总精确闹钟、通知、全屏、电池、小米设置
  - 一键跳转；状态实时刷新
  - 验收：每项都能到达设置页

- [ ] **M5-06 测试完善**
  - 单元测试覆盖班次块/计划/循环/事务/序列化/迁移、`Map<String, ShiftTemplate>` 未知模板键、`AlarmPayload` 恢复、`GapKind` 分类
  - Robolectric：Receiver/Worker/权限分支、`goAsync` 超时预算、FGS 启动失败补偿、Service 二次校验
  - **调度事务故障注入**：每个事务状态点杀进程、COMMITTING rename 前后杀进程、逐个取消失败后重试、state/transaction 损坏、state 旧版但新注册已存在
  - **Receiver 故障注入**：校验中杀进程、RINGING 写入后 FGS 启动前杀进程（RingRecovery）、锁竞争超 1 秒、FGS 启动抛异常、服务未能进入前台导致状态卡住
  - **权限撤销**：API 31–32 撤销后提示；恢复后重建；不依赖撤销广播
  - **跨来源同一时刻合并**：优先级固定、来源顺序变化结果不变、震动任一开启、主来源铃声/稍后、来源删除/改时间重排、关闭不删除其他来源
  - **排班异常**：年中 `夜` 前一日非 `中` → DATA_INVALID；年初缺失 vs 年初矛盾分别处理
  - **同步恰逢响铃**、**未来年度缺失**、**WorkManager 延迟数天**
  - 验收：`./gradlew test` 全绿；关键场景有测试

- [ ] **M5-07 真机权限矩阵验证**
  - Xiaomi 12X（Android 13 / HyperOS / API 33）：`POST_NOTIFICATIONS`、`USE_EXACT_ALARM`、自启动/省电/后台弹出/锁屏
  - Redmi Note 8（API 30）：精确闹钟权限、`BOOT_COMPLETED`、Doze
  - API 34 / 36（真机或云真机，待补）：`USE_FULL_SCREEN_INTENT` 可关闭降级（系统只显示通知）、`mediaPlayback` FGS 合法启动/结束
  - 验收：已具备设备全部通过；API 34+ 缺口明确记录，不写成已通过

- [ ] **M5-08 发布构建**
  - release signing（参考 `~/.alarmclock/release.properties`）
  - R8 + 资源压缩；debug 也用 release 签名便于覆盖安装
  - 统一 Play 兼容 Manifest（无国内商店 flavor）
  - 验收：`assembleRelease` 通过，APK 可安装

- [ ] **M5-09 用户文档**
  - 安装、选班组、权限设置、小米设置、常见问题
  - 明确可靠性边界（force-stop、关机、权限撤销）
  - 验收：非开发同事能按文档完成配置

- [ ] **M5-10 可靠性验收报告**
  - 汇总设备矩阵、权限矩阵、故障恢复结果、已知限制
  - **纳入 M5-11 的电池/后台资源测试结果**
  - 不把「编码完成」写成「可靠性验收完成」
  - 验收：报告可交给企业/产品评审

- [ ] **M5-11 电池与后台资源测试**
  - 安装前记录设备待机基线（Redmi Note 8、Xiaomi 12X 各一台）
  - 测试前执行 `adb shell dumpsys batterystats --reset`
  - 安装 App，配置真实班组，建立完整 30 天闹钟
  - 锁屏待机 24 小时，再做一次 72 小时测试；两组尽量保持相同电量区间、网络状态、屏幕状态、待机时长；期间不主动打开 App、不改其他系统设置
  - 记录实际闹钟触发次数、电池消耗、CPU 唤醒、WakeLock 持有时间、后台任务执行次数
  - 用 `adb shell dumpsys batterystats` 与 Battery Historian 分析，对比未安装 App 的基线
  - 区分应用自身耗电、系统唤醒/CPU、音频播放期间耗电；不要只看电量百分比
  - 在报告中记录两台设备的结果；异常耗电要定位到具体来源
  - 验收：有基线/实测对比数据，测试条件可复现，不能只写主观判断

---

## M6 可选：真推送与分发（2–3 天）

- [ ] **M6-01 推送抽象**
  - `platform/push/PushProvider.kt`；v1 Noop 实现
  - 推送只触发同步，不携带表内容
  - 验收：接口可插拔

- [ ] **M6-02 FCM（唯一推送方案）**
  - 不上国内商店，不接 MiPush/国内厂商 SDK
  - Worker 用 service account 调 FCM HTTP v1；app 接 Firebase SDK
  - 无 GMS 设备降级为轮询，推送不作为唯一更新信号
  - 验收：发布新版本 → 有 GMS 设备收到 → 触发同步；无 GMS 设备仍能轮询同步

- [ ] **M6-03 设备注册**
  - `POST /api/v1/devices`；KV 存储；失效清理
  - 验收：多设备可收到；重复注册去重

- [ ] **M6-04 管理端通知**
  - 发布后自动通知 + 手动测试按钮
  - 验收：admin 页面可触发

- [ ] **M6-05 版本检查/下载页（可选）**
  - `GET /api/v1/app/latest`；R2 托管 APK
  - 验收：旧版本提示升级

- [ ] **M6-06 商店/合规**
  - 未来 Google Play 政策（USE_EXACT_ALARM、全屏、电池）与商店说明；无国内商店资料
  - 隐私政策、权限说明
  - 验收：审核材料齐全

---

## 验收清单（整体）

- [ ] 2027 年 5 个班组 × 365 天全部能生成正确班次块
- [ ] `中 D + 夜 D+1` 只生成一个夜班块；闹钟只由 `中` 生成，在 D 22:00 前；`夜` 不单独设闹钟；`startDate`/`endDate` 正确
- [ ] `学` 不生成任何闹钟；`常` 默认开启，时间 08:00–17:00；默认提前量 75 分钟且用户可覆盖
- [ ] 1 月 1 日 4班对应的 2026-12-31 `中` 闹钟在 20:45（2027-01-01 的 `夜` 不单独设闹钟）
- [ ] 2026-12 为标准 `ScheduleSnapshot`（`coverage.complete=false`）；155 格校验通过；2026-12-31 4班 20:45、2027-01-01 5班 20:45、2027-01-01 1班 06:45 边界用例通过；缺口按 4 类 `GapKind` 区分
- [ ] 30 天滚动窗口；每日维护按 6.7 两层判断，不误报休息日；9.6 无固定数量阈值残留
- [ ] 调度事务含 COMMITTING：`plan/state.json` 同时原子提交计划与 occurrences；每个状态点崩溃可恢复；先建新、提交 state、再清理旧
- [ ] Receiver `goAsync` 8 秒预算、锁上限 1 秒；`EXTRA_TRIGGER_AT`/`AlarmPayload` 完整；RINGING 写入后服务未启动可由 RingRecovery 恢复；FGS 失败不卡 RINGING
- [ ] 同一时刻多来源规则确定性：主来源固定优先级、铃声取主来源、震动任一开启、稍后取主来源、关闭不删除其他来源；来源顺序变化结果不变
- [ ] 排班异常区分：年初缺数据可推断；年初/年中数据矛盾标 DATA_INVALID 不自动生成
- [ ] 每个 occurrence 独立状态；全局 generation 不匹配不会丢弃有效闹钟
- [ ] 响铃 FGS：API 29–33 已验证（统一 `mediaPlayback` + HyperOS 全屏通知/`ACTION_PROMOTE` 兜底）；API 34+ 真机仍待补测
- [ ] SchedulerReconciler 在启动/重启/权限恢复/响铃后能修复
- [ ] 锁屏/后台/Doze/飞行模式/重启后均能响
- [ ] 精确闹钟权限撤销有阻断提示（不依赖撤销广播）；恢复后自动重建
- [ ] force-stop 后打开 app 能提示并重建
- [ ] 响铃进程被杀后状态可恢复，不重复响/不静默漏
- [ ] 多年度快照：窗口跨年正常；缺 2028 不丢 2027 闹钟
- [ ] 上传新表 → 预览 diff → 发布 → app 同步 → 只重排变化项
- [ ] merge 基线冲突返回 409；预览失败不覆盖旧版本；可回滚；单管理员/单发布流程，重复提交不重复递增 revision
- [ ] 未知班次代码服务端拒绝、客户端拒绝应用
- [ ] 自定义每 4 天闹钟正确，且统一 30 天窗口
- [ ] 同步周期默认 12 小时；304 不重建；响铃期间同步不打断
- [ ] 小米自启动/省电/后台弹出引导可用
- [ ] API 30 / API 33（HyperOS）权限矩阵通过；API 34+ 缺口已记录（需新设备）
- [ ] release 构建可安装；单元测试全绿；可靠性报告完成（含 M5-11 电池基线对比）

---

## 依赖与关键路径

```text
M0 骨架 + 精确闹钟 Spike
  └─> M1 服务端解析
        └─> M2 多年度模型/排班 UI
              └─> M3 调度事务/响铃
                    └─> M4 同步/更新
                          └─> M5 自定义/完善/验收
                                └─> M6 推送/分发（可选）
```

- **关键路径**：M0 Spike → M1 解析器 → M2 班次块/多年度 → M3 调度事务/响铃 → M4 同步。
- **最大不确定性**：API 34+ 设备缺口（`mediaPlayback` FGS、全屏降级）、锁屏/Doze/重启真机验证、年界孤立 `夜` 企业确认、未来 Google Play 审核。
- 建议先做 M0-05 + M1 + M2-03/04，把「表 → 班次块 → 下次闹钟时间」和「系统链路」都跑通，再投入完整响铃和同步。
