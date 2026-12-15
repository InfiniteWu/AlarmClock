package top.jorinedu.alarmclock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.jorinedu.alarmclock.core.model.AlarmPreferences
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.GapKind
import top.jorinedu.alarmclock.core.model.IntervalAlarm
import top.jorinedu.alarmclock.core.model.KNOWN_CODES
import top.jorinedu.alarmclock.core.model.PLANT_ZONE
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.core.model.ShiftKind
import top.jorinedu.alarmclock.core.model.SourceType
import top.jorinedu.alarmclock.data.appJson
import top.jorinedu.alarmclock.domain.AlarmPlanBuilder
import top.jorinedu.alarmclock.domain.IntervalCalculator
import top.jorinedu.alarmclock.domain.ShiftBlockBuilder
import top.jorinedu.alarmclock.domain.validateSnapshot
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class DomainTest {
    private val zone: ZoneId = PLANT_ZONE

    private fun loadAsset(year: Int): ScheduleSnapshot {
        val f = File("src/main/assets/schedules/$year.json")
        assertTrue("missing asset ${f.absolutePath}", f.exists())
        return appJson.decodeFromString(ScheduleSnapshot.serializer(), f.readText())
    }

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    private fun copyWithCode(
        base: ScheduleSnapshot,
        date: LocalDate,
        team: String,
        newCode: String,
    ): ScheduleSnapshot {
        val months = base.months.map { m ->
            if (m.month == date.monthValue) {
                val arr = m.shifts[team]!!.toMutableList()
                arr[date.dayOfMonth - 1] = newCode
                m.copy(shifts = m.shifts + (team to arr))
            } else m
        }
        return base.copy(months = months)
    }

    private fun copyDay(
        base: ScheduleSnapshot,
        date: LocalDate,
        team: String,
        codes: Map<Int, String>,
    ): ScheduleSnapshot {
        val months = base.months.map { m ->
            if (m.month == date.monthValue) {
                val arr = m.shifts[team]!!.toMutableList()
                for ((day, code) in codes) arr[day - 1] = code
                m.copy(shifts = m.shifts + (team to arr))
            } else m
        }
        return base.copy(months = months)
    }

    @Test
    fun snapshotsAreValidAndCountsMatch() {
        val s2027 = loadAsset(2027)
        assertEquals(emptyList<String>(), validateSnapshot(s2027))
        assertEquals(12, s2027.months.size)
        assertEquals(5, s2027.teams.size)
        val counts = mutableMapOf<String, Int>()
        for (m in s2027.months) for (arr in m.shifts.values) for (c in arr) counts[c] = (counts[c] ?: 0) + 1
        assertEquals(365, counts["白"])
        assertEquals(365, counts["中"])
        assertEquals(365, counts["夜"])
        assertEquals(362, counts["休"])
        assertEquals(247, counts["息"])
        assertEquals(61, counts["常"])
        assertEquals(60, counts["学"])
        assertEquals(1825, counts.values.sum())
        assertTrue(s2027.months.any { m -> m.shifts.values.any { arr -> arr.any { it !in KNOWN_CODES } } }.not())

        val s2026 = loadAsset(2026)
        assertEquals(emptyList<String>(), validateSnapshot(s2026))
        assertEquals(listOf(12), s2026.coverage.availableMonths)
        assertFalse(s2026.coverage.complete)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), s2026.coverage.missingMonths)
        val c26 = mutableMapOf<String, Int>()
        for (m in s2026.months) for (arr in m.shifts.values) for (c in arr) c26[c] = (c26[c] ?: 0) + 1
        assertEquals(31, c26["白"]); assertEquals(31, c26["中"]); assertEquals(31, c26["夜"]); assertEquals(31, c26["休"])
        assertEquals(18, c26["息"]); assertEquals(8, c26["常"]); assertEquals(5, c26["学"])
    }

    @Test
    fun nightBlockUsesMidnightStartAndNoSeparateNightAlarm() {
        val snaps = mapOf(2027 to loadAsset(2027))
        val res = ShiftBlockBuilder(snaps, "1班", zone).build(
            LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 5)
        )
        val night = res.blocks.firstOrNull { it.startDate == LocalDate.of(2027, 1, 2) }
        assertNotNull(night)
        assertEquals(ShiftKind.NIGHT, night!!.kind)
        assertEquals(at(2027, 1, 2, 22), night.start.toEpochMilli())
        assertEquals(at(2027, 1, 3, 8), night.end.toEpochMilli())
        assertEquals(LocalDate.of(2027, 1, 2), night.startDate)
        assertEquals(LocalDate.of(2027, 1, 3), night.endDate)
        assertEquals(listOf("中", "夜"), night.sourceCodes)
        // 不为一月三日的“夜”再生成独立块
        assertTrue(res.blocks.none { it.startDate == LocalDate.of(2027, 1, 3) && it.kind == ShiftKind.NIGHT })
        // 白班/常班
        val day = res.blocks.firstOrNull { it.startDate == LocalDate.of(2027, 1, 1) && it.kind == ShiftKind.DAY }
        assertNotNull(day)
        assertEquals(at(2027, 1, 1, 8), day!!.start.toEpochMilli())
        assertEquals(at(2027, 1, 1, 22), day.end.toEpochMilli())
    }

    @Test
    fun yearBoundaryUsesDecemberSupplementAndFallsBackWhenMissing() {
        val s2026 = loadAsset(2026)
        val s2027 = loadAsset(2027)
        // 有 2026-12：4班 12-31 中 + 2027-01-01 夜
        val withDec = ShiftBlockBuilder(mapOf(2026 to s2026, 2027 to s2027), "4班", zone)
            .build(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 2))
        val b = withDec.blocks.filter { it.kind == ShiftKind.NIGHT && it.startDate in LocalDate.of(2026, 12, 30)..LocalDate.of(2027, 1, 1) }
        assertTrue(b.any { it.startDate == LocalDate.of(2026, 12, 31) && it.sourceCodes == listOf("中", "夜") })
        assertFalse(b.any { it.startDate == LocalDate.of(2027, 1, 1) })
        assertTrue(withDec.gaps.none { it.kind == GapKind.YEAR_MISSING && it.year == 2026 })

        // 没有 2026：2027-01-01 4班夜 -> 反推 2026-12-31 中 + YEAR_MISSING 缺口
        val withoutDec = ShiftBlockBuilder(mapOf(2027 to s2027), "4班", zone)
            .build(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 2))
        val inferred = withoutDec.blocks.firstOrNull { it.startDate == LocalDate.of(2026, 12, 31) && it.kind == ShiftKind.NIGHT }
        assertNotNull(inferred)
        assertEquals(at(2026, 12, 31, 22), inferred!!.start.toEpochMilli())
        assertTrue(inferred.sourceDates.contains(LocalDate.of(2026, 12, 31)))
        assertTrue(withoutDec.gaps.any { it.kind == GapKind.YEAR_MISSING && it.year == 2026 })

        // 2027-12-31 4班 中，2028 未发布 -> 仍生成 12-31 中班块
        val end = ShiftBlockBuilder(mapOf(2027 to s2027), "4班", zone)
            .build(LocalDate.of(2027, 12, 30), LocalDate.of(2028, 1, 2))
        assertTrue(end.blocks.any { it.startDate == LocalDate.of(2027, 12, 31) && it.kind == ShiftKind.NIGHT })
    }

    @Test
    fun inYearContradictionIsDataInvalidAndDoesNotCreateAlarmBlock() {
        val base = loadAsset(2027)
        // 2027-03-10 4班 原本是 中? 查表：4班 3月9? 直接构造: 3月8=休, 3月9=中, 3月10=夜 正常；
        // 把 3月9 改为 白，使 3月10 夜 的前一日不是 中
        val broken = copyDay(base, LocalDate.of(2027, 3, 10), "4班", mapOf(9 to "白", 10 to "夜"))
        val res = ShiftBlockBuilder(mapOf(2027 to broken), "4班", zone)
            .build(LocalDate.of(2027, 3, 8), LocalDate.of(2027, 3, 12))
        assertTrue(res.anomalies.any { it.contains("2027-03-10") })
        assertTrue(res.gaps.any { it.kind == GapKind.DATA_INVALID })
        assertFalse(res.blocks.any { it.startDate == LocalDate.of(2027, 3, 10) && it.kind == ShiftKind.NIGHT })
        assertFalse(res.blocks.any { it.startDate == LocalDate.of(2027, 3, 9) && it.kind == ShiftKind.NIGHT })
    }

    @Test
    fun yearStartNightWithExplicitContradictionIsInvalid() {
        val base = loadAsset(2027)
        // 4班 2027-01-01 是 夜；若 2026-12-31 明确为 白，不能静默推断
        val dec = loadAsset(2026)
        val brokenDec = copyDay(dec, LocalDate.of(2026, 12, 31), "4班", mapOf(31 to "白"))
        val res = ShiftBlockBuilder(mapOf(2026 to brokenDec, 2027 to base), "4班", zone)
            .build(LocalDate.of(2026, 12, 30), LocalDate.of(2027, 1, 2))
        assertTrue(res.anomalies.any { it.contains("2027-01-01") })
        assertTrue(res.gaps.any { it.kind == GapKind.DATA_INVALID })
        assertFalse(res.blocks.any { it.startDate == LocalDate.of(2026, 12, 31) && it.kind == ShiftKind.NIGHT })
    }

    @Test
    fun planBoundaryAlarmTimesAndLeadMinutes() {
        val snaps = mapOf(2026 to loadAsset(2026), 2027 to loadAsset(2027))
        val builder = AlarmPlanBuilder(zone)
        val now = Instant.ofEpochMilli(at(2026, 12, 30, 12))
        val prefs4 = AlarmPreferences(team = "4班")
        val r4 = builder.build(snaps, prefs4, emptyList(), now)
        val expected4 = r4.alarms.firstOrNull { it.triggerAt == at(2026, 12, 31, 20, 45) }
        assertNotNull(expected4)
        assertEquals(ShiftKind.NIGHT, expected4!!.kind)
        // 2027-01-01 4班夜不再产生独立闹钟
        assertFalse(r4.alarms.any { it.triggerAt == at(2027, 1, 1, 20, 45) })
        assertFalse(r4.alarms.any { it.label.contains("4班 中班") && it.triggerAt == at(2027, 1, 1, 20, 45) })

        val r5 = builder.build(snaps, AlarmPreferences(team = "5班"), emptyList(), now)
        assertTrue(r5.alarms.any { it.triggerAt == at(2027, 1, 1, 20, 45) && it.kind == ShiftKind.NIGHT })
        val r1 = builder.build(snaps, AlarmPreferences(team = "1班"), emptyList(), now)
        assertTrue(r1.alarms.any { it.triggerAt == at(2027, 1, 1, 6, 45) && it.kind == ShiftKind.DAY })
        val r3 = builder.build(snaps, AlarmPreferences(team = "3班"), emptyList(), now)
        assertTrue(r3.alarms.any { it.triggerAt == at(2026, 12, 31, 6, 45) && it.kind == ShiftKind.REGULAR })

        // 提前量可覆盖
        val custom = prefs4.copy(leadMinutes = mapOf(ShiftKind.DAY to 30, ShiftKind.NIGHT to 30, ShiftKind.REGULAR to 30))
        val rc = builder.build(snaps, custom, emptyList(), now)
        assertTrue(rc.alarms.any { it.triggerAt == at(2026, 12, 31, 21, 30) })

        // 学不设闹钟；休/息不设
        val all = builder.build(snaps, AlarmPreferences(team = "3班"), emptyList(), now).alarms
        val studyDate = LocalDate.of(2027, 1, 8)
        assertFalse(all.any { Instant.ofEpochMilli(it.triggerAt).atZone(zone).toLocalDate() == studyDate && it.kind == ShiftKind.DAY })
    }

    @Test
    fun sameTimeSourcesMergeDeterministically() {
        val snaps = mapOf(2026 to loadAsset(2026), 2027 to loadAsset(2027))
        val builder = AlarmPlanBuilder(zone)
        val now = Instant.ofEpochMilli(at(2026, 12, 30, 12))
        // 4班 2026-12-31 中班闹钟 20:45；加一个同刻自定义每 N 天
        val interval = IntervalAlarm(
            id = "custom-1",
            label = "每4天自定义",
            hour = 20,
            minute = 45,
            anchorDate = "2026-12-31",
            intervalDays = 4,
            enabled = true,
            vibrate = false,
            snoozeMinutes = 5,
        )
        val prefs = AlarmPreferences(team = "4班", snoozeMinutes = 10, vibrate = true)
        val res = builder.build(snaps, prefs, listOf(interval), now)
        val merged = res.alarms.firstOrNull { it.triggerAt == at(2026, 12, 31, 20, 45) }
        assertNotNull(merged)
        assertEquals(2, merged!!.sources.size)
        assertEquals(SourceType.SCHEDULE, merged.sources.first().sourceType)
        assertEquals(SourceType.SCHEDULE, merged.primarySource.sourceType)
        // 震动任一来源开启即开启（排班 true）
        assertTrue(merged.vibrate)
        // 稍后取主来源（排班 10，自定义 5）
        assertEquals(10, merged.snoozeMinutes)
        // 标签合并
        assertTrue(merged.label.contains("4班") && merged.label.contains("每4天自定义"))
        // 确定性：重复构建/顺序变化结果相同
        val res2 = builder.build(snaps, prefs, listOf(interval.copy(id = "custom-1")), now)
        val merged2 = res2.alarms.first { it.triggerAt == at(2026, 12, 31, 20, 45) }
        assertEquals(merged.occurrenceId, merged2.occurrenceId)
        assertEquals(merged.registrationId, merged2.registrationId)
        assertEquals(merged.sources, merged2.sources)
        // 仅自定义、震动任一开启
        val onlyCustom = builder.build(
            snapshots = emptyMap(),
            prefs = prefs.copy(vibrate = false),
            intervals = listOf(interval.copy(vibrate = true)),
            now = now,
        )
        assertTrue(onlyCustom.alarms.first().vibrate)
    }

    @Test
    fun intervalAlarmUsesThirtyDayWindowAndCalculator() {
        val calc = IntervalCalculator(zone)
        val alarm = IntervalAlarm(
            id = "i1",
            label = "每4天",
            hour = 6,
            minute = 30,
            anchorDate = "2026-12-16",
            intervalDays = 4,
        )
        val next = calc.nextOccurrences(alarm, Instant.ofEpochMilli(at(2026, 12, 15, 12)), 5)
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 24),
                LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 1)
            ),
            next.map { it.toLocalDate() },
        )
        val snaps = mapOf(2026 to loadAsset(2026), 2027 to loadAsset(2027))
        val builder = AlarmPlanBuilder(zone)
        val now = Instant.ofEpochMilli(at(2026, 12, 15, 12))
        val res = builder.build(snaps, AlarmPreferences(team = "1班"), listOf(alarm), now)
        val fromInterval = res.alarms.filter { it.sources.any { s -> s.sourceType == SourceType.INTERVAL } }
        // 30 天窗口：12-16 到 1-14，共 8 次（12/16,20,24,28,1/1,5,9,13）
        assertEquals(8, fromInterval.size)
        assertTrue(fromInterval.all { it.label == "每4天" })
    }

    @Test
    fun missingNextYearKeepsCurrentYearAlarmsAndReportsGap() {
        val snaps = mapOf(2027 to loadAsset(2027))
        val builder = AlarmPlanBuilder(zone)
        val now = Instant.ofEpochMilli(at(2027, 12, 20, 12))
        val res = builder.build(snaps, AlarmPreferences(team = "1班"), emptyList(), now)
        assertTrue(res.alarms.isNotEmpty())
        assertTrue(res.gaps.any { it.kind == GapKind.YEAR_MISSING && it.year == 2028 })
        // 2027 年内的闹钟仍存在
        assertTrue(res.alarms.any { Instant.ofEpochMilli(it.triggerAt).atZone(zone).year == 2027 })
    }

    @Test
    fun coverageSnapshotGapClassification() {
        val snap = loadAsset(2026)
        val idx = top.jorinedu.alarmclock.domain.SnapshotIndex(mapOf(2026 to snap), "3班")
        // Dec 1 3班 夜 -> 前一日 11-30 缺失，应推断并记录 MONTH_MISSING
        assertEquals("夜", idx.codeOn(LocalDate.of(2026, 12, 1)))
        val res = ShiftBlockBuilder(mapOf(2026 to snap), "3班", zone)
            .build(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3))
        assertTrue(res.gaps.any { it.kind == GapKind.MONTH_MISSING && it.month == 11 })
        val res2 = ShiftBlockBuilder(emptyMap(), "1班", zone)
            .build(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2))
        assertTrue(res2.gaps.any { it.kind == GapKind.YEAR_MISSING })
        val broken = loadAsset(2027).copy(months = loadAsset(2027).months.map { m ->
            if (m.month == 2) m.copy(shifts = m.shifts - "1班") else m
        })
        assertTrue(validateSnapshot(broken).isNotEmpty())
        val res3 = ShiftBlockBuilder(mapOf(2027 to broken), "1班", zone)
            .build(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 3))
        assertTrue(res3.gaps.any { it.kind == GapKind.TEAM_DATA_MISSING })
    }

    @Test
    fun idsAndHashesAreStable() {
        val sources = listOf(
            top.jorinedu.alarmclock.core.model.AlarmSourceRef(SourceType.INTERVAL, "b"),
            top.jorinedu.alarmclock.core.model.AlarmSourceRef(SourceType.SCHEDULE, "a"),
        )
        val payload = top.jorinedu.alarmclock.core.model.AlarmPayload(label = "x", triggerAt = 1234567890000L)
        val occ1 = top.jorinedu.alarmclock.domain.computeOccurrenceId(sources, payload.triggerAt)
        val occ2 = top.jorinedu.alarmclock.domain.computeOccurrenceId(sources.reversed(), payload.triggerAt)
        assertEquals(occ1, occ2)
        val h1 = top.jorinedu.alarmclock.domain.computePayloadHash(payload)
        val h2 = top.jorinedu.alarmclock.domain.computePayloadHash(payload.copy(label = "y"))
        assertTrue(h1 != h2)
        val reg1 = top.jorinedu.alarmclock.domain.computeRegistrationId(occ1, h1)
        val reg2 = top.jorinedu.alarmclock.domain.computeRegistrationId(occ1, h2)
        assertTrue(reg1.startsWith("reg_"))
        assertTrue(reg1 != reg2)
    }
}
