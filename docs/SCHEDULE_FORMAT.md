# 排班数据格式与解析约定

| 项 | 值 |
| --- | --- |
| 版本 | 0.2.5（评审修订） |
| 日期 | 2026-12-15 |
| 关联 | [架构设计](ARCHITECTURE.md) · [任务拆分](TASKS.md) |

0.2.2 口径定稿：`常` = 常白班 08:00–17:00，默认开启；默认提前量 75 分钟，用户可覆盖；`学` 不设闹钟，按 `REST` 处理；闹钟只由 `中` 生成，`夜` 不独立设闹钟。

0.2.3 修订：客户端以 `Map<String, ShiftTemplate>` 解析模板键再映射 `ShiftKind`；发布先写不可变历史版本与 R2，最后更新 `latest` 指针；读取接口默认公开，不强制 App Key。

0.2.4 补充：新增 2026 年 12 月图片转录数据（`data/2026-12.json`、`docs/2026-12.md`）；2026 年作为边界年份允许只包含 12 月的部分快照，缺失月份作为 `CoverageGap`。

0.2.5 修订：2026-12 统一为标准 `ScheduleSnapshot`（`months` 仅含 12 月 + `coverage` 字段）；缺口分为 `YEAR_MISSING` / `MONTH_MISSING` / `TEAM_DATA_MISSING` / `DATA_INVALID`；明确 KV 发布并发边界（单管理员 + 单发布流程，不是原子 CAS）。

本文定义企业 Excel 排班表 → Cloudflare Worker 规范化 JSON → Android app 的数据契约。

- 服务端只输出本文定义的 JSON；app 不解析 Excel。
- JSON 是**完整快照**：即使本次只上传部分月份，发布时也会合并成完整年份再下发。
- 所有日期是工厂当地日期，时区固定 `Asia/Shanghai`。

---

## 1. 源 Excel 布局

样板文件：`2027年金陵石化四班二倒扩大试点排班表 (2).xlsx`

### 1.1 工作表

- 优先读取名为 `调整后` 的工作表；不存在则读第一张表。
- 当前文件只有一张表 `调整后`。

### 1.2 行结构

```text
第 1 行     标题：2027年金陵石化四班二倒扩大试点排班表
第 2 行     日期表头：A=日期, C..AG=1..31, AH..AN=节假日名称, AO=合计
第 3 行     1班：A=1月（合并 A3:A7）, B=1班, C..AG=每日代码
第 4 行     2班
第 5 行     3班
第 6 行     4班
第 7 行     5班
第 8 行     下个月日期表头
...         重复 12 个月
第 75 行    备注：白 8：00-22：00，中 22：00-24：00，夜 0：00-8：00，
            休 倒班期间大休，息 轮空休息，学 每月学习，具体日期可由运行部安排
```

### 1.3 列映射

| 列 | 含义 |
| --- | --- |
| A | 月份标签（合并单元格，取左上角）或 `日期` |
| B | 班组名（`1班`…`5班`） |
| C–Z | 1–24 日 |
| AA–AG | 25–31 日 |
| AH–AN | 节假日名称（元旦/春节/清明/五一/端午/中秋/十一）及加班工时 |
| AO | 合计工时 |

**解析时只使用 C–AG 的班次代码；AH–AO 一律忽略。**

### 1.4 合并单元格

- `A3:A7` 这类月份合并：只读左上角 A3。
- `AE9:AG13` 这类排版合并：忽略；不要依赖合并区域判断班次。
- 班组名和每日代码不在合并区域内。

### 1.5 班次代码

| 代码 | 含义 | 时间（表尾备注） | 是否生成闹钟 |
| --- | --- | --- | --- |
| 白 | 白班 | 08:00–22:00 | 是（默认） |
| 中 | 中班，连续夜班前半段 | 22:00–24:00 | 闹钟只由 `中` 生成；与次日 `夜` 组成同一班次块 |
| 夜 | 夜班后半段 | 00:00–08:00 | 与前一日的 `中` 组成夜班块 |
| 休 | 倒班期间大休 | — | 否 |
| 息 | 轮空休息 | — | 否 |
| 学 | 每月学习 | 不设闹钟（业务确认不予考虑） | 否，按 `REST` 处理 |
| 常 | 常白班 08:00–17:00 | 08:00–17:00（已确认） | 默认开启；闹钟 06:45 |

> `中` + `夜` 是**一个跨日班**：D 日 22:00 – D+1 日 08:00。详见架构文档第 3.3 节。

---

## 2. 规范化 JSON Schema

### 2.1 顶层

```json
{
  "schemaVersion": 1,
  "year": 2027,
  "revision": 3,
  "version": "sha256:6f1c2a...e2",
  "updatedAt": "2026-12-15T04:00:00Z",
  "source": {
    "fileName": "2027年金陵石化四班二倒扩大试点排班表 (2).xlsx",
    "sha256": "9a0b...ff",
    "sheet": "调整后",
    "note": "白 8：00-22：00，中 22：00-24：00，夜 0：00-8：00，..."
  },
  "teams": ["1班", "2班", "3班", "4班", "5班"],
  "coverage": {
    "availableMonths": [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12],
    "missingMonths": [],
    "complete": true
  },
  "shiftTemplates": { "...": "见 2.3" },
  "months": [ "...": "见 2.4" ]
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `schemaVersion` | int | 当前为 1；app 遇到更高 major 版本拒绝应用 |
| `year` | int | 排班年份；与标题中的年份一致 |
| `revision` | int | 从 1 开始单调递增；每次发布 +1 |
| `version` | string | 规范化内容哈希，`sha256:` 前缀；ETag 使用 |
| `updatedAt` | string | 服务端发布时间，ISO 8601 UTC |
| `source.fileName` | string | 原始文件名，仅审计/显示 |
| `source.sha256` | string | 原始 xlsx/来源哈希 |
| `source.sheet` | string | 实际读取的工作表（图片补充可为空） |
| `source.note` | string | 表尾备注或来源说明原文（可空） |
| `teams` | string[] | 班组顺序；当前固定 5 个 |
| `coverage.availableMonths` | int[] | 实际包含的月份，升序 |
| `coverage.missingMonths` | int[] | 缺失月份；完整年份为空数组 |
| `coverage.complete` | bool | `availableMonths == 1..12` 时为 true；2026-12 补充快照为 false |
| `shiftTemplates` | object | 班次类型模板，见 2.3 |
| `months` | object[] | 实际包含的月份，升序；完整年份 1–12 月，边界补充快照可只有部分月份（见 2.7） |

> **唯一格式（0.2.5 定稿）**：无论是完整年份还是 2026-12 边界补充，都使用标准 `ScheduleSnapshot`；`data/2026-12.json` 也是标准快照，只是 `months` 只有 12 月且 `coverage.complete=false`。客户端不需要维护第二套解析格式。

### 2.2 版本与哈希

- `version` 的哈希输入：对 `{schemaVersion, year, teams, coverage, shiftTemplates, months}` 做规范化 JSON（键排序、无空白、UTF-8）后 SHA-256。
- 不把 `revision`、`updatedAt`、`source` 计入哈希；同一份排班内容重复上传时 `version` 不变，`revision` 不递增（返回 `unchanged: true`）。
- ETag = `"<version>"`，强校验；app 用 `If-None-Match`。
- `revision` 用于版本列表/回滚/审计；`version` 用于内容比较和缓存。

### 2.3 班次模板

```json
{
  "DAY": {
    "codes": ["白"],
    "start": "08:00",
    "end": "22:00",
    "endDayOffset": 0,
    "defaultLeadMinutes": 75,
    "defaultEnabled": true
  },
  "NIGHT": {
    "codes": ["中", "夜"],
    "start": "22:00",
    "end": "08:00",
    "endDayOffset": 1,
    "defaultLeadMinutes": 75,
    "defaultEnabled": true
  },
  "REGULAR": {
    "codes": ["常"],
    "start": "08:00",
    "end": "17:00",
    "endDayOffset": 0,
    "defaultLeadMinutes": 75,
    "defaultEnabled": true,
    "note": "常白班 08:00–17:00，默认开启"
  },
  "REST": {
    "codes": ["休", "息", "学"],
    "defaultEnabled": false
  }
}
```

约定：

- 键是 `ShiftKind`：`DAY` / `NIGHT` / `REGULAR` / `REST`（无 `STUDY`）。
- 客户端应先把 `shiftTemplates` 解析为 `Map<String, ShiftTemplate>`，再把已知键映射为 `ShiftKind`；不能直接把 JSON 对象键反序列化为枚举，否则未来新增未知模板键会在反序列化阶段失败。
- `NIGHT.start = 22:00` 指夜班块开始（`中` 的日期 D 22:00）；`end = 08:00` 且 `endDayOffset = 1` 指次日 08:00。
- `NIGHT.codes` 包含 `中` 和 `夜`，但闹钟只由 `中` 生成；`夜` 不单独设闹钟。仅年界孤立 `夜` 用于反推缺失的 `中`。
- `defaultLeadMinutes` 是默认提前量，用户可在 app 内覆盖。
- `defaultEnabled` 是默认开关，用户可覆盖；**`REGULAR` 常白班时间已确认，默认 `true`**；`学` 业务确认不设闹钟，永不启用。
- 服务端可以新增未知 `ShiftKind`；app 忽略未知键并保留原始 JSON，不崩溃。
- **未知班次代码是硬错误**：服务端拒绝发布；app 拒绝应用整个快照并保留旧版本，不得把未知代码当作 `REST` 静默忽略。只有白名单内的 `休`/`息`/`学` 才是非工作代码，其中 `学` 按业务决定不设闹钟。
- 未知的非关键扩展字段可以忽略；未知的**班次代码**不能忽略。

### 2.4 月份与每日代码

```json
{
  "month": 1,
  "daysInMonth": 31,
  "shifts": {
    "1班": ["白","中","夜","休","白","中","夜","休","息","息","息","学",
            "白","中","夜","休","白","中","夜","休","白","中","夜","休",
            "白","中","夜","休","白","中","夜"],
    "2班": ["休","白","中","夜","休","白","中","夜","休","白","中","夜",
            "休","学","息","息","息","白","中","夜","休","白","中","夜",
            "休","白","中","夜","休","白","中"],
    "3班": ["息","息","息","白","中","夜","休","学","白","中","夜","休",
            "息","白","中","夜","休","息","白","中","夜","休","息","息",
            "常","常","常","常","常","息","息"],
    "4班": ["夜","休","白","中","夜","休","白","中","夜","休","白","中",
            "夜","休","白","中","夜","休","息","息","息","学","白","中",
            "夜","休","白","中","夜","休","白"],
    "5班": ["中","夜","休","息","息","息","学","白","中","夜","休","白",
            "中","夜","休","白","中","夜","休","白","中","夜","休","白",
            "中","夜","休","白","中","夜","休"]
  }
}
```

约定：

- `shifts` 的 key 必须覆盖 `teams` 中的每个班组。
- 数组长度必须等于 `daysInMonth`；index 0 = 1 日。
- 不允许 `null`/空字符串；未知代码在服务端校验阶段拒绝（未来扩展需同步更新白名单）。
- 月份数组必须按 month 升序；完整年份（`coverage.complete=true`）必须 1–12 月齐全；边界补充快照（`coverage.complete=false`）允许只包含部分月份，但 `coverage.availableMonths` 必须与实际 `months` 完全一致。
- 跨月/跨年由 app 拼接班组序列，不要求服务端生成块。

### 2.5 节假日

源表 AH–AN 是节假日名称 + 加班工时，不是班次。第一版**不进入 JSON**。

如果以后要在 UI 显示节假日，可加可选字段：

```json
"holidays": [
  { "date": "2027-01-01", "name": "元旦" }
]
```

第一版不解析；不要用它影响闹钟。

### 2.6 多年度快照

- 每个年度是**独立快照**：`year` 字段只描述该年，不允许在一个 JSON 里混排两个年度。
- 服务端按年度存储、按年度发布：`schedule:latest:2027`、`schedule:latest:2028`。
- app 本地同时保存多个年度文件：`2027.json`、`2028.json`。
- 领域层按日期查询：30 天窗口跨年时，从两个年度快照拼接班组序列；仓库层负责边界，UI 不直接拼 JSON。
- 下一年度未发布时，已有年度的数据照常使用；缺失日期记录 `CoverageGap` 并提示，**不因为缺下一年而取消当前年度已建立的闹钟**。
- `revision`/`version`/`ETag` 都是**按年度独立**的，不能跨年度比较。
- 边界年份快照可以是 `coverage.complete=false` 的标准快照（例如 2026 年只有 12 月）。仓库层必须区分四种缺口，不能全部折叠成一个 `CoverageGap`：

| GapKind | 含义 | 处理 |
| --- | --- | --- |
| `YEAR_MISSING` | 该年度快照不存在 | 提示缺年度；窗口内该段不生成闹钟；保留其他年度已有闹钟 |
| `MONTH_MISSING` | 年份快照存在，但某月缺失 | 提示具体缺失月份；该月按缺口处理 |
| `TEAM_DATA_MISSING` | 月份存在，但该班组数据缺失 | 提示班组/月份数据不完整；不当作休息 |
| `DATA_INVALID` | 格式错误或排班矛盾（如年中 `夜` 前一日非 `中`） | 拒绝该份数据/标记异常；保留旧快照，不静默生成异常闹钟 |

### 2.7 边界月份补充快照（2026-12）

2026-12 数据来自图片 `1797314401860.jpg`，已转录为**标准 `ScheduleSnapshot`** 文件 `data/2026-12.json`（`months` 只含 12 月，`coverage` 如下）与 `docs/2026-12.md`：

```json
"coverage": {
  "availableMonths": [12],
  "missingMonths": [1,2,3,4,5,6,7,8,9,10,11],
  "complete": false
}
```

- 2026 年度允许只包含已知的 12 月，不要求 1–11 月齐全；缺失月份按 `MONTH_MISSING` 处理（通常落在 30 天窗口外），不视为数据错误。
- 2026-12 文件与完整年份共用同一套 `ScheduleSnapshot` schema，客户端不需要第二套解析格式。
- 2027 等完整年度仍要求 1–12 月齐全且 `coverage.complete=true`；普通 Excel 上传的 `replace` 校验规则不变。
- 未来若通过 Worker 发布此类手工数据，可增加 `mode=supplement`（只接受边界月份）或作为初始种子直接写入 `schedule:latest:2026`；第一版先作为本地 fixture/种子使用。
- 2026 年 12 月统计：白 31、中 31、夜 31、休 31、息 18、常 8、学 5，共 155 格。
- 跨年衔接：4班 2026-12-31 `中` + 2027-01-01 `夜`；有了 2026-12 快照后，2027-01-01 4班的闹钟直接由 2026-12-31 的 `中` 生成，不依赖孤立 `夜` 反推。

---

## 3. 解析算法（服务端）

### 3.1 输入

- `.xlsx` 文件（≤ 5 MB）
- 可选 `year`（不传则从标题解析）
- 可选 `mode`：`merge`（默认，允许部分月份）/ `replace`（必须 12 个月）

### 3.2 步骤

```text
1. 读取工作表（优先 "调整后"），得到 rows: unknown[][]（0-based）。
2. 在前 5 行找标题，正则 /(\d{4})\s*年/ 提取年份；与入参 year 比对。
3. 扫描每一行：
   - 若 A 列（index 0）文本 == "日期"：
       header = 该行
       下一行 A 列匹配 /^(\d{1,2})月$/ -> month
       接下来 5 行 B 列匹配 /^\d+班$/ -> team
       对每个 team 行：
         对 header 的 C..AG 列（index 2..32）：
           若 header 值是 1..31 的数字：
             读取该行同列代码；放入 dayMap[day]
       生成该月数组；缺失的 1..daysInMonth 天报错
4. 遇到 A 列以 "备注" 开头的行：保存 note 原文，停止扫描。
5. 校验（见第 4 节）。
6. 规范化输出（见第 2 节）。
```

### 3.3 注意事项

- 不要按固定行号解析；用 `日期` 行和 `N班` 行动态定位。
- 月份标签可能是合并单元格，只有左上角有值；读第一个班组行的 A 列。
- 日期表头可能有 31 列，但 2 月只有 28/29 天；只读取 `1..daysInMonth`，超出部分忽略并 warning。
- 表头数字可能是数字或字符串；统一 `Number()`。
- 单元格代码可能有前后空格；`trim()`。
- 空单元格视为错误（不能静默跳过，否则会漏闹钟）。
- 不要读取公式；读取缓存值。
- 不要执行宏；只接受 `.xlsx`。

### 3.4 备注时间解析（warning）

从备注中提取：

```text
白 8:00-22:00
中 22:00-24:00
夜 0:00-8:00
```

与 `shiftTemplates` 比对：

- 一致：正常。
- 不一致：返回 warning，要求管理员在发布前确认；不自动改模板（避免企业改了时间但 app 未更新）。
- `常`/`学` 未在备注中定义：warning，使用模板默认值（`REGULAR` 08:00–17:00 默认开启；`学` 不设闹钟）。

---

## 4. 校验规则

### 4.1 必须通过（否则 422，不发布）

- 文件是有效 `.xlsx`，≤ 5 MB。
- `schemaVersion = 1`。
- 年份 2020–2100；与标题年份一致（若标题存在）。
- 月份 1–12，不重复；`replace` 模式必须 12 个月；`merge` 模式至少 1 个月。
- `coverage.availableMonths` 必须与实际 `months` 升序列表完全一致；`coverage.missingMonths` 为其余月份；`coverage.complete == (availableMonths == 1..12)`。边界补充快照（如 2026-12）允许 `complete=false`，但只能用于已确认的边界年份种子。
- `merge` 模式必须有明确的合并基线：`baseRevision` 指向已发布版本；没有任何已发布版本时，部分月份上传直接 422。
- `daysInMonth` 与 `year/month` 的日历天数一致（2027-02 = 28，2028-02 = 29）。
- `teams` 非空且不重复；当前要求正好 `1班`…`5班`。
- 每个月份、每个班组、每一天都有代码。
- 代码在允许集合 `{白,中,夜,休,息,学,常}` 内；**未知代码 422，不允许静默降级为休息**。
- 数组长度 = `daysInMonth`；无 null。
- 月份按升序；没有重复日期。
- 不允许同一月份出现两个同名班组。
- **排班矛盾（`DATA_INVALID`）→ 422**：年度中间 `夜` 前一日不是 `中`、`中` 次日不是 `夜`（非年末）、或有前一年度数据时年初首日 `夜` 的前一日明确不是 `中`；不能当作缺数据静默生成闹钟。

### 4.2 warning（可发布，但预览页必须展示）

- 备注时间与模板不一致。
- `常` 未在备注中定义（`REGULAR` 仍使用默认 08:00–17:00 并默认开启）；`学` 不设闹钟。
- 年初首日为 `夜` 且没有前一年度快照：按边界规则推断前一日 `中`，记录 `YEAR_MISSING` 提示（不是数据矛盾）。
- 年末最后一天为 `中` 且次年数据未发布：按已知 `中` 生成，后续快照到达再对账。
- 某天代码数量异常（例如某天没有白/中/夜，或同一天两个白）——需管理员确认，不能静默。
- 月份不足 12 个（merge 模式）。
- 某个 `常` 块不是周一至周五（可能是调休，仅提示）。
- 文件标题年份与文件名不一致。

### 4.3 一致性统计（用于测试/预览）

对样板文件应得到：

| 指标 | 期望 |
| --- | --- |
| 月份数 | 12 |
| 班组数 | 5 |
| 天数 | 365 |
| 白 | 365 |
| 中 | 365 |
| 夜 | 365 |
| 休 | 362 |
| 息 | 247 |
| 常 | 61 |
| 学 | 60 |
| 总单元格 | 1825 |
| `中→夜` 相邻对 | 364（另 1 个年末边界：12-31 4班 中） |
| `→夜` 前一日为 `中` | 364（另 1 个年初边界：01-01 4班 夜） |

任何一项不符，测试失败或预览 warning。

### 4.4 2026-12 补充数据统计

| 指标 | 期望 |
| --- | ---: |
| 月份 | 2026-12 |
| 天数 | 31 |
| 班组 | 5 |
| 白 / 中 / 夜 / 休 | 31 / 31 / 31 / 31 |
| 息 | 18 |
| 常 | 8（5班 12-01..04；3班 12-28..31） |
| 学 | 5（1班 15、2班 17、3班 10、4班 25、5班 11） |
| 总单元格 | 155 |
| 跨年衔接 | 4班 12-31 `中` → 2027-01-01 `夜` |

测试可直接读取 `AlarmClock/data/2026-12.json` 作为 fixture。

---

## 5. API 契约

### 5.1 获取最新快照

```http
GET /api/v1/schedule/latest?year=2027
If-None-Match: "sha256:6f1c2a...e2"
```

- `200`：返回第 2 节完整 JSON。
- `304`：内容未变，无正文。
- `404`：该年份没有排班表。
- `ETag`：`"<version>"`。
- `Cache-Control: public, max-age=60, must-revalidate`。
- 默认公开读取，不强制 App Key；仅当数据变敏感时才考虑 `X-App-Key`（且 APK 内置 key 只能防误扫）。

### 5.2 版本列表

```http
GET /api/v1/schedule/versions?year=2027
```

```json
{
  "year": 2027,
  "versions": [
    { "revision": 3, "version": "sha256:...", "updatedAt": "2026-12-15T04:00:00Z", "note": "12月微调" },
    { "revision": 2, "version": "sha256:...", "updatedAt": "2026-11-20T03:00:00Z", "note": "初始发布" }
  ]
}
```

### 5.3 预览上传

```http
POST /admin/api/schedule/preview
Authorization: Bearer <ADMIN_TOKEN>
Content-Type: multipart/form-data

file=<xlsx>
mode=merge
year=2027
baseRevision=2
```

成功：

```json
{
  "stagedId": "sha256:...",
  "year": 2027,
  "baseRevision": 2,
  "summary": {
    "months": 12,
    "teams": 5,
    "days": 365,
    "counts": { "白": 365, "中": 365, "夜": 365, "休": 362, "息": 247, "常": 61, "学": 60 }
  },
  "warnings": [
    "常未在备注中定义，使用默认 08:00–17:00 且默认开启；学不设闹钟",
    "2027-12-31 4班 中 无次日夜班（年末边界）"
  ],
  "diff": {
    "fromRevision": 2,
    "proposedRevision": 3,
    "summary": { "added": 2, "removed": 1, "changed": 5, "unchanged": 1817 },
    "changes": [
      { "date": "2027-03-01", "team": "1班", "from": "白", "to": "中" }
    ]
  }
}
```

`proposedRevision` 只是预览建议值，真正 revision 在 publish 时分配；若 baseRevision 已变化，publish 返回 409。

失败 `422`：

```json
{
  "error": "VALIDATION_FAILED",
  "message": "排班表校验失败",
  "issues": [
    { "month": 2, "team": "3班", "day": 29, "code": null, "message": "缺少班次代码" },
    { "month": 4, "team": "2班", "day": 31, "code": "?", "message": "未知代码" }
  ]
}
```

### 5.4 发布

```http
POST /admin/api/schedule/publish
Authorization: Bearer <ADMIN_TOKEN>
Content-Type: application/json

{ "stagedId": "sha256:...", "baseRevision": 2, "note": "12月微调" }
```

成功：

```json
{
  "year": 2027,
  "revision": 3,
  "version": "sha256:...",
  "updatedAt": "2026-12-15T04:00:00Z"
}
```

- `merge` 发布必须携带预览时返回的 `baseRevision`；服务端校验 latest revision 未变化，否则返回 `409 BASE_VERSION_CHANGED`，要求重新预览。禁止把不同 revision 的月份拼在一起。
- 写入顺序：先写不可变历史版本键与 R2 原始文件并确认成功，最后才更新 `schedule:latest:<year>` 指针；避免指针指向不存在的版本。
- **并发限制**：`baseRevision` 是应用层乐观检查，不是 KV 的原子 compare-and-swap；两个并发 publish 可能同时通过检查。第一版只允许单管理员、单发布流程；管理页发布按钮提交后禁用；staged 记录消费一次（重复提交返回幂等结果或 409）。需要严格并发保证时改用 D1/Durable Object。
- 发布后最新快照对 Worker 立即可读，但 KV 是最终一致性存储，边缘节点最长约 60 秒才全部更新；不能假设所有设备立即取得新版本。
- 相同内容重复发布：`unchanged: true`，revision 不变。
- 发布失败不覆盖旧版本。

冲突示例：

```json
{
  "error": "BASE_VERSION_CHANGED",
  "message": "预览后已有新版本发布，请重新预览",
  "expectedBaseRevision": 2,
  "currentRevision": 3
}
```

### 5.5 回滚

```http
POST /admin/api/schedule/rollback
Authorization: Bearer <ADMIN_TOKEN>
Content-Type: application/json

{ "year": 2027, "revision": 2, "note": "回滚到 11-20 版本" }
```

回滚生成**新的 revision**（不在历史里原地改），并保留完整历史。

---

## 6. 客户端解析约定

- 使用 `kotlinx.serialization`，`ignoreUnknownKeys = true`；未知 `ShiftKind`（模板键）忽略。
- 先校验 `schemaVersion`：大于当前支持版本 → 拒绝应用，保留旧快照，提示升级 app。
- 先校验结构再落盘；落盘用 `AtomicFile`；成功后才重建闹钟。
- **未知班次代码：拒绝应用整个快照，保留旧快照，提示「数据格式不兼容，请升级 app」；不得当作 `REST`，不得部分应用。**
- `学` 是白名单内的已知代码，按 `REST` 处理：不生成闹钟，不作为可配置班次展示；不视为未知代码错误。
- 月份数组缺失/重复：拒绝应用。
- 多年度：按年度分别校验、分别落盘；某一年失败不影响其他年度已保存的快照，但调度窗口内缺数据要显示 `CoverageGap`。
- 时区：`ZoneId.of("Asia/Shanghai")`；`updatedAt` 只用于显示，不参与计算。
- `version` 保存为 ETag；下次请求带上，按年度独立保存。
- 如果服务端新增字段，app 忽略；不要因为未知字段拒绝。

---

## 7. 未来扩展

- 跨年度：已支持（按年度独立快照，app 同时保存并拼接）；不引入单文件多年混排。
- 多人/多班组：app 支持切换班组；数据格式不变。
- 节假日：可选 `holidays` 字段；不影响闹钟。
- 班次时间企业可配置：扩展 `shiftTemplates`，app 做迁移。
- 表格式变化：服务端保留 `schemaVersion`，app 按版本迁移；必要时同时支持 v1/v2 解析器。
- 个人覆盖（请假/换班）：存在 app 本地，不写回服务端；表更新时按 `date+team` 失效/保留策略处理。
