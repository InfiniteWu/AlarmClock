package top.jorinedu.alarmclock.domain

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.jorinedu.alarmclock.core.model.AlarmPayload
import top.jorinedu.alarmclock.core.model.AlarmPreferences
import top.jorinedu.alarmclock.core.model.AlarmSourceRef
import top.jorinedu.alarmclock.core.model.CoverageGap
import top.jorinedu.alarmclock.core.model.DEFAULT_LEAD_MINUTES
import top.jorinedu.alarmclock.core.model.GapKind
import top.jorinedu.alarmclock.core.model.IntervalAlarm
import top.jorinedu.alarmclock.core.model.KNOWN_CODES
import top.jorinedu.alarmclock.core.model.PLANT_ZONE
import top.jorinedu.alarmclock.core.model.PlannedAlarm
import top.jorinedu.alarmclock.core.model.PlannedAlarmResult
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.core.model.ShiftBlock
import top.jorinedu.alarmclock.core.model.ShiftKind
import top.jorinedu.alarmclock.core.model.SourceType
import top.jorinedu.alarmclock.core.model.shiftKindLabel
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val hashJson = Json { encodeDefaults = true }

fun sha256Hex(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

fun sourcePriority(type: SourceType): Int = when (type) {
    SourceType.SCHEDULE -> 0
    SourceType.INTERVAL -> 1
}

fun compareSources(a: AlarmSourceRef, b: AlarmSourceRef): Int {
    val p = sourcePriority(a.sourceType).compareTo(sourcePriority(b.sourceType))
    if (p != 0) return p
    val t = a.sourceType.name.compareTo(b.sourceType.name)
    if (t != 0) return t
    return a.sourceId.compareTo(b.sourceId)
}

fun computeOccurrenceId(sources: List<AlarmSourceRef>, triggerAt: Long): String {
    val sorted = sources.distinct().sortedWith(Comparator(::compareSources))
    val key = sorted.joinToString("|") { "${it.sourceType}:${it.sourceId}" } + ":" + (triggerAt / 1000L)
    return "occ_" + sha256Hex(key).take(16)
}

fun computePayloadHash(payload: AlarmPayload): String {
    return sha256Hex(hashJson.encodeToString(payload))
}

fun computeRegistrationId(occurrenceId: String, payloadHash: String): String {
    return "reg_" + sha256Hex("$occurrenceId:$payloadHash").take(16)
}

fun computeOccurrence(payload: AlarmPayload, sources: List<AlarmSourceRef>): Pair<String, String> {
    val sorted = sources.distinct().sortedWith(Comparator(::compareSources))
    val occ = computeOccurrenceId(sorted, payload.triggerAt)
    val hash = computePayloadHash(payload)
    return occ to computeRegistrationId(occ, hash)
}

/** 多年度快照按日期查询；返回 null 表示该日期缺少数据（不是休息）。 */
class SnapshotIndex(
    private val snapshots: Map<Int, ScheduleSnapshot>,
    val team: String,
) {
    fun snapshot(year: Int): ScheduleSnapshot? = snapshots[year]

    fun codeOn(date: LocalDate): String? {
        val snap = snapshots[date.year] ?: return null
        val month = snap.months.firstOrNull { it.month == date.monthValue } ?: return null
        val arr = month.shifts[team] ?: return null
        val idx = date.dayOfMonth - 1
        if (idx !in arr.indices) return null
        return arr[idx].trim().ifEmpty { null }
    }

    fun gapOn(date: LocalDate): CoverageGap {
        val snap = snapshots[date.year]
        val day = date.toString()
        if (snap == null) {
            return CoverageGap(
                kind = GapKind.YEAR_MISSING,
                year = date.year,
                month = date.monthValue,
                team = team,
                from = day,
                to = day,
                message = "${date.year} 年排班表尚未发布",
            )
        }
        val month = snap.months.firstOrNull { it.month == date.monthValue }
        if (month == null) {
            return CoverageGap(
                kind = GapKind.MONTH_MISSING,
                year = date.year,
                month = date.monthValue,
                team = team,
                from = day,
                to = day,
                message = "${date.year} 年 ${date.monthValue} 月排班缺失",
            )
        }
        val arr = month.shifts[team]
        if (arr == null || date.dayOfMonth > arr.size || arr[date.dayOfMonth - 1].trim().isEmpty()) {
            return CoverageGap(
                kind = GapKind.TEAM_DATA_MISSING,
                year = date.year,
                month = date.monthValue,
                team = team,
                from = day,
                to = day,
                message = "$team 在 ${date.year} 年 ${date.monthValue} 月缺少排班数据",
            )
        }
        return CoverageGap(
            kind = GapKind.DATA_INVALID,
            year = date.year,
            month = date.monthValue,
            team = team,
            from = day,
            to = day,
            message = "排班数据异常：$day",
        )
    }

    /** 某日期是否已有明确数据（非缺口） */
    fun hasCode(date: LocalDate): Boolean = codeOn(date) != null
}

data class ShiftBlockBuildResult(
    val blocks: List<ShiftBlock>,
    val gaps: List<CoverageGap>,
    val anomalies: List<String>,
)

class ShiftBlockBuilder(
    private val snapshots: Map<Int, ScheduleSnapshot>,
    private val team: String,
    private val zone: ZoneId = PLANT_ZONE,
) {
    fun build(fromInclusive: LocalDate, toInclusive: LocalDate): ShiftBlockBuildResult {
        val index = SnapshotIndex(snapshots, team)
        val searchStart = fromInclusive.minusDays(2)
        val searchEnd = toInclusive.plusDays(1)
        val blocks = LinkedHashMap<LocalDate, ShiftBlock>()
        val anomalies = mutableListOf<String>()
        val gaps = LinkedHashMap<String, CoverageGap>()

        fun addGap(gap: CoverageGap) {
            val key = "${gap.kind}:${gap.year}:${gap.month}:${gap.team}:${gap.from}:${gap.to}"
            gaps.putIfAbsent(key, gap)
        }

        fun addNightBlock(startDate: LocalDate, codes: List<String>, inferred: Boolean) {
            if (blocks.containsKey(startDate)) return
            val start = startDate.atTime(22, 0).atZone(zone).toInstant()
            val end = startDate.plusDays(1).atTime(8, 0).atZone(zone).toInstant()
            blocks[startDate] = ShiftBlock(
                kind = ShiftKind.NIGHT,
                start = start,
                end = end,
                startDate = startDate,
                endDate = startDate.plusDays(1),
                sourceDates = listOf(startDate, startDate.plusDays(1)),
                sourceCodes = codes,
            )
        }

        var d = searchStart
        while (!d.isAfter(searchEnd)) {
            val code = index.codeOn(d)
            when (code) {
                "白" -> if (d >= fromInclusive && d <= toInclusive) {
                    val start = d.atTime(8, 0).atZone(zone).toInstant()
                    val end = d.atTime(22, 0).atZone(zone).toInstant()
                    blocks[d] = ShiftBlock(ShiftKind.DAY, start, end, d, d, listOf(d), listOf("白"))
                }
                "常" -> if (d >= fromInclusive && d <= toInclusive) {
                    val start = d.atTime(8, 0).atZone(zone).toInstant()
                    val end = d.atTime(17, 0).atZone(zone).toInstant()
                    blocks[d] = ShiftBlock(ShiftKind.REGULAR, start, end, d, d, listOf(d), listOf("常"))
                }
                "中" -> {
                    val nextDate = d.plusDays(1)
                    val next = index.codeOn(nextDate)
                    when {
                        next == "夜" -> addNightBlock(d, listOf("中", "夜"), inferred = false)
                        next == null -> {
                            // 数据末尾/缺数据：按已知的 中 生成，记录缺口，后续数据到达再对账
                            addNightBlock(d, listOf("中"), inferred = false)
                            addGap(index.gapOn(nextDate))
                        }
                        else -> {
                            val msg = "${d} 中 的次日 ${nextDate} 是「$next」而不是「夜」"
                            anomalies += msg
                            addGap(
                                CoverageGap(
                                    GapKind.DATA_INVALID, d.year, d.monthValue, team,
                                    d.toString(), nextDate.toString(), msg,
                                )
                            )
                        }
                    }
                }
                "夜" -> {
                    val prevDate = d.minusDays(1)
                    val prev = index.codeOn(prevDate)
                    when {
                        prev == "中" -> {
                            // 正常：中 D-1 已生成块；若搜索窗口从边界开始导致尚未生成，则补建
                            addNightBlock(prevDate, listOf("中", "夜"), inferred = false)
                        }
                        prev == null -> {
                            // 缺数据（年界或部分快照边界）：允许按连续性规则推断，并记录缺口
                            addNightBlock(prevDate, listOf("中", "夜"), inferred = true)
                            addGap(index.gapOn(prevDate))
                        }
                        else -> {
                            val msg = "${d} 夜 的前一日 ${prevDate} 是「$prev」而不是「中」"
                            anomalies += msg
                            addGap(
                                CoverageGap(
                                    GapKind.DATA_INVALID, d.year, d.monthValue, team,
                                    prevDate.toString(), d.toString(), msg,
                                )
                            )
                        }
                    }
                }
                "休", "息", "学" -> Unit
                null -> Unit
                else -> {
                    val msg = "$d 出现未知班次代码「$code」"
                    anomalies += msg
                }
            }
            d = d.plusDays(1)
        }

        // 窗口内缺口（不含已经被异常覆盖的日期）
        var gapDate = fromInclusive
        while (!gapDate.isAfter(toInclusive)) {
            if (index.codeOn(gapDate) == null) addGap(index.gapOn(gapDate))
            gapDate = gapDate.plusDays(1)
        }

        val sortedBlocks = blocks.values
            .filter { it.startDate >= fromInclusive.minusDays(1) && it.startDate <= toInclusive }
            .sortedBy { it.start }
        return ShiftBlockBuildResult(
            blocks = sortedBlocks,
            gaps = mergeGaps(gaps.values.toList()),
            anomalies = anomalies.distinct(),
        )
    }

    private fun mergeGaps(input: List<CoverageGap>): List<CoverageGap> {
        if (input.isEmpty()) return emptyList()
        val sorted = input.sortedWith(compareBy({ it.from ?: "" }, { it.kind.name }))
        val out = mutableListOf<CoverageGap>()
        for (g in sorted) {
            val last = out.lastOrNull()
            val from = g.from?.let(LocalDate::parse)
            val lastTo = last?.to?.let(LocalDate::parse)
            if (last != null && last.kind == g.kind && last.year == g.year && last.month == g.month &&
                last.team == g.team && from != null && lastTo != null &&
                from == lastTo.plusDays(1)
            ) {
                out[out.lastIndex] = last.copy(to = g.to, message = "${last.message} 等")
            } else {
                out += g
            }
        }
        return out
    }
}

class IntervalCalculator(private val zone: ZoneId = PLANT_ZONE) {
    fun occurrencesInRange(
        alarm: IntervalAlarm,
        from: LocalDate,
        to: LocalDate,
    ): List<ZonedDateTime> {
        if (alarm.intervalDays <= 0) return emptyList()
        val anchor = try {
            LocalDate.parse(alarm.anchorDate)
        } catch (_: Exception) {
            return emptyList()
        }
        val hour = alarm.hour.coerceIn(0, 23)
        val minute = alarm.minute.coerceIn(0, 59)
        val result = mutableListOf<ZonedDateTime>()
        var k = 0L
        if (from.isAfter(anchor)) {
            val days = ChronoUnit.DAYS.between(anchor, from)
            k = days / alarm.intervalDays
        }
        var date = anchor.plusDays(k * alarm.intervalDays.toLong())
        while (date < from) {
            k++
            date = anchor.plusDays(k * alarm.intervalDays.toLong())
        }
        while (!date.isAfter(to)) {
            result += date.atTime(LocalTime.of(hour, minute)).atZone(zone)
            k++
            date = anchor.plusDays(k * alarm.intervalDays.toLong())
            if (k > 100000) break
        }
        return result
    }

    fun nextOccurrences(alarm: IntervalAlarm, now: Instant, count: Int = 5): List<ZonedDateTime> {
        if (alarm.intervalDays <= 0) return emptyList()
        val anchor = try {
            LocalDate.parse(alarm.anchorDate)
        } catch (_: Exception) {
            return emptyList()
        }
        val nowZ = now.atZone(zone)
        var k = 0L
        if (nowZ.toLocalDate().isAfter(anchor)) {
            val days = ChronoUnit.DAYS.between(anchor, nowZ.toLocalDate())
            k = days / alarm.intervalDays
        }
        val out = mutableListOf<ZonedDateTime>()
        var guard = 0
        while (out.size < count && guard < 100000) {
            val date = anchor.plusDays(k * alarm.intervalDays.toLong())
            val zdt = date.atTime(alarm.hour.coerceIn(0, 23), alarm.minute.coerceIn(0, 59)).atZone(zone)
            if (zdt.toInstant().isAfter(now)) out += zdt
            k++
            guard++
        }
        return out
    }
}

class AlarmPlanBuilder(private val zone: ZoneId = PLANT_ZONE) {
    private data class Candidate(
        val triggerAt: Long,
        val kind: ShiftKind,
        val source: AlarmSourceRef,
        val label: String,
        val shiftStart: Long?,
        val shiftEnd: Long?,
        val soundUri: String?,
        val vibrate: Boolean,
        val snoozeMinutes: Int,
    )

    fun build(
        snapshots: Map<Int, ScheduleSnapshot>,
        prefs: AlarmPreferences,
        intervals: List<IntervalAlarm>,
        now: Instant,
        windowDays: Int = 30,
    ): PlannedAlarmResult {
        val nowMs = now.toEpochMilli()
        val today = now.atZone(zone).toLocalDate()
        val windowEndDate = today.plusDays(windowDays.toLong())
        val windowEndInstant = now.plusSeconds(windowDays.toLong() * 24 * 3600)
        val candidates = mutableListOf<Candidate>()

        val blockResult = ShiftBlockBuilder(snapshots, prefs.team, zone)
            .build(today.minusDays(1), windowEndDate.plusDays(1))
        val blockLeadDefaults = mutableMapOf<ShiftKind, Int>()
        for (snap in snapshots.values) {
            for ((key, tpl) in snap.shiftTemplates) {
                val kind = when (key) {
                    "DAY" -> ShiftKind.DAY
                    "NIGHT" -> ShiftKind.NIGHT
                    "REGULAR" -> ShiftKind.REGULAR
                    else -> null
                } ?: continue
                blockLeadDefaults.putIfAbsent(kind, tpl.defaultLeadMinutes)
            }
        }

        for (block in blockResult.blocks) {
            if (block.kind !in prefs.enabledKinds) continue
            val lead = prefs.leadMinutes[block.kind]
                ?: blockLeadDefaults[block.kind]
                ?: DEFAULT_LEAD_MINUTES
            val triggerAt = block.start.minusSeconds(lead.coerceIn(0, 180) * 60L).toEpochMilli()
            if (triggerAt <= nowMs || triggerAt > windowEndInstant.toEpochMilli()) continue
            val sourceId = "${block.kind.name}:${block.startDate}"
            val label = "${prefs.team} ${shiftKindLabel(block.kind)}"
            candidates += Candidate(
                triggerAt = triggerAt,
                kind = block.kind,
                source = AlarmSourceRef(SourceType.SCHEDULE, sourceId),
                label = label,
                shiftStart = block.start.toEpochMilli(),
                shiftEnd = block.end.toEpochMilli(),
                soundUri = prefs.soundByKind[block.kind],
                vibrate = prefs.vibrate,
                snoozeMinutes = prefs.snoozeMinutes,
            )
        }

        val intervalCalc = IntervalCalculator(zone)
        for (alarm in intervals) {
            if (!alarm.enabled) continue
            val occs = intervalCalc.occurrencesInRange(alarm, today.minusDays(1), windowEndDate)
            for (zdt in occs) {
                val triggerAt = zdt.toInstant().toEpochMilli()
                if (triggerAt <= nowMs || triggerAt > windowEndInstant.toEpochMilli()) continue
                candidates += Candidate(
                    triggerAt = triggerAt,
                    kind = ShiftKind.REST,
                    source = AlarmSourceRef(SourceType.INTERVAL, alarm.id),
                    label = alarm.label.ifBlank { "每 ${alarm.intervalDays} 天" },
                    shiftStart = null,
                    shiftEnd = null,
                    soundUri = alarm.soundUri,
                    vibrate = alarm.vibrate,
                    snoozeMinutes = alarm.snoozeMinutes,
                )
            }
        }

        val alarms = mutableListOf<PlannedAlarm>()
        for ((triggerAt, group) in candidates.groupBy { it.triggerAt }) {
            // 确定性顺序：priority -> sourceId，再去重（同 source 同 trigger 只保留一个）
            val sorted = group
                .sortedWith(compareBy({ sourcePriority(it.source.sourceType) }, { it.source.sourceId }))
                .distinctBy { it.source }
            val sources = sorted.map { it.source }
            val primary = sorted.first()
            val label = sorted.map { it.label }.distinct().joinToString(" / ")
            val payload = AlarmPayload(
                soundUri = primary.soundUri,
                soundFallback = "default",
                vibrate = sorted.any { it.vibrate },
                snoozeMinutes = primary.snoozeMinutes,
                shiftStart = primary.shiftStart,
                shiftEnd = primary.shiftEnd,
                label = label,
                triggerAt = triggerAt,
                snoozedUntil = null,
            )
            val (occId, regId) = computeOccurrence(payload, sources)
            alarms += PlannedAlarm(
                occurrenceId = occId,
                registrationId = regId,
                triggerAt = triggerAt,
                kind = primary.kind,
                sources = sources,
                primarySource = primary.source,
                label = label,
                shiftStart = payload.shiftStart,
                shiftEnd = payload.shiftEnd,
                soundUri = payload.soundUri,
                vibrate = payload.vibrate,
                snoozeMinutes = payload.snoozeMinutes,
            )
        }
        return PlannedAlarmResult(
            alarms = alarms.sortedBy { it.triggerAt },
            gaps = blockResult.gaps,
            anomalies = blockResult.anomalies,
        )
    }
}

fun formatAlarmTime(epochMs: Long, zone: ZoneId = PLANT_ZONE): String {
    val z = Instant.ofEpochMilli(epochMs).atZone(zone)
    return z.format(DateTimeFormatter.ofPattern("M月d日 EEE HH:mm", java.util.Locale.CHINA))
}

fun formatTime(epochMs: Long, zone: ZoneId = PLANT_ZONE): String {
    return Instant.ofEpochMilli(epochMs).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
}

fun formatDate(epochMs: Long, zone: ZoneId = PLANT_ZONE): String {
    return Instant.ofEpochMilli(epochMs).atZone(zone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
}

fun shiftBlockForDate(snapshots: Map<Int, ScheduleSnapshot>, team: String, date: LocalDate): List<ShiftBlock> {
    val res = ShiftBlockBuilder(snapshots, team).build(date.minusDays(1), date.plusDays(1))
    return res.blocks.filter { it.startDate == date || it.endDate == date }
}

fun isKnownCode(code: String): Boolean = code in KNOWN_CODES

/** 校验快照基本结构；返回错误列表（空表示可用） */
fun validateSnapshot(snapshot: ScheduleSnapshot): List<String> {
    val errors = mutableListOf<String>()
    if (snapshot.schemaVersion > 1) errors += "不支持的 schemaVersion=${snapshot.schemaVersion}"
    if (snapshot.teams.isEmpty()) errors += "teams 为空"
    if (snapshot.months.isEmpty()) errors += "months 为空"
    val months = snapshot.months.map { it.month }
    if (months != months.sorted() || months.distinct().size != months.size) errors += "月份未按升序或重复"
    if (snapshot.months.any { it.month !in 1..12 }) errors += "月份超出 1..12"
    for (m in snapshot.months) {
        if (m.daysInMonth != java.time.YearMonth.of(snapshot.year, m.month).lengthOfMonth()) {
            errors += "${snapshot.year}-${m.month} 天数不符"
        }
        for (team in snapshot.teams) {
            val arr = m.shifts[team]
            if (arr == null) {
                errors += "$team 在 ${snapshot.year}-${m.month} 缺少数据"
                continue
            }
            if (arr.size != m.daysInMonth) errors += "$team 在 ${snapshot.year}-${m.month} 长度不符"
            arr.forEachIndexed { idx, code ->
                if (code !in KNOWN_CODES) errors += "$team ${snapshot.year}-${m.month}-${idx + 1} 未知代码「$code」"
            }
        }
    }
    val avail = snapshot.coverage.availableMonths
    if (avail.isNotEmpty() || snapshot.coverage.complete || snapshot.coverage.missingMonths.isNotEmpty()) {
        if (avail != months) errors += "coverage.availableMonths 与 months 不一致"
    }
    return errors
}
