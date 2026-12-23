# AlarmClock 架构设计

| 项 | 值 |
| --- | --- |
| 版本 | 0.2.6（实现修订） |
| 日期 | 2026-12-15 |
| 状态 | 已实现；Redmi Note 8（API 30）与 Xiaomi 12X（API 33 / HyperOS）核心链路已验证；12X 安全锁屏/息屏响铃已验证；Doze/重启/API 34+ 待验证 |
| 关联文档 | [排班数据格式](SCHEDULE_FORMAT.md) · [任务拆分](TASKS.md) · [验证记录](SPIKE.md) |
| 目标平台 | Android 10+（minSdk 29），targetSdk 36 |
| 服务端 | Cloudflare Workers + KV + R2 |

### 0.2 修订记录

本版逐条落实 `01.md` 的 P0/P1 评审意见：

| 评审项 | 修订位置 |
| --- | --- |
| 去掉「全局 generation 不匹配即丢弃闹钟」 | 2 (D11)、6.4、7.1 |
| occurrence 独立状态 + 调度事务恢复 | 5、6.4、6.5、11 |
| 30 天窗口健康度兜底 | 6.2、6.7 |
| 首次开机 / 首次解锁处理 | 6.8 |
| 精确闹钟权限按版本与分发渠道设计 | 10.1、10.2 |
| WakeLock 按音频生命周期持有 | 7.2 |
| 同步周期 6h → 12～24h | 9.1 |
| showIntent 共用 + 稳定 URI 标识 | 6.3 |
| 响铃状态持久化与异常恢复 | 5、7.5 |
| 多年度排班快照 | 5、6.1、9.2 |
| `常` 白班身份确认、`学` 不设闹钟 | 3.4、5、SCHEDULE_FORMAT |
| ShiftBlock 的 startDate/endDate 统一 | 5、6.2 |
| 未知班次代码拒绝而非当休息 | 3.6、SCHEDULE_FORMAT 第 6 节 |
| 调度崩溃恢复状态机 + Reconciler | 6.4、6.5、6.6 |
| 服务端第一版简化、merge 基线明确 | 8 |
| 自定义循环闹钟统一 30 天窗口 | 6.2、6.9 |
| 推荐调度策略（精确闹钟/维护/同步分层） | 4、9.1、9.6 |
| 组件复用，不随闹钟数量增长 | 6.11 |
| 不申请电池优化白名单 | 10.6 |
| 本地存储职责分离（JSON/DataStore/事务日志） | 11 |
| 先做精确闹钟 Spike | 13.4、TASKS M0 |
| 任务顺序与工期口径调整 | 14、TASKS |
| 可靠性不作绝对承诺 | 1.4、10.6 |

### 0.2.1 业务口径确认（2026-12-15）

| 项 | 确认结果 | 对设计的影响 |
| --- | --- | --- |
| `常` | 就是常白班，**08:00–17:00（已确认）** | `REGULAR` 默认开启；闹钟 06:45（08:00 − 75 分钟） |
| 默认提前量 | **75 分钟，用户可覆盖** | 白/中/常默认提前 75 分钟；`学` 不设闹钟 |
| `学` | 时间无法确定，**不予考虑** | 从闹钟生成中移除；`学` 仍是已知代码，按 `REST` 处理，不设闹钟、不作为可配置班次展示 |
| `中` + `夜` | 事实上是同一个连续班次；**只需要考虑中班，夜不用考虑** | 闹钟只由 `中`（D 日）生成，D 22:00 − lead；`夜` 不独立设闹钟；仅年界处用孤立 `夜` 反推缺失的 `中` 以补闹钟 |
| 分发 | APK 文件直接分发；未来上 Google Play；**不上国内商店** | 采用 Play 兼容权限方案；不接国内商店推送；推送若做只考虑 FCM |
| 测试机 | 已有 Redmi Note 8（Android 11 / API 30）+ Xiaomi 12X（Android 13 / HyperOS / API 33） | 可覆盖 API 30 与 API 33 权限/通知/OEM；API 34+ 全屏/FGS 类型仍是缺口 |
| 首次解锁前恢复 | 接受第一阶段承诺：**不保证首次解锁前恢复闹钟** | Direct Boot 保持 P2，不进入第一版 |
| Cloudflare | 账号已有、自有域名已有（`alarm.jorinedu.top`）、`wrangler` OAuth 已登录并验证权限；MCP 为 `cloudflare-docs` 文档检索 | 部署用 `wrangler` CLI + 自定义域名，不依赖 workers.dev；KV/R2 通过 CLI 创建/绑定，详见 8.9 |
| 数据留存 | 不要求境内留存 | 取消境内云备选要求；`baseUrl` 仍可配置，便于替换部署 |

### 0.2.2 口径定稿（2026-12-15）

- `常` 白班时间确认：**08:00–17:00**，`REGULAR` 默认开启。
- 默认提前量确认：**75 分钟**，白/中/常统一；用户可在设置中覆盖，各班次可分别配置。
- 示例闹钟时间随之更新：白班 06:45、中班/连续夜班 20:45、常白班 06:45。

### 0.2.3 设计修订（2026-12-15，依据新版 01.md）

| 评审项 | 修订位置 |
| --- | --- |
| FGS 类型改为 `systemExempted` | 7.2、10.1、10.3、13.3 |
| `occurrenceId` 与 `registrationId` 分离 | 5、6.3、6.4、7.1、7.5 |
| Receiver 补全 `EXTRA_TRIGGER_AT` + `AlarmPayload` | 5、6.3、7.1 |
| Receiver 用 `goAsync` 异步处理 + 启动失败补偿 | 7.1 |
| 同一时刻多来源合并模型 | 5、6.2 |
| `AlarmHealth` 改为两层比较 | 6.7 |
| `Map<String, ShiftTemplate>` 兼容未知模板键 | 5、SCHEDULE_FORMAT |
| 精确闹钟权限撤销描述修正 | 6.8、10.2 |
| WakeLock 时长与音频播放对齐 | 7.2 |
| 服务端写入顺序 | 8.3 |
| 公开读取接口不强制 App Key | 8.2、8.6 |
| 电池专项验收 + 任务调整 | 13.4、14、TASKS |

### 0.2.4 2026-12 补充数据（2026-12-15）

来源：`AlarmClock/1797314401860.jpg`，已逐格转录为：

- `AlarmClock/data/2026-12.json`（机器可读）

要点：

- 该图片是 **2026 年 12 月**排班，不是 2027 年 12 月；与 2027 年 Excel 的 2027-01-01 4班 `夜` 完全衔接（2026-12-31 4班为 `中`）。
- 12 月统计：白 31、中 31、夜 31、休 31、息 18、常 8、学 5，共 155 格；每日 1 白、1 中、1 夜。
- 跨年边界示例：
  - 4班 2026-12-31 `中` → 闹钟 **2026-12-31 20:45**；2027-01-01 `夜` 不单独设闹钟。
  - 5班 2027-01-01 `中` → 闹钟 **2027-01-01 20:45**。
  - 1班 2027-01-01 `白` → 闹钟 **2027-01-01 06:45**。
- 2026 年度快照仍使用标准 `ScheduleSnapshot` schema（`months` 只包含 12 月，并带 `coverage` 字段）；缺失的 1–11 月按缺口分类处理，不影响 30 天窗口内已有数据。详见 SCHEDULE_FORMAT 2.7。
- 6.10 的跨年规则更新：有 2026-12 快照时直接由 12-31 4班 `中` 生成闹钟；仅在缺少前一年度快照时才使用「孤立 `夜` 反推前一日 `中`」的兜底。

### 0.2.5 评审修订（2026-12-15，依据新版 01.md）

| 评审项 | 修订位置 |
| --- | --- |
| Receiver 异步处理与 FGS 启动时间窗 | 7.1、TASKS M3-05/M5-06 |
| 调度事务提交阶段与崩溃恢复 | 6.4、6.5、11、TASKS M3-03 |
| 多来源同刻冲突确定性规则 | 6.2、TASKS M2-05/M5-06 |
| 2026 部分快照统一为标准 `ScheduleSnapshot` + 缺口分类 | 5、6.2、7、SCHEDULE_FORMAT 2.6/2.7、data/2026-12.json |
| 9.6 旧版 AlarmHealth 描述清理 | 9.6 |
| API 34 前后 FGS 调用区分 | 7.2、10.3、TASKS M0-05/M3-06 |
| 年界缺数据 vs 表内矛盾区分 | 3.4、TASKS M2-03/M2-04 |
| KV 并发边界、单发布者约束 | 8.3、8.4、SCHEDULE_FORMAT 5.4 |
| 电池测试对照条件细化 | 13.6、TASKS M5-11 |

### 0.2.6 实现修订（2026-12-15，真机验证后）

| 实现发现 / 修订 | 修订位置 |
| --- | --- |
| 响铃 FGS 类型统一为 `mediaPlayback`（`FOREGROUND_SERVICE_MEDIA_PLAYBACK`），移除 `systemExempted`：服务前台工作为播放闹钟音频；API 33 HyperOS 拒绝后台 `startForeground` 属 ROM 后台限制，与类型无关 | 7.2、10.1、10.3、13.3、15.1 |
| HyperOS 兜底：`startForeground` 被拒后仍单独发高优先级全屏闹钟通知 → 系统拉起 `AlarmActivity` → `ACTION_PROMOTE` 让服务在前台合法进入前台；`stopRinging()` 始终取消通知 | 7.2、TASKS M3-06 |
| UI 改版：淡蓝品牌色、新自适应矢量图标（双铃/双支脚与表盘相连）、单色通知图标、CRAP 整理；普通 UI 移除开发测试信息（debug 构建保留 adb 测试入口） | TASKS M5、SPIKE |

---

## 1. 背景与目标

### 1.1 背景

- 系统闹钟只支持按星期重复，不支持「每 4 天同一时间」这类自定义周期。
- 企业排班表以 Excel 形式下发，内容为 12 个月 × 5 个班组的倒班计划，且会不定时修订。
- 员工需要在自己的白班、中班（连续夜班）、常白班之前被叫醒，而不是每天固定时间。
- 倒班人员手机以国产 Android 为主，GMS 不一定可用；系统省电策略激进。

### 1.2 目标

1. **准时响铃**：到点必须响，不依赖网络、不依赖 app 进程常驻。
2. **按表自动配置**：选择班组后，自动把排班表转换成闹钟计划；表更新后自动重排。
3. **自定义循环**：保留「每 N 天同一时间」的通用闹钟能力。
4. **离线可用**：最近一次同步的排班表保存在本地；断网、飞行模式不影响响铃。
5. **可运维**：排班表上传有校验、预览、版本、回滚；格式错误不能覆盖线上版本。
6. **可解释**：用户能看懂「这个闹钟对应哪一天、哪个班次」，尤其是跨日夜班。
7. **可恢复**：调度、同步、响铃任一环节中断后，下次启动能识别并修复，不静默丢失。

### 1.3 非目标

- 不做服务端闹钟触发（服务器推送不作为响铃触发源）。
- 不做社交、打卡、工时统计、工资计算。
- 不替代企业排班系统，只消费其导出的 Excel/JSON。
- 第一版不做多用户账号体系、组织架构、权限管理。
- 第一版不接 FCM/MiPush，不做设备 token 管理；未来若做推送只考虑 FCM。
- 不为 `学` 设闹钟（业务确认不予考虑）。
- 不上国内应用商店，不做国内厂商推送 SDK 适配。

### 1.4 可靠性承诺（产品口径）

不承诺「绝对不漏响」。对外口径统一为：

> 在设备正常运行、必要权限有效、闹钟已成功注册且系统未人为限制应用的条件下，尽最大可能保证闹钟按预定时间触发；任何无法保证响铃的状态都必须被识别，并向用户明确提示。

无法保证的情况包括：用户强行停止 app、关机、电量耗尽、撤销精确闹钟权限、厂商系统清除调度、用户关闭闹钟音量或系统限制响铃，以及**设备重启后首次解锁前不保证恢复闹钟**（产品已接受第一阶段方案）。详见 6.8、10.4、10.6。

---

## 2. 关键设计决策

| 编号 | 决策 | 理由 |
| --- | --- | --- |
| D1 | 响铃只用 `AlarmManager.setAlarmClock()`，本地精确闹钟 | 系统级调度，进程被杀也能触发；Doze/低电量下会退出低功耗模式投递；不依赖网络 |
| D2 | 推送只用于「排班表有新版本」的唤醒信号，不直接改闹钟 | 推送延迟、离线、force-stop 都不可控；本地校验后再更新 |
| D3 | 第一版更新通知用 WorkManager 12～24 小时同步 + 前台检查 + 本地通知；真推送作为第二版增强，且只考虑 FCM | 排班表更新频率低，轮询足够；不上国内商店，无需国内推送 SDK/账号；GMS 不可用时降级为轮询 |
| D4 | Excel 在服务端解析成规范化 JSON，app 不解析 Excel | 解析逻辑集中、可测试、可版本化；app 只消费稳定 schema；避免引入 POI |
| D5 | 排班表按「日期 + 班组 → 代码」存储，闹钟由「班次块」生成，不按单元格逐个生成 | `中`+`夜` 是同一个跨日夜班，按单元格会定错闹钟 |
| D6 | 所有时间按 `Asia/Shanghai` 计算 | 排班表是工厂当地时间；中国无夏令时；员工出差/改时区不应改变上班时间 |
| D7 | 滚动生成 30 天闹钟窗口 + 健康度兜底 | 兼顾可靠性与 AlarmManager 数量；不把「每日维护成功」当成唯一保障 |
| D8 | 数据量小，第一版用 JSON 文件 + DataStore，不引入 Room/KSP | 避免 AGP 9 内置 Kotlin 下 KSP 版本适配成本；排班快照和闹钟规则都很小 |
| D9 | 单模块 Compose 起步，后续按需拆分 | 降低初期构建复杂度；领域逻辑用包边界隔离 |
| D10 | 服务端接口可替换 | Cloudflare 在国内的访问稳定性需实测；必要时换境内云，app 只改 `baseUrl` |
| D11 | 每个 occurrence 独立校验，**不因全局 generation 不匹配而丢弃有效闹钟** | 批次更新失败时，旧闹钟仍应能响；generation 仅用于诊断 |
| D12 | 调度更新采用「先建新、确认后删旧」的事务日志 + `SchedulerReconciler` 对账 | Android 没有文件和 AlarmManager 的联合事务；崩溃后必须可恢复 |
| D13 | 同时保存多个年度的排班快照 | 30 天窗口会跨年；不能因下一年未发布而丢失当前年度闹钟 |
| D14 | `REGULAR` = 常白班 08:00–17:00，默认开启；提前量同其他班次为 75 分钟。`学` 已确认不设闹钟，永久关闭（领域模型无 `STUDY` 类型） | 时间已确认，按 08:00–17:00 生成闹钟；`学` 不参与闹钟生成 |
| D15 | 未知班次代码是硬错误：服务端拒绝发布，客户端拒绝应用 | 未知代码可能代表新工作班次，当作 `REST` 会漏闹钟 |
| D16 | 不申请电池优化白名单、不做常驻保活 | 精确闹钟本身不需要；保活绕不过 force-stop，还违反商店政策 |
| D17 | 服务端第一版删除设备 token、FCM、MiPush、在线状态；未来推送只考虑 FCM | 不影响准时响铃；不上国内商店，国内推送厂商 SDK 不进入方案 |
| D18 | 闹钟只由 `中` 生成；`夜` 不独立设闹钟，年界孤立 `夜` 仅用于反推缺失的 `中` | 业务确认 `中`+`夜` 是同一连续班次，只需考虑中班 |

---

## 3. 排班表分析（2027 金陵石化四班二倒扩大试点）

源文件：`2027年金陵石化四班二倒扩大试点排班表 (2).xlsx`，工作表 `调整后`，最后修改 2026-12-08。

### 3.1 结构

- 标题行：`2027年金陵石化四班二倒扩大试点排班表`
- 12 个月份块，每块 6 行：
  - 1 行日期表头：`日期`、1–31、节假日名称列（AH–AN）、合计列（AO）
  - 5 行班组：`1班`–`5班`，每行对应一个月的每日班次代码
- 月份标签在 A 列纵向合并（如 `A3:A7 = 1月`）
- 表尾备注行（A75）：班次时间说明
- 右侧 AH–AN 是元旦/春节/清明/五一/端午/中秋/十一的加班工时，不是班次，**排闹钟时忽略**
- 其他合并单元格（如 `AE9:AG13`）是排版产物，解析时不依赖合并信息，只读左上角/显式单元格

### 3.2 数据完整性

对 2027 年（365 天）的校验结果：

| 代码 | 次数 | 含义 |
| --- | ---: | --- |
| 白 | 365 | 白班 08:00–22:00 |
| 中 | 365 | 中班 22:00–24:00（夜班前半段） |
| 夜 | 365 | 夜班 00:00–08:00（夜班后半段） |
| 休 | 362 | 倒班期间大休 |
| 息 | 247 | 轮空休息 |
| 常 | 61 | 常白班 08:00–17:00（默认开启） |
| 学 | 60 | 每月学习（业务确认不设闹钟） |
| 合计 | 1825 | 365 天 × 5 班组，无缺失 |

每天恰好有 1 个 `白`、1 个 `中`、1 个 `夜`，另外 2 个班组为休息/常/学。`学` 恰好每班组每月 1 天；`常` 基本落在周一至周五，且经常由两个班组拆分承担（如 2027-04-19 1班 + 04-20..23 2班）。

### 3.3 关键规则：`中` + `夜` 是一个跨日夜班

表尾备注：

```text
白 8：00-22：00， 中 22：00-24：00， 夜 0：00-8：00，
休 倒班期间大休， 息 轮空休息， 学 每月学习，具体日期可由运行部安排
```

对全年数据做相邻日校验：

- 每个 `中` 的次日都是 `夜`（364 对；只有 12-31 4班的中班没有次日数据）
- 每个 `夜` 的前一日都是 `中`（364 对；只有 01-01 4班的夜班没有前一日数据）

因此：

> **`中`（D 日 22:00–24:00）+ `夜`（D+1 日 00:00–08:00）是同一个连续夜班，实际工作时间 D 日 22:00 – D+1 日 08:00。**

**闹钟必须在 D 日 22:00 之前响，不能按 `夜` 的 00:00 起点去定。** 例如：

| 日期 | 1班代码 | 正确闹钟（提前 75 分钟） | 错误做法 |
| --- | --- | --- | --- |
| 2027-01-02 | 中 | 01-02 20:45 | — |
| 2027-01-03 | 夜 | 不单独设闹钟（属于 01-02 夜班） | 01-03 22:30 响，人在上班 |
| 2027-01-01 | 4班 夜 | 2026-12-31 20:45（年前的中班在表外，按规律推断） | 2027-01-01 22:30 响，迟了 2 小时 |

该解释已由设计评审认可，仍建议企业书面确认（见 15.2）。

### 3.4 班次块模型

app 不直接把单元格代码映射成闹钟，而是先构建「班次块」：

| 块类型 | 由哪些代码构成 | 开始 | 结束 | 默认闹钟 | 默认启用 |
| --- | --- | --- | --- | --- | --- |
| `DAY` 白班 | `白` D | D 08:00 | D 22:00 | D 08:00 − 75 分钟 = 06:45 | 是 |
| `NIGHT` 夜班 | `中` D + `夜` D+1 | D 22:00 | D+1 08:00 | D 22:00 − 75 分钟 = 20:45 | 是 |
| `REGULAR` 常白班 | `常` D | D 08:00 | D 17:00 | D 08:00 − 75 分钟 = 06:45 | 是 |
| `REST` 休息 | `休` / `息` / `学` | — | — | 不设闹钟 | 否 |

`学` 已确认不设闹钟：解析时仍是白名单内的已知代码，领域层按 `REST` 处理，不生成闹钟、不作为可配置班次展示。`STUDY` 从领域模型中移除。

构建规则：

构建规则（0.2.5 修订，区分「缺数据」与「数据矛盾」）：

1. 遇到 `夜` D，且 D-1 是 `中`：识别为同一个 NIGHT 块 `[D-1 22:00, D 08:00)`。
2. 遇到 `中` D 且 D+1 是 `夜`：不重复生成块（由规则 1 生成）。
3. 遇到 `中` D 且 D+1 不是 `夜`：若属于快照末尾（次日数据未发布），生成 NIGHT 块 `[D 22:00, D+1 08:00)`；后续快照到达后再对账。
4. **年初首日 `夜` + 上一年度快照缺失**：按已确认的边界规则反推前一日 `中`，生成 NIGHT 块 `[D-1 22:00, D 08:00)`，并记录 `CoverageGap(YEAR_MISSING)` 提示。2026-12 已提供，此兜底仅用于其他缺前一年度快照的年份。
5. **年初首日 `夜` + 上一年度快照存在且明确前一日不是 `中`**：这是数据矛盾，不是缺数据；标记 `DATA_INVALID`，不静默推断，不生成该异常块的闹钟，提示用户/管理员。
6. **年度中间 `夜` D 前一日不是 `中`**（且不属于规则 4 的边界）：标记 `DATA_INVALID`，进入异常处理，**不按正常夜班生成闹钟**；其他正常班次不受影响，管理员修正表后重排。
7. **年末最后一天 `中`、次日数据未发布**：按已知 `中` 生成 NIGHT 块；次年快照到达后再对账。
8. 所有块按开始时间去重；快照首末跨日块允许越出快照范围（如 2027-01-01 的夜班从 2026-12-31 开始）。
9. **闹钟只由 `中` 生成，由 `中` 的日期 D 定位；`夜` 不单独生成闹钟**。规则 4 的反推也不是按 `夜` 设闹钟，而是边界缺数据修正。

原则：**缺数据可以按已确认的边界规则推断；已有数据相互矛盾则不能当作缺数据。**

代码规范必须区分两步，避免实现人员混淆：

- **班次块构建**：识别 `中 D + 夜 D+1`，构建一个 NIGHT 块（起点 D 22:00，终点 D+1 08:00）。
- **闹钟生成**：只依据 NIGHT 块的开始日 D，即 `中` 的日期。
- **年初孤立 `夜`**：仅在缺少前一年度数据时，按已确认的业务连续性规则推断前一日 `中`，生成边界闹钟。
- **不得为 `夜` 日期本身再生成独立闹钟。**

> 年界孤立 `夜` 的兜底推断仍是企业书面确认项（见 15.2）；2026-12 已提供，2027-01-01 直接由 2026-12-31 4班 `中` 生成。

### 3.5 日期语义

`ShiftBlock` 不再用一个 `sourceDate` 表达多个含义，统一为：

```kotlin
data class ShiftBlock(
    val kind: ShiftKind,
    val start: ZonedDateTime,       // 班次实际开始
    val end: ZonedDateTime,         // 班次实际结束
    val startDate: LocalDate,       // 开始日；NIGHT = 中 的日期 D
    val endDate: LocalDate,         // 结束日；NIGHT = 夜 的日期 D+1
    val sourceDates: List<LocalDate>, // NIGHT = [D, D+1]
    val sourceCodes: List<String>,    // NIGHT = ["中", "夜"]
)
```

- 闹钟时间 = `start - leadMinutes`，永远基于 `start`。
- 首页、月历、通知、occurrence 记录统一使用 `startDate` / `endDate`。
- 夜班在月历上把 `中`（D）和 `夜`（D+1）显示为同一条跨日块，而不是两个独立班次。

### 3.6 未知代码

- 服务端：未知代码 → `422 VALIDATION_FAILED`，不发布。
- 客户端：快照中出现未知代码 → 拒绝应用整个快照，保留旧快照，提示「数据格式不兼容，请升级 app」。
- 不允许把未知代码静默当作 `REST`；只有明确白名单内的 `休`/`息`/`学` 才是非工作代码。
- 未知的非关键 JSON 扩展字段可以忽略；未知的**班次代码**不能忽略。

### 3.7 剩余待确认

- 员工是否固定一个班组？是否需要支持一人多班组/代班？
- 未来 Google Play 上架时的商店说明与隐私政策文案。
- 对于未提供前一年度快照的年份，是否接受「孤立 `夜` 反推前一日 `中`」的兜底（2026-12 已提供，2027-01-01 不再需要靠推断）。

### 3.8 2026 年 12 月补充数据

源：`1797314401860.jpg`（2026 年 11 月/12 月排班照片，1 班 11 月被裁切，12 月完整）。已转录到 `AlarmClock/data/2026-12.json`。

| 代码 | 次数 |
| --- | ---: |
| 白 | 31 |
| 中 | 31 |
| 夜 | 31 |
| 休 | 31 |
| 息 | 18 |
| 常 | 8（5班 12-01..04、3班 12-28..31，均为工作日） |
| 学 | 5（1班 12-15、2班 12-17、3班 12-10、4班 12-25、5班 12-11） |
| 合计 | 155 |

连续性校验：

- 12 月内所有 `中` 的次日均为 `夜`，所有 `夜` 的前一日均为 `中`（3班 12-01 的前一日在 11 月范围外）。
- 跨年：4班 2026-12-31 `中` + 2027-01-01 `夜`，与 2027 年 Excel 完全吻合。
- 2027-01-01 各班组：1班 `白`、2班 `休`、3班 `息`、4班 `夜`、5班 `中`。
- 12 月 31 日 4班 `中` 的闹钟为 **2026-12-31 20:45**；2027-01-01 5班 `中` 的闹钟为 **2027-01-01 20:45**；2027-01-01 1班 `白` 的闹钟为 **2027-01-01 06:45**。

---

## 4. 总体架构

```text
┌─────────────┐   上传 xlsx    ┌──────────────────────────────┐
│ 企业管理员  │ ─────────────> │ Cloudflare Worker             │
└─────────────┘                │  /admin 上传/预览/发布/回滚   │
                               │  /api/v1/schedule/latest      │
                               │  解析、校验、版本、diff        │
                               └───────┬──────────────┬────────┘
                                       │              │
                                  KV (最新 JSON)   R2 (原始 xlsx)
                                       │
                                       │ HTTPS JSON + ETag（按年度）
                                       ▼
┌──────────────────────────────────────────────────────────────┐
│ Android app                                                   │
│                                                              │
│  WorkManager 12h 同步 / 前台检查 / 手动刷新                   │
│        │                                                     │
│        ▼                                                     │
│  多年度快照 (2027.json / 2028.json) + 用户设置 (DataStore)    │
│        │                                                     │
│        ▼                                                     │
│  ShiftBlockBuilder ──> AlarmPlanBuilder ──> AlarmScheduler    │
│  (白/中/常/休)         (统一 30 天窗口)     setAlarmClock()   │
│                                                  │           │
│                                     SchedulerReconciler       │
│                                     (计划 vs 系统对账)         │
│                                                  │           │
│  AlarmReceiver ──> AlarmService (FGS) ──> AlarmActivity      │
│  (逐 occurrence 校验) 音频/震动/WakeLock    全屏/锁屏界面     │
│                                                              │
│  BootReceiver / TimeChangeReceiver / PackageReceiver          │
│  (重启、改时间、改时区、升级后重建)                            │
└──────────────────────────────────────────────────────────────┘
                                       ▲
                                       │ 第二版可选：仅 FCM
                                       │ 只发 {type:"schedule_updated"}
                               ┌───────┴────────┐
                               │ 推送服务（可选）│
                               └────────────────┘
```

分层职责：

| 层 | 组件 | 职责 |
| --- | --- | --- |
| 数据层 | 多年度快照、设置、覆盖、occurrence、事务日志 | 只负责持久化，不做业务判断 |
| 领域层 | `ShiftBlockBuilder`、`IntervalCalculator`、`AlarmPlanBuilder` | 纯函数，输入快照/设置/时间，输出计划 |
| 调度层 | `AlarmScheduler`、`PlanTransactionStore`、`SchedulerReconciler` | 落系统闹钟、失败恢复、对账 |
| 系统层 | `AlarmManager` | 系统负责计时，进程不常驻 |
| 响铃层 | `AlarmReceiver` → `AlarmService` → `AlarmAudioPlayer` / `AlarmActivity` | 逐 occurrence 校验、播放、界面 |
| 维护层 | WorkManager | 同步、补计划、健康检查；允许延迟 |

---

## 5. 领域模型

```kotlin
enum class ShiftKind { DAY, NIGHT, REGULAR, REST }

enum class SourceType { SCHEDULE, INTERVAL }

enum class AlarmStatus {
    SCHEDULED,   // 已注册，等待触发
    RINGING,     // 正在响铃
    SNOOZED,     // 稍后提醒中
    DISMISSED,   // 用户已关闭
    MISSED,      // 已错过/响铃被中断
    CANCELLED,   // 计划取消
}

/** 服务端下发 + 本地可覆盖的班次模板 */
data class ShiftTemplate(
    val kind: ShiftKind,
    val codes: List<String>,       // DAY=[白], NIGHT=[中,夜], REGULAR=[常], ...
    val startMinute: Int,          // 0..1440
    val endMinute: Int,            // 0..1440，允许 1440 表示 24:00
    val endDayOffset: Int,         // NIGHT=1
    val defaultLeadMinutes: Int,
    val defaultEnabled: Boolean,   // REGULAR 默认开启；无 STUDY
)

/** 某一天某班组的原始代码 */
data class TeamDay(
    val date: LocalDate,
    val code: String,              // 白/中/夜/休/息/学/常
)

/** 排班块：闹钟生成的最小单位，不是单元格 */
data class ShiftBlock(
    val kind: ShiftKind,
    val start: ZonedDateTime,      // Asia/Shanghai
    val end: ZonedDateTime,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val sourceDates: List<LocalDate>,
    val sourceCodes: List<String>,
)

/** 单年度排班快照 */
data class ScheduleSnapshot(
    val schemaVersion: Int,
    val year: Int,
    val revision: Int,
    val version: String,           // sha256
    val updatedAt: Instant,
    val teams: List<String>,
    val coverage: SnapshotCoverage,        // 2026-12: availableMonths=[12], complete=false
    /** 原始 JSON 键，先按 String 解析；领域层再映射为已知 ShiftKind */
    val shiftTemplates: Map<String, ShiftTemplate>,
    val months: List<MonthSchedule>,
)

data class SnapshotCoverage(
    val availableMonths: List<Int>,
    val missingMonths: List<Int>,
    val complete: Boolean,
)

/** 多年度仓库状态：窗口跨年时同时使用两个快照 */
data class ScheduleRepositoryState(
    val schedules: Map<Int, ScheduleSnapshot>,
    val latestVersions: Map<Int, String>,  // 每年 ETag
)

data class MonthSchedule(
    val month: Int,
    val daysInMonth: Int,
    /** key = 班组，value = 长度 daysInMonth 的代码数组，index 0 = 1 号 */
    val shifts: Map<String, List<String>>,
)

data class AlarmPreferences(
    val team: String,                       // 1班..5班
    val enabledKinds: Set<ShiftKind>,       // 默认 DAY/NIGHT/REGULAR；学不设闹钟
    val leadMinutes: Map<ShiftKind, Int>,   // 默认白/中/常 75 分钟，用户可覆盖
    val soundByKind: Map<ShiftKind, String?>,
    val vibrate: Boolean,
    val snoozeMinutes: Int,
    val zoneId: String,                     // 默认 Asia/Shanghai
)

data class IntervalAlarm(
    val id: String,
    val label: String,
    val hour: Int,
    val minute: Int,
    val anchorDate: LocalDate,              // 锚点日期
    val intervalDays: Int,                  // 每 N 天
    val enabled: Boolean,
    val soundUri: String?,
    val vibrate: Boolean,
    val snoozeMinutes: Int,
)

/** 同一时刻合并的某个来源；排班与自定义都可以有多个来源 */
data class AlarmSourceRef(
    val sourceType: SourceType,             // SCHEDULE / INTERVAL
    val sourceId: String,                   // 排班块 ID 或自定义闹钟 ID
)

data class PlannedAlarm(
    val occurrenceId: String,               // 业务身份：来源集合 + 触发时间决定，稳定
    val registrationId: String,             // 注册版本身份：载荷变化即改变
    val triggerAt: Instant,
    val kind: ShiftKind,
    val sources: List<AlarmSourceRef>,      // 同一时刻合并的所有来源
    val primarySource: AlarmSourceRef,      // 决定默认铃声/震动/稍后策略
    val label: String,                      // 1班 白班 / 夜班（跨日）/ 每4天
    val shiftStart: Instant?,
    val shiftEnd: Instant?,
    val soundUri: String?,
    val vibrate: Boolean,
    val snoozeMinutes: Int,
)

/** 响铃所需的完整载荷，持久化后不依赖当前用户设置 */
data class AlarmPayload(
    val soundUri: String?,
    val soundFallback: String,              // 自定义铃声失效时回退默认
    val vibrate: Boolean,
    val snoozeMinutes: Int,
    val shiftStart: Instant?,
    val shiftEnd: Instant?,
    val label: String,
    val triggerAt: Instant,                 // 本次注册的期望触发时间（原触发或 snoozedUntil）
    val snoozedUntil: Instant? = null,
)

/** 每个 occurrence 独立持久化，Receiver 只信这个记录 */
data class ScheduledOccurrence(
    val occurrenceId: String,
    val registrationId: String,
    val triggerAt: Instant,                 // 原始业务触发时间
    val payloadHash: String,                // AlarmPayload 规范化哈希
    val payload: AlarmPayload,              // 完整响铃配置，进程恢复后可直接还原
    val status: AlarmStatus,
    val sources: List<AlarmSourceRef>,
    val primarySource: AlarmSourceRef,
    val kind: ShiftKind,
    val scheduledAt: Instant,               // 本次注册时间
    val ringingStartedAt: Instant? = null,
    val serviceHeartbeatAt: Instant? = null, // 响铃服务存活心跳；崩溃恢复判断用
    val snoozedUntil: Instant? = null,
    val handledAt: Instant? = null,
)

/** 调度事务日志：保证「先建新、后删旧、可重放」 */
data class PlanTransaction(
    val id: String,
    val createdAt: Instant,
    val windowEnd: LocalDate,
    val state: TransactionState,            // PREPARED / APPLYING / VERIFIED / COMMITTED / FAILED
    val desired: List<PlannedAlarm>,
    val previous: List<ScheduledOccurrence>,
    val attempts: Int = 0,
    val lastError: String? = null,
)

/** 权限能力分开建模，不合并成一个总开关 */
data class AlarmCapability(
    val exactAlarmAllowed: Boolean,
    val notificationsAllowed: Boolean,
    val fullScreenAllowed: Boolean,
    val canStartAlarmForegroundService: Boolean,
)

/** 排班覆盖缺口分类：不同类别对应不同提示与恢复策略，不能折叠成一个 */
enum class GapKind {
    YEAR_MISSING,        // 年份快照不存在
    MONTH_MISSING,       // 年份快照存在，但该月缺失
    TEAM_DATA_MISSING,   // 月份存在，但该班组数据缺失
    DATA_INVALID,        // 数据格式错误或排班矛盾
}

data class CoverageGap(
    val kind: GapKind,
    val year: Int,
    val month: Int?,
    val team: String?,
    val from: LocalDate?,   // 受影响日期范围（可空）
    val to: LocalDate?,
    val message: String,
)
```

**两层身份（0.2.3 修订）**：

```text
occurrenceId   = "occ_" + sha256(sorted(sources) + ":" + triggerAtEpochSeconds).take(16)
payloadHash    = sha256(canonicalJson(AlarmPayload))
registrationId = "reg_" + sha256("$occurrenceId:$payloadHash").take(16)
```

- `occurrenceId` 代表业务上的一次闹钟，由**来源集合 + 触发时间**决定。铃声、标签、震动、提前量等参数变化但时间不变时，它保持稳定。
- `registrationId` 代表这一次具体注册版本。任何响铃参数变化都会生成新的 `registrationId`，从而得到一个**全新的 PendingIntent**，不会覆盖旧注册的 PendingIntent。
- `PendingIntent` 的 `data` 使用 `alarmclock://registration/<registrationId>`；`requestCode` 只取 `registrationId` 哈希前 31 位做辅助，**不依赖 `hashCode()` 独立保证唯一**。
- Receiver 同时携带 `occurrenceId`、`registrationId`、`payloadHash` 和期望触发时间；`payloadHash` 用于确认这次投递对应哪份载荷，而不是用全局 generation。
- 事务提交成功后才取消旧 `registrationId` 的 PendingIntent；失败时旧注册保持完整有效。

---

## 6. 闹钟计划与调度

### 6.1 输入

- 当前时间 `now`（`Clock` 注入，测试可控）
- 时区 `zone = Asia/Shanghai`
- 多年度已同步快照 `Map<Int, ScheduleSnapshot>`
- 用户班组、班次模板覆盖、提前量、启用开关
- 自定义循环闹钟列表
- 窗口：`windowEnd = now + SCHEDULING_WINDOW_DAYS`，默认 30 天，集中定义为一个常量/配置项

### 6.2 生成步骤

```text
1. 计算窗口 [now.date - 1, windowEnd] 覆盖的年度集合 neededYears。
2. 对 neededYears 内每个有快照的年度，取出「我的班组」按日期连续展开的代码序列。
   - 缺口按 GapKind 分类记录（YEAR_MISSING / MONTH_MISSING / TEAM_DATA_MISSING / DATA_INVALID），
     不生成该段，不取消已存在的其他闹钟。
3. 用 ShiftBlockBuilder 生成窗口内的班次块：
   - 白 -> DAY
   - 中 -> NIGHT（起点 D 22:00；夜不单独生成）
   - 常 -> REGULAR（默认启用）
   - 学 -> 不生成（按 REST 处理）
   - 休/息 -> 跳过
   - 年末孤立的中 -> NIGHT（次年数据未发布时先按已知中生成）
4. 对每个块：
   - 若该 kind 未启用 -> 跳过
   - alarmAt = block.start - leadMinutes(kind)
   - 若 alarmAt <= now -> 跳过
   - 生成 PlannedAlarm
5. 自定义循环闹钟：
   - 从 anchorDate 开始，生成窗口内所有满足 anchor + k*N 天 at time 的时刻
   - 与排班闹钟走同一个 30 天窗口，不再单独只生成 3 次
6. 按 triggerAt 排序；同一时刻来自不同来源的闹钟合并为一个 occurrence：
   - 规则见下方「同一时刻多来源合并规则」表；
   - `primarySource` 按固定优先级确定性选择，不依赖 List 插入顺序。
7. 输出 desired plan，交给调度事务（6.4）。
```

**同一时刻多来源合并规则（0.2.5 确定，无歧义）：**

| 配置项 | 规则 |
| --- | --- |
| 来源集合 | 全部有效来源保留在 `sources`；按确定性顺序排序（先 priority，再 sourceType，再 sourceId 字典序） |
| 主来源 | 固定优先级：`SCHEDULE`(0) 优先于 `INTERVAL`(1)；同类型取 `sourceId` 字典序最小者。`primarySource = sources.minWith(priority, sourceType, sourceId)` |
| 标签 | 合并展示所有来源标签，按上述确定顺序去重拼接 |
| 铃声 | 使用主来源的 `soundUri`；为 null 时用默认铃声；不在运行时混合多个来源铃声 |
| 震动 | **任一来源 `vibrate == true` 即开启**（安全侧） |
| 稍后 | 使用主来源的 `snoozeMinutes` |
| 关闭 | 只关闭当前 occurrence（标记 DISMISSED）；不删除任何来源定义。其他来源若仍有效且时间不同，会在下次计划中保留；若仍同一时刻，重新生成的 occurrence 仍包含剩余来源 |
| 来源删除/改时间 | 计划重建；原合并 occurrence 取消或更新；`sources` 变化会使 `occurrenceId` / `registrationId` 变化 |
| 确定性 | 相同输入（来源集合、设置、时间）必须生成完全相同的 `sources` 顺序、`primarySource`、`AlarmPayload` 和 `registrationId`，并用单元测试锁定 |

> 用户级覆盖：如果用户显式选择「自定义优先」，只改变主来源的优先级类别（INTERVAL 优先于 SCHEDULE），仍按上述确定性规则选择。`sources` 集合与排序键始终一致。

### 6.3 调度 API

```kotlin
val alarmManager = context.getSystemService(AlarmManager::class.java)

// 所有闹钟共用一个入口 Activity；系统状态栏点击后展示当前下次闹钟
val showIntent = PendingIntent.getActivity(
    context, 0,
    Intent(context, MainActivity::class.java),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

val alarmIntent = Intent(context, AlarmReceiver::class.java).apply {
    data = Uri.parse("alarmclock://registration/$registrationId")
    putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
    putExtra(EXTRA_REGISTRATION_ID, registrationId)
    putExtra(EXTRA_PAYLOAD_HASH, payloadHash)
    // 本次注册期望触发时间；普通注册为 triggerAt，稍后注册为 snoozedUntil
    putExtra(EXTRA_TRIGGER_AT, expectedTriggerAt.toEpochMilli())
}

val operation = PendingIntent.getBroadcast(
    context,
    registrationId.stableRequestCode(), // 仅辅助；URI 保证唯一
    alarmIntent,
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
)

try {
    alarmManager.setAlarmClock(
        AlarmManager.AlarmClockInfo(expectedTriggerAt.toEpochMilli(), showIntent),
        operation,
    )
} catch (e: SecurityException) {
    // 精确闹钟权限被撤销/未授予；中止本次事务，保留旧计划并提示用户
    throw ExactAlarmPermissionException(e)
}
```

要点：

- `setAlarmClock` 会显示系统闹钟图标，系统不会调整投递时间；Doze 下会退出低功耗模式。
- `PendingIntent` 用 `registrationId` 的 `data` URI 保证唯一，`requestCode` 只是辅助；全部使用 `FLAG_IMMUTABLE`。参数变化生成新 `registrationId`，旧 PendingIntent 不会被覆盖。
- 权限：Android 12/12L 需要 `SCHEDULE_EXACT_ALARM` 特殊授权；Android 13+ 的 `USE_EXACT_ALARM` 与分发渠道相关，见 10.1。
- 调用前检查 `alarmManager.canScheduleExactAlarms()`，同时捕获 `SecurityException`；不可用时进入权限引导，**不静默降级成不精确闹钟**。
- Intent extras 只携带身份与期望触发时间（`occurrenceId`、`registrationId`、`payloadHash`、`EXTRA_TRIGGER_AT`）；完整响铃载荷从持久化的 `AlarmPayload` 读取，见 7.1。
- 稍后提醒注册时 `EXTRA_TRIGGER_AT = snoozedUntil`，occurrence 的原始 `triggerAt` 保持不变。
- `showIntent` 共用即可，不为每个 occurrence 创建独立 Activity 入口，避免大量 PendingIntent。

### 6.4 调度事务：先建新、切换提交、再清理旧

> 0.2.5 修订：把「计划」和「occurrences」合并为一个原子文件 `plan/state.json`，并明确每个阶段的崩溃恢复归属，避免两个文件版本不一致。

```text
┌─────────────────────────────────────────────────────────────┐
│ 1. 读取已提交 state.json（committedPlan + occurrences）      │
│ 2. 生成 desired plan                                        │
│ 3. 写 transaction.json（PREPARED，含 desired/previous）      │
│ 4. 按触发时间升序，逐个 setAlarmClock 注册新 registrationId  │
│    - 已存在相同 registrationId 且参数相同 -> 跳过             │
│    - 参数变化 -> 新 registrationId + 全新 PendingIntent      │
│    - 失败 -> state=FAILED，旧 state 与旧闹钟保留，等待重试    │
│ 5. 全部新注册成功 -> 持久化 state=VERIFIED                   │
│ 6. COMMITTING：原子写 state.json（新 plan + 新 occurrences）  │
│    - 这是事务提交点 / 线性化点                               │
│    - 写入前：旧 state 为准；rename 后：新 state 为准          │
│ 7. 持久化 state=COMMITTED                                    │
│ 8. CLEANING：逐个取消 previous - desired 的旧 registrationId │
│    - 排除 RINGING/SNOOZED 保护的 occurrence                  │
│    - 每取消一个，把结果写入 transaction（原子更新）           │
│    - 单个取消失败不回滚新 state，留给下次/Reconciler 重试      │
│ 9. 全部清理完成 -> 删除 transaction.json（DONE）              │
└─────────────────────────────────────────────────────────────┘
```

规则：

- **绝不先删除旧闹钟再尝试创建新闹钟。** 参数变化时使用新的 `registrationId` 注册全新 PendingIntent，旧 PendingIntent 保持到新状态提交后才清理。
- **state.json 是唯一权威**：`committedPlan` 与 `occurrences` 在同一个 `AtomicFile`（临时文件 → fsync → rename）中提交，禁止分成两个文件分别写入。
- **提交点前（PREPARED/APPLYING/VERIFIED）**：`state.json` 仍是旧版本；新注册的 `registrationId` 不在旧 state 中，Receiver 会拒绝，因此不会误响。
- **提交点后（COMMITTING rename 成功 / COMMITTED）**：`state.json` 已是新版本；旧 `registrationId` 不在新 state 中，即使还没取消也不会响；剩余取消只是清理工作，可重试。
- `state.json` 带 `committedTransactionId`；事务日志带相同 `id`。恢复时以此判断提交点是否已经越过。
- `COMMITTED` 必须持久化成功后才进入清理；**清理完成前不删除事务日志**，`COMMITTED` 不代表事务日志可以立即删除。
- `transaction.json` 在每次启动、同步后、响铃结束后检查；未完成则按 6.5 恢复，不生成新计划。
- 事务失败（FAILED）时保留旧 `state.json` 和旧闹钟；首页显示「调度未完成，正在重试」，不静默。
- 提交新 state 时，`RINGING` / `SNOOZED` 的 occurrence 必须合并保留，不能被 `desired` 覆盖或丢失，其 `registrationId` 不进入取消列表。
- 距离触发时间很近的旧闹钟（例如 2 小时内）只有在新 state 提交后才允许取消；实际上提交后旧注册已失效，取消只是清理。
- 同一 `registrationId` 的 `setAlarmClock` 是覆盖语义，重放安全；`registrationId` 相同但 `triggerAt`/`payloadHash` 不同视为数据错误并触发对账。
- `planGeneration` 可以保留用于诊断/批次展示，但 Receiver **不因全局 generation 不匹配而丢弃闹钟**。

### 6.5 崩溃恢复状态机

```text
PREPARED ──> APPLYING ──> VERIFIED ──> COMMITTING ──> COMMITTED ──> CLEANING ──> DONE
                 │             │            │              │
                 └──> FAILED <─┘            │              └── 清理中间崩溃：按已记录进度重试
                        │                   └── rename 前崩溃：旧 state 为准，重放 APPLYING
                        └──> 重试（保留旧 state 与旧闹钟）
```

每个阶段的崩溃恢复动作：

| 事务状态 / 崩溃点 | `state.json` 状态 | 恢复动作 |
| --- | --- | --- |
| PREPARED | 旧 | 重新注册 desired，进入 APPLYING |
| APPLYING | 旧 | 同 registrationId 幂等重注册剩余项；全部成功后进入 VERIFIED |
| VERIFIED | 旧 | 重新确认/补齐注册，再执行 COMMITTING |
| COMMITTING 崩溃在 rename 前 | 旧 | 以旧 state 为准，回到 VERIFIED/APPLYING 重放 |
| COMMITTING rename 后、COMMITTED 前 | 新（含 committedTransactionId） | 视为已提交，写 COMMITTED 后进入 CLEANING |
| COMMITTED / CLEANING | 新 | 继续取消 `previous - desired`（跳过已取消、跳过保护项），全部完成后删除事务日志 |
| FAILED | 旧 | 保留旧 state 与旧闹钟；权限恢复或下次触发时重试 |

- 恢复判断：若 `state.json.committedTransactionId == transaction.id`，提交点已越过，走清理恢复；否则提交点未越过，走重新注册/提交恢复。
- 每次进入 `AlarmScheduler.apply()` 前先读事务日志；存在未完成事务则先恢复，不生成新计划。
- 如果连续失败（例如精确闹钟权限被撤销），停止自动重试并提示用户处理权限；权限恢复后重新触发。
- 事务日志与 `state.json` 分开存储，避免一个大文件写坏全部状态。
- 单测/故障注入必须覆盖：每个状态点杀进程、state rename 前后、逐个取消中途失败、保护 occurrence 不被取消。

### 6.6 SchedulerReconciler（对账）

Reconciler 不生成排班，只负责比较：

```text
本地应该存在的 occurrences
        VS
系统实际存在的调度（可验证部分 + 最近一次注册记录）
        ↓
找出缺失项 -> 重新注册
找出多余项 -> 取消
找出状态异常项 -> 标记 MISSED / 修复
```

触发时机：

- app 启动 / 回到前台
- 系统重启后首次解锁
- 精确闹钟权限恢复
- 排班表更新
- 用户修改设置
- 每次响铃结束
- 每日维护任务

> 说明：Android 公共 API 不能枚举本 app 的全部已注册 alarm。Reconciler 的「系统实际存在」以最近一次注册成功记录 + `PendingIntent` 存在性 + `getNextAlarmClock()` 的间接信息为准；`getNextAlarmClock()` 不区分来源，只能作粗略参考。最终验证依靠 `dumpsys alarm` 测试和运行时健康检查。不能假装能 100% 枚举。

### 6.7 健康度兜底

不能把「每日维护成功」或「固定数量阈值」作为闹钟链条连续性的唯一保障。0.2.3 改为两层判断：

1. **计划完整性**：根据已知排班快照、用户启用的班次、自定义闹钟和覆盖设置，计算未来窗口内**应该**有多少个 occurrence。
2. **注册完整性**：比较「应该存在的 occurrence」与「本地已注册的 occurrence 记录（含 registrationId）」，找出缺失/多余/状态异常。

| 情况 | 判断 | 处理 |
| --- | --- | --- |
| 未来 30 天本来只有 6 个工作班次，6 个均已注册 | 正常 | 不报警 |
| 未来 30 天应该有 12 个，实际只有 8 个 | 调度异常 | 补注册 + 提示 |
| 未来 3 天没有班次，排班表明确为休息 | 正常 | 不报警 |
| 未来 3 天没有班次，但排班表存在应响的班次 | 严重警告 | 立即重建 + 提示 |
| 缺少下一年度快照 | 数据覆盖缺口 | 显示缺口，不误判为休息 |
| 有 `RINGING`/`SNOOZED` 占用 | 可解释状态 | 等用户处理，不标记异常 |

- 旧的「≥10 个」只作为**参考值**，不再作为唯一健康标准。
- 健康检查在 app 启动、每日维护、响铃结束、同步成功后执行。
- 计划为空但排班表本应有班次时必须提示；反过来，计划少但本就该少时不误报。

### 6.8 重启与首次解锁

分两个阶段：

**第一阶段（当前实现）**

- 监听 `BOOT_COMPLETED`（通常在用户解锁后送达）→ 重建未来 30 天。
- 监听 `ACTION_USER_UNLOCKED`（可选）→ 再次对账。
- app 启动时检查健康度；未恢复成功时显示明显警告。
- 产品明确：**不保证首次解锁前恢复闹钟**。

重建触发矩阵：

| 触发 | Receiver/Action | 动作 |
| --- | --- | --- |
| 设备重启 | `BOOT_COMPLETED` | 系统清空所有 alarm；清空已注册记录，事务式重建未来 30 天 |
| 首次解锁 | `ACTION_USER_UNLOCKED` | 再次对账；弥补 BOOT 未送达 |
| app 更新 | `MY_PACKAGE_REPLACED` | 重建（新版本可能改逻辑/权限） |
| 系统时间被修改 | `ACTION_TIME_CHANGED` | 重建 |
| 时区变化 | `ACTION_TIMEZONE_CHANGED` | 重建（仍按 Asia/Shanghai 计算） |
| 精确闹钟权限变化 | `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`（仅视为授予广播） | 收到后确认权限仍有效再重建；撤销不依赖此广播，靠前台检查/注册前检查发现 |
| 打开 app | `Application.onCreate` / MainActivity | 对账 + 健康检查 + 必要时重建 |
| 排班表同步成功 | SyncWorker | diff 后事务式重排 |
| 设置改变 | 用户操作 | 事务式重排 |
| 每日维护 | MaintenanceWorker | 补窗口 + 对账 |
| 闹钟响铃/关闭/稍后 | Receiver/Service | 更新状态；结束后对账/补计划 |

**第二阶段（后续增强，P2）**

- 只有企业明确要求「重启后、首次解锁前也必须响」时才实现：
  - `LOCKED_BOOT_COMPLETED`
  - Device Protected Storage
  - Direct Boot 兼容的最小调度数据
- 不一开始把所有数据搬到设备保护存储，复杂度和收益不成比例。

### 6.9 自定义「每 N 天」

- 模型：`anchorDate + intervalDays + time`，不要用 `lastTrigger + N` 累加，避免编辑/时区造成漂移。
- 下一次：从锚点起算，找到最小的 `k >= 0`，使 `anchor + k*N 天 at time > now`。
- **统一采用 30 天窗口**：窗口内有几次生成几次，与排班闹钟使用同一个 `AlarmPlanBuilder` 和 `AlarmScheduler`。
- `稍后提醒` 是一次性 `setAlarmClock`，不改变周期；关闭稍后闹钟后仍按原周期。
- 例：锚点 2026-12-16，间隔 4 天，06:30 → 2026-12-16、12-20、12-24、12-28… 直到窗口结束。

### 6.10 边界与异常

- **跨年**：2026-12 补充数据已确认 2026-12-31 4班 `中`，因此 2027-01-01 4班 `夜` 对应的闹钟为 **2026-12-31 20:45**（`夜` 不单独设闹钟）；仅当缺少 2026-12 快照时，才用孤立 `夜` 反推前一日 `中` 兜底。2027-12-31 4班 `中` 的夜班延续到 2028-01-01，即使表内没有次日 `夜`，仍生成 2027-12-31 20:45 的闹钟。
- **缺表**：没有下一年数据时，窗口末尾之后无法生成；首页提示「2028 年排班表尚未发布」。**不因为缺下一年而取消 2027 年已建立的闹钟。**
- **格式错误**：同步校验失败时保留旧快照，不取消现有闹钟；UI 显示错误。
- **时区**：固定 Asia/Shanghai；设备改时区只影响显示，不影响闹钟绝对时刻。若用户确需跟随设备时区，提供显式开关（默认关闭）。
- **提前量跨日**：`alarmAt = block.start - lead`，自然处理跨日；lead 限制在 0..180 分钟。
- **重复闹钟**：同一时刻多个来源去重；不同时刻但同一班次块只生成一个。
- **陈旧闹钟**：Receiver 按 occurrence 独立校验；记录不存在、状态非 `SCHEDULED`、时间偏差过大时忽略并触发对账。
- **同步恰逢响铃**：响铃期间不取消/替换当前 occurrence；新计划等响铃结束后再应用（见 9.4）。

### 6.11 组件与对象复用

- 全局只保留一个 `AlarmManager` 访问入口、一个 `AlarmReceiver`、一个 `AlarmService`、一个 `AlarmActivity`、一套通知 channel。
- 每个 occurrence 需要独立的 `PendingIntent`（这是 AlarmManager 的要求），但不为每个闹钟创建 Service/Activity。
- 不按闹钟数量增长应用组件；几十个闹钟共用同一套执行链路。
- 首页倒计时只在页面可见时更新，不用后台定时器/每分钟唤醒 CPU。
- 不为「检查闹钟状态」频繁轮询；状态检查集中在启动、响铃结束、同步、每日维护。
- 不做常驻前台服务、无障碍保活、静音音频保活。

---

## 7. 响铃链路

```text
AlarmManager（system_server）
   │ 到点，显式 PendingIntent
   ▼
AlarmReceiver（< 10 秒）
   │ 逐 occurrence 校验：存在、SCHEDULED、时间匹配、未被取消
   │ 标记 RINGING（持久化）
   ▼
AlarmService.startForeground()
   │ 立即 startForeground(id, notification)
   │ AlarmAudioPlayer：USAGE_ALARM + CONTENT_TYPE_SONIFICATION
   │ WakeLock 仅在音频开始时获取，关闭/稍后/销毁时释放
   │ Vibrator（可选）
   │ 高优先级通知 + fullScreenIntent
   ▼
AlarmActivity（锁屏显示 / 点亮屏幕）
   │ 大按钮：关闭 / 稍后 10 分钟
   │ 可选：数学题、滑动关闭、音量键
   ▼
关闭：标记 DISMISSED + stopSelf + cancel notification + 对账/补计划
稍后：标记 SNOOZED + 一次性 setAlarmClock(+N 分钟) + stopSelf
```

### 7.1 Receiver：逐 occurrence 校验

> 0.2.5 修订：明确 `goAsync()` 时间预算、锁竞争约束、FGS 启动失败补偿，以及「RINGING 已写但服务未启动」的崩溃恢复；不依赖 `onDestroy()`。

1. `onReceive()` 主线程只解析 intent 身份字段（`occurrenceId`、`registrationId`、`payloadHash`、`EXTRA_TRIGGER_AT`），立即 `goAsync()` 并把后续工作投递到专用单线程执行器；主线程不做文件 IO、不等锁。
2. **硬时间预算：8 秒**（从 `onReceive()` 到 `startForegroundService()` 返回并 `finish()`）。子预算：等状态迁移锁 ≤ 1 秒、读取与校验状态 ≤ 2 秒、持久化 ≤ 1 秒，其余留给启动 FGS。超时则中止并释放所有资源，按失败补偿处理；`PendingResult.finish()` 必须在 `finally` 中调用。
3. 读取 `plan/state.json` 中对应 occurrence 及其内嵌 `AlarmPayload`；由于 state 用原子 rename 发布，读取方不需要长时间持锁。
4. 校验：
   - 记录存在，`occurrenceId` / `registrationId` 与当前应生效的注册一致（稍后注册使用新 `registrationId`，`occurrenceId` 不变）；
   - `payloadHash` 与记录一致；
   - `status == SCHEDULED`，或 `status == SNOOZED` 且当前时间接近 `snoozedUntil`；
   - 当前时间与 `EXTRA_TRIGGER_AT` 偏差在允许范围内（建议 ±15 分钟）；
   - 不是已 `DISMISSED` / `CANCELLED` / `MISSED`。
5. **互斥与锁约束**：只对「状态读取 + 条件迁移 + 写入」短临界区加锁，目标 < 100ms；同步/调度事务不得在持锁期间做网络请求、文件复制或长时间注册。等锁上限 1 秒；锁竞争失败不得无限阻塞，记录并触发对账/补偿。
6. 校验通过：在锁内二次确认状态后，原子写入 `status = RINGING` + `ringingStartedAt`，释放锁，立即 `ContextCompat.startForegroundService()`。Service 的响铃参数从 `AlarmPayload` 读取，不依赖当前用户设置。
7. FGS 启动失败补偿：同步捕获 `ForegroundServiceStartNotAllowedException` / `SecurityException`；若状态仍为本 registrationId 的 `RINGING`，恢复为失败前状态或标记 `MISSED` 并发提示；**不允许 occurrence 永久卡在 `RINGING`**。
8. **状态写入成功但服务未启动（进程在 `startForegroundService` 前被杀）**：不依赖 `onDestroy()`。`Application.onCreate` / 下次 Receiver / 告警检查运行 `RingRecovery`：
   - 发现 `RINGING` 且没有活跃响铃服务（进程内服务标志 + `serviceHeartbeatAt` 心跳）时：
     - `ringingStartedAt` 在 15 分钟内 → 尝试重新启动 FGS 一次，成功则继续响铃；
     - 超过 15 分钟或启动失败 → 标记 `MISSED`，发「响铃被系统中断」提示。
   - Service 启动后必须在 `onStartCommand` 再校验 state；若对应 registrationId 不是 `RINGING`，立即 `stopSelf()` 不播放音频。
9. 校验失败：
   - 记录不存在或身份/状态异常 → 不响，触发 `SchedulerReconciler`；
   - 偏差超过 15 分钟 → 标记 `MISSED`，发低优先级「错过闹钟」通知，不突然播放音频；
   - 重复投递且状态已是 `RINGING` 且 15 分钟内 → 忽略，避免重复响。
10. 不检查全局 `planGeneration`；批次号只用于日志/诊断。

**必须覆盖的故障注入测试（M3-05/M5-06）：** 校验过程中杀进程、状态写入后 FGS 启动前杀进程、锁被长时间占用、FGS 启动抛异常、service 无法进入前台、`RINGING` 卡住但无活跃服务。

### 7.2 Service 与音频

- `startForeground` 必须尽快调用（ANR 风险）；先显示通知，再初始化音频。
- **FGS 类型（0.2.6 实现修订）**：响铃服务通过 `MediaPlayer` 播放闹钟音频，统一使用 `mediaPlayback`：
  - Manifest：`android:foregroundServiceType="mediaPlayback"`；权限 `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`（普通权限，符合 Play 前台服务类型政策）。
  - 代码：API 29+ 统一 `startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)`。
  - 0.2.5 曾计划 API 34+ 使用 `systemExempted`；API 33 HyperOS 真机验证表明后台 `startForeground` 被拒是 ROM 后台限制（两种类型均被拒），且服务实际工作为音频播放，故统一为 `mediaPlayback` 并移除 `FOREGROUND_SERVICE_SYSTEM_EXEMPTED`。API 34+ 行为仍需真机补测。
  - **ROM 兜底（HyperOS / MIUI）**：若 `startForeground` 抛异常或被系统静默拒绝，仍通过 `NotificationManager.notify` 单独发布高优先级闹钟通知（`CATEGORY_ALARM`、`setFullScreenIntent`、关闭/稍后动作）；系统以全屏通知 Intent 拉起 `AlarmActivity` 后，Activity 发送 `ACTION_PROMOTE` 启动同一服务，此时应用处于前台，`startForeground` 成功；`stopRinging()` 无论是否进入过前台都取消 `NOTIF_ID_ALARM`。
- Service 启动后更新 `serviceHeartbeatAt`（如每 15 秒），用于 RingRecovery 判断「RINGING 记录存在但服务已死」；停止/销毁时清理活跃标志。
- 通知：
  - channel：`alarm`，`IMPORTANCE_HIGH`，`CATEGORY_ALARM`，`setSound(null, null)`（音频由 Service 播放）
  - `setFullScreenIntent(activityPendingIntent, true)`
  - `setOngoing(true)`、`setAutoCancel(false)`、`setVisibility(PUBLIC)`
  - 内容：时间、班次、日期、关闭/稍后按钮
- 音频组件 `AlarmAudioPlayer`：
  - 独立于 Activity，持有 `MediaPlayer` 和音频焦点；
  - `AudioAttributes.USAGE_ALARM` + `CONTENT_TYPE_SONIFICATION`；
  - 默认铃声或用户选择的 URI；通过 `ContentResolver.openAssetFileDescriptor` 打开；
  - 用户切换应用、锁屏时继续播放；
  - 文件失效时回退默认铃声并提示。
- WakeLock：
  - **不要无条件持有固定 10 分钟**；WakeLock 只覆盖音频真正需要 CPU 的时段。
  - 明确音频最大播放时长为 **10 分钟**；如需跨越，仅在播放期间按需续期，并以真机测试确定。
  - 关闭、稍后、播放结束、Service `onDestroy` / 异常退出时都在 `try/finally` 中释放。
  - 对 WakeLock 获取、释放、续期和超时记录日志，便于电池与异常分析。
- 震动：`Vibrator`/`VibratorManager`，模式可配置；注意 DND/静音设置。
- 超时：10 分钟未处理 → 自动稍后（若开启）或标记 `MISSED` 并停止。
- 通知权限被关闭时：仍尝试启动 Activity（如果系统允许全屏），否则显示 app 内提示；引导页提前检查。
- 捕获 `ForegroundServiceStartNotAllowedException` / `SecurityException`，失败时标记 `MISSED` 并通知，不静默。

### 7.3 Activity

- `setShowWhenLocked(true)`、`setTurnScreenOn(true)`（API 27+），兼容旧 ROM 同时加 `FLAG_SHOW_WHEN_LOCKED | FLAG_TURN_SCREEN_ON`
- **不要调用 `KeyguardManager.requestDismissKeyguard()`**：在安全锁屏（PIN/图案/密码）上会弹出系统解锁凭证界面盖住响铃页，导致每次都必须先解锁才能看到闹钟；`showWhenLocked` 已足够直接显示在锁屏之上
- `singleTask`/`singleTop`，避免多个响铃界面叠加
- 大字号、强对比、单手可操作；半睡半醒也能点中
- 可选功能：数学题、长按关闭、翻转静音、音量键稍后

### 7.4 多闹钟/冲突

- 同一时刻多个闹钟：计划阶段去重；响铃界面显示合并标签。
- 前一个还在响、后一个到点：Service 保持单实例，更新通知为「还有 1 个闹钟」，关闭当前后立即响下一个。
- 响铃期间排班表更新：不打断当前响铃；关闭后按新表重建。

### 7.5 响铃状态持久化与异常恢复

状态机：

```text
SCHEDULED ──触发──> RINGING ──关闭──> DISMISSED
     │                 │
     │                 ├──稍后──> SNOOZED ──到点──> RINGING
     │                 │
     └──错过/中断──────> MISSED
```

持久化字段：`occurrenceId`、`ringingStartedAt`、`status`、`snoozedUntil`、`handledAt`、`payloadHash`。

稍后提醒机制：

- **不新建 occurrence ID**：同一 occurrence 状态改为 `SNOOZED`，记录 `snoozedUntil`。
- 稍后提醒是一次新的注册：`AlarmPayload.triggerAt` 设为 `snoozedUntil`，`payloadHash` 与 `registrationId` 重新生成，用一次性 `setAlarmClock` 注册新的 PendingIntent；旧 `registrationId` 的 PendingIntent 不再使用。
- 到点后 Receiver 按新 `registrationId` + 原 `occurrenceId` 接受 `SNOOZED` 状态，再次进入 `RINGING`；用户关闭后置为 `DISMISSED`。
- 连续多次稍后：更新同一个 occurrence 的 `snoozedUntil`，每次生成新 `registrationId`，不新增 occurrence ID。
- `RINGING` / `SNOOZED` 的 occurrence 受保护：计划事务/同步不取消它，等用户处理后再纳入新计划。
- 即使用户此时关闭了该班次类型或修改了排班，已经响铃/已稍后的这一次仍应完成，不能静默消失。

异常恢复规则：

- Service 被系统杀死：`plan/state.json` 仍为 `RINGING`。下次 app 启动时：
  - 若 `ringingStartedAt` 在 15 分钟内，恢复「正在响铃」通知/界面；
  - 超过 15 分钟，标记 `MISSED`，发低优先级通知「响铃被系统中断」，不再突然播放音频。
- 重启后：所有 `RINGING` 视为中断，标记 `MISSED`；`SNOOZED` 若 `snoozedUntil` 已过，标记 `MISSED`；未过则重新注册一次性闹钟。
- 同一 occurrence 不允许重复响铃：Receiver 发现 `RINGING` 且未超时直接忽略。
- 关闭/稍后操作必须原子更新状态，再停止音频；顺序反过来会导致进程被杀后状态不一致。

---

## 8. 服务端：Cloudflare Workers

### 8.1 组成

| 组件 | 用途 |
| --- | --- |
| Worker | API、admin 页面、Excel 解析、校验、diff、版本管理 |
| KV | 最新规范化 JSON、版本元数据、暂存上传 |
| R2 | 原始 xlsx 归档（按版本/哈希），可回滚、可审计 |
| Cron（可选） | 每日检查下一年度表是否缺失、清理临时对象 |
| Cloudflare Access（推荐） | 保护 `/admin`，替代裸 token |
| 推送 | **第一版不做**；第二版仅 FCM 发「有新版本」信号；无 GMS 设备降级为轮询 |

账号与自有域名已具备；`wrangler` OAuth 已登录且已验证 Workers/KV/R2/D1/zone 权限（见 8.9）；部署、KV/R2 绑定与 `alarm.jorinedu.top` 自定义域名均走 `wrangler` CLI，不依赖 `workers.dev` 默认域名。环境中的 Cloudflare MCP 仅提供文档检索（`cloudflare-docs`），不用于资源管理。

### 8.2 API

| 方法 | 路径 | 说明 | 鉴权 |
| --- | --- | --- | --- |
| GET | `/api/v1/schedule/latest?year=2027` | 最新快照；支持 `If-None-Match` → 304 | 公开（默认不启用 App Key） |
| GET | `/api/v1/schedule/versions?year=2027` | 版本列表（revision/version/updatedAt） | 同上 |
| GET | `/api/v1/schedule/versions/:revision` | 指定版本（审计/回滚预览） | 同上 |
| GET | `/health` | 健康检查 | 无 |
| GET | `/admin` | 管理页面（上传/预览/发布/回滚） | Access 或 token |
| POST | `/admin/api/schedule/preview` | 上传 xlsx，解析 + 校验 + diff，返回 stagedId、baseRevision、变更摘要、warning | Admin |
| POST | `/admin/api/schedule/publish` | 校验 baseRevision 后发布 staged 版本，递增 revision，写 KV/R2 | Admin |
| POST | `/admin/api/schedule/rollback` | 回滚到指定 revision（生成新 revision） | Admin |

**第一版不提供**：`/api/v1/devices`、`/admin/api/notify`、推送相关接口。第二版只加 FCM 所需接口，不做 MiPush/国内厂商推送。

响应示例：

```http
HTTP/1.1 200 OK
Content-Type: application/json; charset=utf-8
ETag: "sha256:6f1c...e2"
Cache-Control: public, max-age=60, must-revalidate

{
  "schemaVersion": 1,
  "year": 2027,
  "revision": 3,
  "version": "sha256:6f1c...e2",
  "updatedAt": "2026-12-15T04:00:00Z",
  ...
}
```

304 时正文为空；app 只更新 `lastCheckedAt`。

### 8.3 上传 → 预览 → 发布

1. **上传**：`multipart/form-data`，字段 `file`；限制 5 MB、`.xlsx`；可选 `year`、`mode=merge|replace`、`baseRevision`。
2. **解析**：服务端读取工作表（优先 `调整后`，否则第一张），提取月份块、班组行、日期列；忽略节假日列。
3. **校验**（详见 [SCHEDULE_FORMAT.md](SCHEDULE_FORMAT.md)）：
   - 年份、月份、天数、5 个班组、每个班组每天都有代码、代码在白名单内
   - 空单元格、重复班组、未知代码、天数不符 → 422，不发布
   - 表尾备注时间与模板不一致 → warning（要求管理员确认）
4. **diff**：与 `baseRevision` 对应版本逐日逐班组对比，计算变更；返回变更日期列表（最多 200 条）。
5. **暂存**：规范化 JSON 写入 KV `schedule:staged:<hash>`，TTL 1 小时；原始文件写 R2 临时前缀。
6. **发布**：管理员确认后，`publish` 读取 staged，校验当前 latest revision 仍等于 `baseRevision`；不一致返回 `409 BASE_VERSION_CHANGED`，要求重新预览。写入顺序必须是：**先写不可变的历史版本KV键和 R2 原始文件并确认成功，最后才更新 `schedule:latest:<year>` 指针**。这样即使中途异常，也不会出现 latest 指向不存在的历史版本。revision 在指针更新时递增。
7. **回滚**：读取历史 revision，生成新 revision 发布；不删除历史。

**merge 基线规则（评审新增）：**

- `merge` 模式必须明确以哪个已发布版本为合并基础。
- 预览请求可传 `baseRevision`；不传则服务端取当前 latest 并记录到 staged。
- 发布时必须携带同一个 `baseRevision`；服务端校验 latest 未变化，否则 409，禁止把不同 revision 的月份意外拼接。
- 没有任何已发布版本时，`merge` 部分月份上传直接 422；必须 `replace` 或上传完整 12 个月。
- `replace` 模式必须 12 个月齐全。

> 为什么两步：Excel 格式和内容都可能出错（错行、缺天、代码写错）。先预览 diff 再发布，能避免把全厂闹钟改错。

**发布并发边界（0.2.5 明确）：**

- `baseRevision` 是**应用层乐观检查，不是 KV 原子 compare-and-swap**。两个并发发布请求可能同时读到相同 latest 并都通过检查，KV 无法阻止后写覆盖先写。
- 第一版只允许**单管理员、单发布流程**，不允许并行发布；这是产品/运维约束，不是服务端强事务保证。
- 管理页面：发布按钮提交后立即禁用，直到返回结果；同一 stagedId 只能消费一次（staged 记录 `consumedAt` / `publishedRevision`，重复 publish 返回幂等结果或 409，不重复递增 revision）。
- 如未来需要多人并发或严格保证 revision 单调唯一，改用 Durable Object 或 D1 做协调/原子递增，不要继续依赖 KV 乐观锁。

### 8.4 存储键设计

```text
KV:
  schedule:latest:2027                 -> { revision, version, updatedAt, payload }
  schedule:versions:2027:<revision>    -> { revision, version, updatedAt, payload, note }
  schedule:staged:<hash>               -> { payload, baseRevision, sourceKey, warnings, createdAt }  (TTL 1h)

R2:
  schedules/2027/<revision>-<hash>.xlsx
  schedules/2027/staged/<hash>.xlsx
```

KV 最终一致性（最长约 60 秒）对「每天同步几次」的 app 足够，但**不能假设发布后所有设备立即取得新版本**。app 的 ETag + 下次同步会收敛；发布接口返回的 revision 只代表写入成功，不代表所有边缘节点已更新。

第一版通过「单管理员 + 单发布流程 + 发布按钮禁用 + staged 一次性消费」规避并发；`baseRevision` 只是应用层乐观检查，**不提供严格并发事务保证**。如果未来出现多人同时发布，换 D1/Durable Object 做原子协调。

### 8.5 解析实现

- 运行环境：Cloudflare Workers（TypeScript），CPU 时间建议 Workers Paid（免费版 10ms CPU 可能不够解析 xlsx）。
- 解析库：`read-excel-file`（Workers 友好、体积小，支持 `.xlsx` 和多工作表）或 SheetJS `xlsx`（更成熟，支持 `.xls`）。第一版用 `read-excel-file`，只接受 `.xlsx`。
- 不要依赖固定行号：按 `日期` 表头 + 月份标签动态定位；未来表格增删行也能解析。
- 不依赖合并单元格：只读左上角值；月份标签从 A 列取。
- 原始文件保留在 R2，便于审计和重新解析。

### 8.6 鉴权与安全

- `/admin` 推荐 Cloudflare Access（邮箱 OTP / SSO）；至少使用 `Authorization: Bearer <ADMIN_TOKEN>`，token 只存 Worker secret。
- 排班数据不敏感，公开读取接口即可；保护重点是管理端写接口（优先 Cloudflare Access）。
- 不强制在 app 内置 `X-App-Key`：APK 内的 key 不是秘密，只会增加维护成本。只有未来数据变敏感时才启用，且仅视为防误扫手段。
- 限制上传大小/类型；解析失败返回结构化错误；不执行 Excel 宏（只读 xlsx）。
- 不记录员工个人信息；排班表本身只有班组/班次，无姓名。
- 所有写操作记日志（时间、revision、管理员、sourceHash、baseRevision）。
- 回滚不删除旧版本，保留最近 20 个。

### 8.7 推送（第二版，可选，仅 FCM）

**第一版不接推送。** WorkManager 12 小时同步 + 打开 app 同步已经能满足「不定时更新」；更新后 app 发本地通知即可。

分发已确认不上国内商店，因此推送只考虑 **FCM**，不接 MiPush/华为/OPPO/vivo/个推/友盟：

- 推送内容只发数据信号：`{ "type": "schedule_updated", "year": 2027, "version": "sha256:..." }`，app 收到后触发同步，**不直接应用表内容**。
- Worker 用 service account 调 FCM HTTP v1；app 接 Firebase SDK。
- GMS 不可用的设备收不到推送；靠轮询兜底，推送不作为唯一更新信号。
- 设备注册：第二版再加 `POST /api/v1/devices`；第一版不做。
- 推送失败不影响正确性：下次轮询仍会同步。

### 8.8 网络访问注意事项

- Cloudflare 账号与自有域名已具备，部署绑定自定义域名，不依赖 `workers.dev`。
- 自有域名在国内的移动/联通/电信网络下仍需实测；API 很小（几十 KB），延迟可接受，重点是可用性。
- 数据不要求境内留存，暂不迁境内云；`baseUrl` 仍可配置，接口契约不变，必要时可换部署。
- Worker 调 FCM 属境外 API；第二版用 `waitUntil`，失败重试/告警。

### 8.9 Cloudflare / Wrangler 环境检查（2026-12-15）

| 项 | 结果 |
| --- | --- |
| Wrangler | `/home/johnwoo/.nvm/versions/node/v24.18.0/bin/wrangler`，4.130.0 |
| 登录方式 | OAuth，账号 `wuqiong0628@gmail.com`，Account ID `ec250cb47a473b15b7801f8a93bcecfe` |
| Token 权限 | 已通过 `wrangler login` 授予 wrangler 当前全部可用 scope（含 `workers*`、`workers_kv`、`workers_routes`、`workers_scripts`、`pages`、`d1`、`zone:read`、`ssl_certs`、`ai*`、`queues`、`browser`、`websearch.run`、`connectivity:admin` 等）；无缺失 scope 警告 |
| KV | `wrangler kv namespace list` 可读；现有 1 个 namespace 与本项目无关 |
| R2 | `wrangler r2 bucket list` 可读；现有 3 个 bucket 与本项目无关 |
| D1 | `wrangler d1 list` 可读；现有 4 个库与本项目无关 |
| 域名 zone | `jorinedu.top` 状态 `active`，zone ID `1d8e21f364113caee34e9431ea7e3178`，归属同一账号 |
| DNS | NS 为 `bonnie.ns.cloudflare.com` / `toby.ns.cloudflare.com`；`jorinedu.top` A 记录 `66.154.126.40`；`alarm.jorinedu.top` 目前无 A/CNAME |
| Worker routes | 该 zone 当前无 Worker route，可直接给自定义域名使用 |
| 已知限制 | wrangler OAuth 的可用 scope 中没有 DNS Records 读写（直接调 DNS API 返回 403）；Workers Custom Domain 走 `workers_routes` + Cloudflare 自动创建 DNS/证书，不依赖该 scope；若未来需要手工改 DNS，需额外 API Token |

**计划配置（部署阶段由 wrangler 写入）：**

统一使用小写 `alarm.jorinedu.top`（DNS 不区分大小写）。在 `server/wrangler.toml` 中增加：

```toml
name = "alarmclock-schedule"
main = "src/index.ts"
compatibility_date = "2026-12-15"

[[routes]]
pattern = "alarm.jorinedu.top"
custom_domain = true
```

`[[routes]]` + `custom_domain = true` 会让 Cloudflare 自动创建 `alarm.jorinedu.top` 的 DNS 记录并签发证书；**不要**再手工创建同名 CNAME。部署后需验证 `https://alarm.jorinedu.top/health`。

---

## 9. App 同步与更新

### 9.1 同步策略

| 场景 | 策略 |
| --- | --- |
| 首次启动 | 立即同步一次 |
| 用户手动刷新 | 立即同步 |
| App 回到前台 | 距上次成功同步 > 6 小时才同步 |
| 定时同步 | WorkManager 每 12 小时（用户可选 12/24 小时） |
| 每日维护 | WorkManager 每 24 小时，无网络约束；补窗口、对账、健康检查 |
| 推送（第二版） | 收到 data message 后入队一次性同步 |
| 网络不可用 | 不启动同步 |
| 失败 | 指数退避；连续失败在 UI 显示「离线，使用 vX 数据」 |

- 唯一工作名 `schedule-sync`，`ExistingPeriodicWorkPolicy.UPDATE`；同一时间只允许一个同步任务。
- `NetworkType.CONNECTED` 约束。
- 保存每年 `etag` + `version`；发送 `If-None-Match`。
- **304 只更新 `lastCheckedAt`，不解析、不重建闹钟。**
- 12 小时是默认值，不是硬编码；设置页可改 12/24 小时。
- 可靠响铃依赖本地已建立的系统闹钟，而不是后台同步频率。

### 9.2 多年度同步

```text
now.date = 2027-12-20
windowEnd = 2028-01-19
neededYears = {2027, 2028}
```

规则：

1. 当前年度快照必须加载/同步。
2. 窗口跨年时，同时同步下一年度；每年独立 ETag、独立请求。
3. 下一年尚未发布（404）时：
   - 已有数据的日期正常排闹钟；
   - 缺的日期记录 `CoverageGap`；
   - 首页显示「2028 年排班表尚未发布，1 月 1 日后的闹钟暂不可用」；
   - **不取消 2027 年已经建立的闹钟**。
4. 新年度发布后，下一次同步自动补齐未来闹钟。
5. 每年快照单独原子写入；更新 2028 不影响 2027 的已提交计划。
6. 不在 UI 里把两个年度拼成一个「大 JSON」；领域层按日期查询，仓库层负责跨年拼接。
7. 边界年份允许只有部分月份：如 2026 年快照只有 12 月（`data/2026-12.json` 图片补充）；缺失月份在窗口外不提示，进入窗口才作为 `CoverageGap` 显示。

### 9.3 应用更新（原子）

```text
1. GET latest?year=Y -> 200 + JSON
2. 解析 JSON；校验 schemaVersion、year、teams、months、代码白名单
3. 校验通过：
   a. 写入 filesDir/schedule/Y.json.tmp
   b. fsync + rename 为 Y.json（AtomicFile）
   c. 更新 meta-Y（version/etag/lastSync）
4. 计算与旧快照的 diff；重建计划（事务方式，先建新后删旧）
5. 发本地通知：「排班表已更新（v3）：新增 2 个、修改 5 个、取消 1 个闹钟；下次 1月2日 20:45 夜班」
6. 失败（网络/解析/校验）：保留旧快照、旧闹钟；不 cancel；UI 显示错误
```

要点：

- **先校验、后落盘、再重排**；任何一步失败都不破坏旧计划。
- 重排走事务，不是全量 cancel；即将响的闹钟保留到新注册成功。
- 更新通知用单独低优先级 channel，不响铃；不要用闹钟 channel。
- 未知班次代码拒绝整个快照，保留旧版本；不能部分应用。
- 同步成功后刷新首页「数据版本 / 最后同步 / 下次闹钟」。

### 9.4 同步与响铃并发

- 响铃期间（存在 `RINGING` occurrence）收到新快照：
  - 可以落盘新快照；
  - **不立即取消/替换当前 occurrence**；
  - 等响铃结束（`DISMISSED` / `SNOOZED`）后再应用新计划。
- 同步事务与调度事务串行化：用一个进程内 Mutex + 事务日志状态；跨进程用文件锁/单 Worker 保证。
- 同步恰好在触发时刻：Receiver 先按旧 occurrence 校验；只要状态还是 `SCHEDULED` 且未取消，就正常响铃。

### 9.5 首页状态

- 下次闹钟：`1月2日 周六 20:45 · 夜班（跨日 22:00–次日08:00）· 还有 3 小时 12 分`
- 数据状态：`排班表 v3 · 2026-12-15 12:00 同步 · 2027 年`
- 健康状态：`应该有 12 个闹钟 · 已注册 12 个 · 正常`（按 6.7 两层判断，不只看数量）
- 警告卡片：
  - 精确闹钟权限未授予/被撤销
  - 通知/全屏通知被关闭
  - 闹钟音量为 0 / DND 限制
  - 小米自启动/省电策略未设置
  - 排班表过期/缺下一年
  - 窗口内有排班缺口
  - 调度事务失败/待重试
  - app 被 force-stop 过

### 9.6 每日维护

- 独立 `PeriodicWorkRequest`，约 24 小时一次，唯一工作名 `schedule-maintenance`。
- **不依赖网络**：只使用本地已有多年度快照。
- 动作：
  1. 重新运行 `AlarmPlanBuilder`，把 30 天窗口往后推；
  2. 根据本地排班、设置和自定义闹钟计算预期 occurrence；比较预期计划与实际注册记录，修复缺失或异常注册；这对应 6.7 的两层判断，**不使用固定数量或固定天数阈值**；
  3. 缺少排班数据时报告分类后的 `CoverageGap`，不得把数据缺口当作休息日；若未来 3 天存在应响班次但未成功注册，按注册异常处理；
  4. 检查未完成调度事务并重放；
  5. 运行 `SchedulerReconciler`；
  6. 记录 `lastMaintenanceAt` 和结果。
- WorkManager 实际执行时间由系统决定，可能延迟；因此 30 天窗口不能缩短到「只保留下一次」。
- 维护失败不取消现有闹钟；首页显示「维护未完成」，下次启动/同步再试。

---

## 10. 权限、Doze 与 OEM

### 10.1 权限清单与分发渠道

| 权限/能力 | API | 授予方式 | 用途 |
| --- | --- | --- | --- |
| `SCHEDULE_EXACT_ALARM` | 31–32 | 特殊访问，用户授权，可撤销 | 精确闹钟 |
| `USE_EXACT_ALARM` | 33+ | 自动授予，不可撤销；Play 政策限定闹钟/日历类核心功能 | 精确闹钟 |
| `RECEIVE_BOOT_COMPLETED` | 1+ | 普通 | 重启后重建 |
| `WAKE_LOCK` | 1+ | 普通 | 响铃期间保持 CPU |
| `VIBRATE` | 1+ | 普通 | 震动 |
| `POST_NOTIFICATIONS` | 33+ | 运行时 | 闹钟通知 |
| `USE_FULL_SCREEN_INTENT` | 29+，34+ 限制 | 特殊访问；闹钟类 app 默认授予，可被用户关闭 | 锁屏全屏响铃 |
| `FOREGROUND_SERVICE` | 28+ | 普通 | 响铃 Service |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 29+ | 普通 | 响铃音频播放 FGS（API 29+ 统一使用，见 7.2 / 0.2.6） |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 23+ | 特殊；**默认不申请** | 仅 APK 直发且用户主动设置时可选 |

**分发已确定：APK 文件直接分发；未来上 Google Play；不上国内商店。** 因此用一套 Play 兼容方案，不做国内商店/企业 flavor：

| 场景 | 33+ 精确闹钟方案 | 说明 |
| --- | --- | --- |
| APK 直发（当前） | `USE_EXACT_ALARM` + `SCHEDULE_EXACT_ALARM(maxSdk 32)` | 自动授予，最稳；无商店审核依赖 |
| Google Play（未来） | 同上 | 以闹钟类核心功能申报；若审核不认可，降级为 `SCHEDULE_EXACT_ALARM`（33+）+ 权限引导 |

> 不做国内商店适配，因此不需要 MiPush/国内厂商 SDK；不依赖 GMS 也能正常响铃，推送若做只考虑 FCM，并在无 GMS 设备降级为轮询。

Manifest 组合（统一，不做 flavor）：

```xml
<uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM"
    android:maxSdkVersion="32" />
<uses-permission android:name="android.permission.USE_EXACT_ALARM" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.VIBRATE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
```

Play 政策：`USE_EXACT_ALARM` 仅限核心功能确实是闹钟/计时器/日历事件提醒的 app；本项目符合。未来上架时需在商店说明中写清用途；国内商店不涉及。

### 10.2 权限能力与撤销处理

统一 `AlarmCapability`：

```kotlin
data class AlarmCapability(
    val exactAlarmAllowed: Boolean,
    val notificationsAllowed: Boolean,
    val fullScreenAllowed: Boolean,
    val canStartAlarmForegroundService: Boolean,
)
```

- `exactAlarmAllowed`：API < 31 为 true；31+ 用 `alarmManager.canScheduleExactAlarms()`。
- `notificationsAllowed`：`NotificationManagerCompat.areNotificationsEnabled()` + 33+ `POST_NOTIFICATIONS`。
- `fullScreenAllowed`：34+ `NotificationManager.canUseFullScreenIntent()`；低于 34 视为 true。
- `canStartAlarmForegroundService`：精确闹钟触发的 FGS 属于豁免场景；仍捕获 `ForegroundServiceStartNotAllowedException`。
- 通知、全屏、精确闹钟是三种独立能力，不合并成一个总开关。

撤销/异常（0.2.3 修订）：

- `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` 是**授予时**发送的广播，**不能当作可靠的撤销通知机制**。收到后只把它当成「权限可能已恢复」的信号：重新检查 `canScheduleExactAlarms()`，确认有效后再重建。
- 每次 app 回到前台重新检查 `AlarmCapability`；每次 `setAlarmClock` 注册前也重新检查并捕获 `SecurityException`。
- API 31–32：`SCHEDULE_EXACT_ALARM` 可被用户撤销；系统可能停止应用并取消未来精确闹钟。撤销通过前台检查/注册前检查发现，发现后显示阻断式提示，不假装闹钟还在。
- API 33+：`USE_EXACT_ALARM` 自动授予且用户不可撤销，与 `SCHEDULE_EXACT_ALARM` 行为不同；不依赖撤销广播。未来 Google Play 是否接受仍以当时政策和审核结果为准。
- `setAlarmClock` 必须捕获 `SecurityException`，中止事务，保留旧计划，不能静默降级成不精确闹钟。
- 不能仅通过 Manifest 声明就认为权限可用。

### 10.3 版本行为差异

- **Android 12/12L**：`SCHEDULE_EXACT_ALARM` 需要用户手动授予；未授予时 `setAlarmClock` 抛 `SecurityException`。
- **Android 13**：`POST_NOTIFICATIONS` 运行时权限；`USE_EXACT_ALARM` 自动授予。
- **Android 14**：`USE_FULL_SCREEN_INTENT` 默认只给闹钟/来电类 app；用户可关闭；用 `NotificationManager.canUseFullScreenIntent()` 检查。FGS 必须声明类型并使用对应权限；响铃统一使用 `mediaPlayback`（播放闹钟音频）。
- **Android 15**：FGS 必须声明类型；响铃仍用 `mediaPlayback`；精确闹钟启动 FGS 不受后台限制（API 34+ 仍需真机验证）。
- **Android 16/17**：后台音频收紧；「有精确闹钟权限 + 使用 `USAGE_ALARM` 音频」是官方认可的合规路径（Android 17 behavior changes 明确列出）。不要用常驻前台服务/无障碍服务保活。

### 10.4 小米/MIUI/HyperOS 引导

需要的系统设置（名称因版本略有差异）：

1. **自启动**：允许 app 自启动（否则重启后 `BOOT_COMPLETED` 可能不送达）。
2. **省电策略**：设为「无限制」（否则后台同步/响铃可能被限制）。
3. **锁定后台**：在最近任务里下拉/长按锁定 app，防止一键清理。
4. **后台弹出界面**：允许锁屏/后台弹出响铃界面。
5. **锁屏显示**：允许锁屏显示通知/界面。
6. **通知权限**：允许通知，闹钟 channel 重要性设为「紧急/允许打扰」。

实现方式：

- 优先用官方/厂商公开 Intent 直达对应设置页；用 `try/catch (ActivityNotFoundException)` 兜底到应用详情页。
- 已知 MIUI 组件（可能随版本变化，必须兜底）：
  - `miui.intent.action.OP_AUTO_START` + `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`
  - `miui.intent.action.APP_PERM_EDITOR` + `com.miui.securitycenter/com.miui.permcenter.permissions.PermissionsEditorActivity`（`extra_pkgname`）
- 不要假设组件一定存在；找不到就展示图文步骤，并跳转 `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`。
- 引导页可「跳过」，但首页保留警告卡片。

### 10.5 force-stop 与「保活」的边界

- 用户在系统设置里「强行停止」app，Android 会取消该 app 的所有 alarm，并阻止广播/推送，直到用户再次打开 app。**任何保活、推送、前台服务都绕不过这个限制**。
- 一键清理/省电清理是否等价于 force-stop 因 ROM 而异；锁定后台、关闭省电限制能降低概率，但不能保证。
- 应对：
  - 每次打开 app 全量对账并重建；
  - 首页检测「计划时间已过但没有任何调度记录」时提示「闹钟可能被系统清理，已重新配置」；
  - 不向用户承诺「绝对不被杀」，只承诺「系统允许的范围内最可靠」。
- 不建议：常驻前台服务、无障碍服务、伪装播放器、频繁自启——费电、违反商店政策、实际仍可能被杀。

### 10.6 电池优化

- 精确闹钟本身不受 Doze 影响，**不需要**为了响铃强行申请电池白名单。
- 默认不申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`；仅当用户反馈「同步/响铃界面被限制」时，引导到电池优化设置，由用户主动操作。
- Play 上该权限受政策限制；企业分发可酌情使用。
- 不要静默申请；用设置页 + 说明。

---

## 11. 本地存储

```text
filesDir/
  schedule/
    2027.json              # 单年度规范化快照
    2028.json
    meta-2027.json         # version/etag/lastSync/sourceName
    meta-2028.json
  plan/
    state.json             # 唯一权威：committedPlan + occurrences + committedTransactionId + generation
    transaction.json       # 未完成调度事务（正常时不存在）
  alarms/
    interval.json          # 自定义循环闹钟
  overrides/
    overrides.json         # 手动改班/请假
  ringing/
    state.json             # 可选：当前活跃响铃服务心跳/标记（持久状态在 plan/state.json）
```

- 所有 JSON 用 `kotlinx.serialization`，`ignoreUnknownKeys = true`，`schemaVersion` 显式迁移。
- 写文件用 `AtomicFile`（写临时文件 → fsync → rename），避免断电写坏。
- **排班快照、调度状态、事务日志必须分开存储**；其中 `committedPlan` 与 `occurrences` **必须放在同一个 `plan/state.json` 原子提交**，不能再分成两个文件（0.2.5 修订）：
  - 快照更新不应覆盖 occurrence 状态；
  - 事务日志写坏不应导致排班快照或 `state.json` 丢失；
  - `state.json` 损坏时从 `transaction.json`/已注册记录恢复并提示；无事务且 `state.json` 损坏则触发全量重建与提示。
- 设置用 `DataStore<Preferences>`：班组、启用的班次类型、提前量、铃声 URI、震动、稍后分钟数、同步地址、app key、时区、同步周期。
- 自定义铃声用 `ACTION_OPEN_DOCUMENT` + `takePersistableUriPermission`，不申请 `READ_MEDIA_AUDIO`。
- **为什么不用 Room**：排班快照整体读写，自定义闹钟数量个位数，JSON/DataStore 足够；避免 KSP 与 AGP 9 内置 Kotlin 的版本适配。若以后要做历史查询/多表关联，再迁移 Room。
- 迁移：`schemaVersion` 升级时按版本逐级迁移；无法识别的新版本拒绝覆盖，保留旧数据并提示升级 app。

---

## 12. UI / UX

### 12.1 页面

| 页面 | 内容 |
| --- | --- |
| 引导 | 选班组（1–5）→ 确认班次时间/提前量 → 权限检查 → 首次同步 |
| 首页 | 下次闹钟大卡片、倒计时、班次说明、数据版本/最后同步、健康状态、警告卡片、手动刷新 |
| 排班 | 月历网格（我的班组）、班次颜色/图例、点击某天看详情、跨日夜班连接显示、常白班 08:00–17:00 标识、`学` 显示为不设闹钟 |
| 自定义 | 循环闹钟列表、新建/编辑（每 N 天、锚点、时间、铃声、稍后） |
| 响铃 | 全屏、时间、班次、关闭/稍后、音量键、可选数学题 |
| 设置 | 班组、班次开关/提前量/铃声、稍后时长、时区、同步周期/地址、权限与 OEM 引导、数据导入导出、关于 |

### 12.2 跨日夜班的表达

排班网格里 `中` 和 `夜` 用同一种「夜班」色，并在两格之间画连接线/同色边框；点击任一天显示：

```text
夜班（跨日）
1月2日 周六 22:00 – 1月3日 周日 08:00
闹钟：1月2日 20:45（提前 75 分钟）
表内代码：1月2日 中 + 1月3日 夜
```

首页下次闹钟也按「班次块」表达，不按单元格：

```text
下次闹钟
1月2日 周六 20:45
夜班 · 22:00–次日 08:00
还有 3 小时 12 分
```

### 12.3 错误/空状态

- 无排班表：`还没有同步排班表` + 输入服务器地址/重试。
- 表未开始：`2027 年排班表将从 1 月 1 日起生效`。
- 缺下一年：`2028 年排班表尚未发布，1 月 1 日后的闹钟暂不可用`。
- 校验失败：`排班表格式有误，已保留上一版；请联系管理员` + 详情。
- 未知代码：`排班表包含新班次代码（xxx），当前版本无法识别；已保留上一版`。
- 离线：`离线，使用 v2 数据（2 天前同步）`。
- 权限缺失：逐项卡片 + 一键跳转。
- 精确闹钟权限被撤销：阻断式提示，说明闹钟不会响，引导重新授予。
- 调度事务失败：`闹钟配置未完成，正在重试` + 重试按钮。
- force-stop 提示：`系统清理过 app，闹钟可能已被取消；已为你重新配置`。
- 响铃被中断：`上一次闹钟被系统中断，已标记为错过`。
- 排班缺口：列出缺失日期范围，不把「没有闹钟」误显示为「休息」。

### 12.4 可靠性状态卡片

首页固定展示一组「闹钟健康」状态，而不是只藏在设置里：

| 项 | 正常 | 异常 |
| --- | --- | --- |
| 精确闹钟 | 已授权 | 未授权/被撤销（红） |
| 通知 | 已开启 | 关闭（黄/红） |
| 全屏通知 | 可用 | 关闭（黄） |
| 闹钟音量/DND | 可闻 | 音量为 0 / DND 阻断（黄/红） |
| 注册完整性 | 应有与实际注册一致 | 缺失/多余（黄/红，按 6.7 两层判断） |
| 排班数据 | 覆盖窗口 | 缺年度/缺口（黄/红） |
| 同步 | 24h 内成功 | 超过 48h（黄） |
| 小米后台设置 | 已设置/已跳过 | 未设置（黄） |

### 12.5 可访问性

- 大字号、强对比、TalkBack 标签；响铃界面适配色弱/视力不佳。
- 按钮最小 56dp；关闭/稍后不依赖精确滑动。
- 夜间模式；响铃界面不跟随系统深色导致对比不足。

---

## 13. 测试策略

### 13.1 服务端

- 解析器 fixture：测试中由已入库的 `app/src/main/assets/schedules/2027.json` 动态生成 2027 工作簿（仓库不保存原始排班 Excel）；断言 12 个月、5 班组、365 天、代码计数（白/中/夜各 365，休 362，息 247，常 61，学 60）、无空值。
- 2026-12 补充 fixture（`data/2026-12.json`）：断言 31 天、5 班组、155 格；白/中/夜/休各 31、息 18、常 8、学 5；4班 12-31 `中` 与 2027-01-01 `夜` 衔接。
- 跨日校验：364 对 `中→夜`，年初/年末边界。
- 校验失败：缺天、未知代码、重复班组、月份不符、非 xlsx、超大文件。
- API：预览/发布/回滚、ETag/304、鉴权、部分月份合并、revision 递增。
- merge 基线：预览后 latest 被其他发布改变 → publish 409；无基础版本时 merge 部分月份 → 422。
- 工具：Node 内置 test runner + Miniflare（KV/R2 本地模拟）；测试不保存原始排班 Excel。

### 13.2 App 单元测试

- `ShiftBlockBuilder`：
  - 白 D → DAY D 08:00–22:00
  - 中 D + 夜 D+1 → 一个 NIGHT D 22:00–D+1 08:00
  - 孤立 `夜` D（年界，前一日中不在表内）→ 反推 D-1 的中班，生成 NIGHT D-1 22:00–D 08:00
  - 中 D（无次日夜）→ NIGHT D 22:00–D+1 08:00
  - 月末/年末连接
  - 休/息不生成
  - 常按配置生成；`学` 不生成闹钟
  - `startDate` / `endDate` / `sourceDates` 正确
- `AlarmPlanBuilder`：
  - 提前量、窗口、过去时间过滤、去重
  - 自定义每 N 天在 30 天窗口内全部生成
  - 跨年：2027-12-20 窗口需要 2028 数据
  - 缺 2028 快照：2027 部分正常，产生 CoverageGap，不取消 2027 闹钟
  - 2026-12 + 2027 跨年：4班 2026-12-31 `中` → 闹钟 2026-12-31 20:45，2027-01-01 `夜` 不单独生成；5班 2027-01-01 `中` → 2027-01-01 20:45；1班 2027-01-01 `白` → 2027-01-01 06:45
  - 2026 只有 12 月快照：缺失的 1–11 月作为 CoverageGap，不崩溃
- 调度事务：
  - 新增/更新/删除 diff 正确
  - 注入第 N 个注册失败 → 旧计划保留，事务 FAILED
  - 崩溃后重放事务 → 不重复、不遗漏
  - 即将响的旧闹钟在新注册成功前不被取消
- Receiver：
  - 正常触发 → RINGING + 启动服务
  - 不存在/已取消/已关闭 → 不响
  - payloadHash 不匹配 → 不响
  - 超过 15 分钟迟到 → MISSED，不突然播放
  - 重复投递 → 只响一次
- 权限：`AlarmCapability` 组合、SecurityException、撤销后重建。
- 设置/迁移：JSON 解析、未知字段、schemaVersion 升级、损坏文件回退。
- 时区：Asia/Shanghai 固定；设备时区改变不改变绝对时刻。
- 工具：JUnit 4 + Robolectric 4.18.1 + Turbine 1.2.1；`Clock`/`ZoneId` 注入。

### 13.3 设备测试矩阵

| 场景 | 预期 |
| --- | --- |
| 设 2 分钟后闹钟，锁屏 | 全屏/通知响铃，音频 + 震动 |
| 结束 app 进程（非 force-stop） | Receiver 仍触发，Service 启动 |
| Doze（`adb shell dumpsys deviceidle force-idle`） | 精确闹钟仍触发 |
| 飞行模式 | 本地闹钟不受影响 |
| 重启（未 force-stop） | 解锁后 1 分钟内重建未来 30 天 |
| 系统设置里 force-stop 后打开 app | 首页提示并重建 |
| 精确闹钟权限撤销/恢复 | 撤销后提示；恢复后自动重建 |
| 调度中途杀进程 | 重启后事务重放，最终一致 |
| 同步恰逢响铃时刻 | 不取消、不漏响 |
| 未来年度缺失 | 当前年度闹钟正常，显示缺口 |
| WorkManager 延迟数天 | 仍有足够未来闹钟；不足时提示 |
| 同时两个闹钟 | 依次响铃，不叠加音频 |
| 稍后提醒 | 只响一次，原周期不变 |
| 系统时间向前/向后调整 | 无重复、无漏响 |
| 时区改变 | 仍按北京时间 |
| 通知权限关闭 | 音频/界面降级行为可识别 |
| 全屏通知权限关闭 | 锁屏降级行为可识别 |
| DND / 闹钟音量为 0 | 能识别并提示 |
| 自定义铃声文件失效 | 回退默认铃声 |
| 排班表部分更新 | 不覆盖其他月份；baseRevision 冲突被拒 |
| 小米后台清理 | 能识别计划丢失并提示 |
| 跨年 2026-12-31 4班 `中` | 2026-12-31 20:45 响；2027-01-01 `夜` 不单独设闹钟 |
| Xiaomi 12X / Android 13 / HyperOS | `POST_NOTIFICATIONS`、`USE_EXACT_ALARM`、后台冷启动响铃、全屏通知拉起 `AlarmActivity` + `ACTION_PROMOTE` 进入前台已验证；安全锁屏（亮屏锁屏与息屏）响铃页直接覆盖锁屏并可在不解锁时关闭已验证；Doze/重启待验证 |
| API 34+（待补设备） | `USE_FULL_SCREEN_INTENT` 可关闭降级、`mediaPlayback` FGS 合法启动与结束通过 |

### 13.4 精确闹钟 Spike（编码早期必做）

在投入 UI/服务端前，先做一个最小 Demo 验证目标手机的系统链路：

1. 设置 2 分钟后响铃。
2. 锁屏。
3. 结束 app 进程（不是强行停止）。
4. 进入 Doze。
5. 验证 `AlarmReceiver` 是否触发。
6. 验证前台服务是否成功启动。
7. 验证音频是否正常播放。
8. 验证关闭和稍后提醒。

结果记录到 `docs/SPIKE.md`（设备型号、ROM、权限、结果、失败现象）。如果这条链路不成立，先解决问题，再投入其他模块。

### 13.5 构建/安装命令

```bash
# 构建（项目内 Gradle 缓存）
GRADLE_USER_HOME="$PWD/.gradle-home" ./gradlew :app:assembleDebug

# 安装/启动
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n top.jorinedu.alarmclock/.MainActivity

# 查看 alarm 调度
adb shell dumpsys alarm | grep -A 5 top.jorinedu.alarmclock

# Doze 测试
adb shell dumpsys deviceidle force-idle
adb shell dumpsys deviceidle unforce
```

**设备现状**：Redmi Note 8（Android 11 / API 30）+ Xiaomi 12X（Android 13 / HyperOS / API 33）已具备，可覆盖基础 AlarmManager、Doze、重启、后台响铃，以及 API 33 的通知权限、精确闹钟与 HyperOS 后台设置。仍缺一台 API 34+ 真机（或云真机）验证 `USE_FULL_SCREEN_INTENT` 可关闭、FGS 类型限制等 Android 14+ 行为。

### 13.6 电池与后台资源测试对照条件

- 安装 App 前先记录设备待机基线；测试前执行 `adb shell dumpsys batterystats --reset`。
- 对照组（未安装/未配置）与实验组（安装并建立完整 30 天闹钟）尽量保持相同电量区间、网络状态、屏幕状态和待机时长。
- 分别记录 **24 小时**和 **72 小时**结果，不要只做一次短测。
- 记录实际闹钟触发次数，避免两组唤醒次数不同导致对比失真。
- 分别统计应用自身耗电、系统唤醒/CPU、音频播放期间耗电、WakeLock 持有时间与后台任务执行次数。
- 使用 `adb shell dumpsys batterystats` + Battery Historian + WakeLock 日志定位原因；不要只比较系统设置里的 App 电量百分比。
- 两台设备（Redmi Note 8、Xiaomi 12X）分别记录，结果纳入 M5-10 可靠性报告。

---

## 14. 里程碑

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| M0 | 项目骨架 + 精确闹钟 Spike | `assembleDebug`；2 分钟闹钟在锁屏/Doze/杀进程后响；结果记录 |
| M1 | 数据格式、Worker 解析/校验/预览/发布、fixture 测试 | 上传真实表 → 规范化 JSON；错误表被拒；merge 基线冲突被拒 |
| M2 | 多年度领域模型、班次块、计划算法、排班 UI | 单元测试覆盖跨日夜班/跨年；月历正确 |
| M3 | 调度事务、Reconciler、Receiver/Service/Activity、权限、响铃状态 | 锁屏/Doze/重启/权限撤销/事务中断实测 |
| M4 | 多年度同步客户端、WorkManager 12h、更新 diff/通知 | 上传新表 → app 自动重排；缺下一年不丢当前闹钟 |
| M5 | 自定义每 N 天、覆盖、设置、OEM 引导、测试完善 | 功能闭环 + 设备矩阵 |
| M6（可选） | 推送、发布签名、商店/企业分发、监控 | 真推送可用或明确不做 |

**工期说明**：M0–M5 的初步实现约 10–15 天，但这只是开发顺利时的编码时间，**不包括**国产 ROM 测试、权限矩阵、异常恢复、电池测试和返工。可靠性验收需要单独预留时间，不能把编码完成当作可交付。

详细任务见 [TASKS.md](TASKS.md)。

---

## 15. 风险与开放问题

### 15.1 风险

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 提前量配置错误 | 闹钟时间不符预期 | 默认 75 分钟，用户可覆盖；单元测试锁定 |
| FGS 类型 / ROM 后台限制 | Android 14+ 响铃服务启动失败或 HyperOS 拒绝后台 `startForeground` | 统一 `mediaPlayback` + `FOREGROUND_SERVICE_MEDIA_PLAYBACK`；被 ROM 拒绝时靠全屏通知拉起 `AlarmActivity` 后 `ACTION_PROMOTE` 进入前台；保留普通通知兜底；API 34+ 实测 |
| 参数变化覆盖旧 PendingIntent | 注册失败后旧闹钟失效 | `registrationId` 与 `occurrenceId` 分离，新注册全部成功后才取消旧注册 |
| Receiver 主线程 IO | 响应慢/ANR | `goAsync` 异步处理 + 互斥 + FGS 启动失败补偿 |
| 年界孤立 `夜` 处理错 | 跨年首日漏闹钟 | 用孤立 `夜` 反推前一日 `中`；单元测试锁定；中+夜语义已确认 |
| 表格格式变化 | 解析失败/错行 | 动态定位、严格校验、预览 diff、回滚 |
| 未知班次代码 | 漏闹钟 | 服务端拒绝发布；客户端拒绝应用 |
| Cloudflare 国内访问不稳 | 同步失败 | 自有域名已具备；移动网络实测；缓存；`baseUrl` 可配置 |
| 推送覆盖不全 | 更新通知延迟 | 第一版轮询；未来仅 FCM，无 GMS 设备降级轮询；推送不作为唯一信号 |
| 跨年缺表 | 12/31 后无闹钟 | 多年度快照；首页警告；管理员提前发布下一年 |
| 电池/音频策略 | 响铃被静音 | 检查音量/通知权限；震动兜底；引导 |
| force-stop/OEM 清理 | 漏响 | 权限引导、每日维护、打开 app 对账；明确能力边界 |
| 调度事务中断 | 新旧计划不一致 | 事务日志 + 幂等重放 + Reconciler |
| 全局 generation 误杀 | 有效闹钟被丢弃 | 逐 occurrence 校验；generation 仅诊断 |
| API 34+ 缺口 | 全屏/FGS 类型行为漏测 | 已有 API 30 + API 33（HyperOS）真机；34+ 需补测 |
| 未来 Google Play 政策 | 上架被拒 | 严格按闹钟类目申报 `USE_EXACT_ALARM`；当前 APK 直发不受商店审核限制 |

### 15.2 剩余需确认

1. 对于未提供前一年度快照的年份，是否接受「孤立 `夜` 反推前一日 `中`」的兜底（2026-12 已提供，2027-01-01 4班不再需要推断）。
2. 员工是否固定一个班组？是否需要支持一人多班组/代班？
3. Cloudflare 是否购买 Workers Paid（xlsx 解析 CPU）？目标网络实测延迟。
4. 排班表 API 是否需要访问控制？数据敏感度如何？（默认公开读取）
5. 是否有 API 34+ 设备？目前只有 API 30 + API 33。
6. App 显示名、包名、图标、Google Play 隐私政策与商店说明文案。

> 「每 N 天」自定义闹钟和请假/换班手动覆盖已纳入 M5 正式开发计划，不再作为开放问题。

---

## 16. 参考资料

- Android 精确闹钟指南：<https://developer.android.com/training/scheduling/alarms>
- Android 14 精确闹钟权限变化：<https://developer.android.com/about/versions/14/changes/schedule-exact-alarms>
- Android 14 全屏 Intent 限制：<https://developer.android.com/about/versions/14/behavior-changes-14>
- Android 15 FGS 类型：<https://developer.android.com/about/versions/15/behavior-changes-15>
- Android 前台服务类型（`mediaPlayback` / 权限）：<https://developer.android.com/develop/background-work/services/fgs/service-types>
- Android 17 后台音频收紧：<https://developer.android.com/about/versions/17/behavior-changes-17>
- 后台启动 FGS 限制：<https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start>
- WorkManager 指南：<https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work>
- Google Play 敏感权限政策（USE_EXACT_ALARM / USE_FULL_SCREEN_INTENT）：<https://support.google.com/googleplay/android-developer/answer/16558241>
- Cloudflare Workers：<https://developers.cloudflare.com/workers/>
- Cloudflare KV：<https://developers.cloudflare.com/kv/>
- Cloudflare R2：<https://developers.cloudflare.com/r2/>
