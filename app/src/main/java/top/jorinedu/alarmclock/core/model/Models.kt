package top.jorinedu.alarmclock.core.model

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

val PLANT_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
const val DEFAULT_LEAD_MINUTES = 75
const val DEFAULT_SNOOZE_MINUTES = 10
const val SCHEDULING_WINDOW_DAYS = 30

@Serializable
enum class ShiftKind { DAY, NIGHT, REGULAR, REST }

@Serializable
enum class SourceType { SCHEDULE, INTERVAL }

@Serializable
enum class AlarmStatus { SCHEDULED, RINGING, SNOOZED, DISMISSED, MISSED, CANCELLED }

@Serializable
enum class GapKind { YEAR_MISSING, MONTH_MISSING, TEAM_DATA_MISSING, DATA_INVALID }

@Serializable
enum class TransactionState { PREPARED, APPLYING, VERIFIED, COMMITTING, COMMITTED, CLEANING, DONE, FAILED }

@Serializable
data class SourceInfo(
    val fileName: String = "",
    val sha256: String = "",
    val sheet: String = "",
    val note: String = "",
)

@Serializable
data class SnapshotCoverage(
    val availableMonths: List<Int> = emptyList(),
    val missingMonths: List<Int> = emptyList(),
    val complete: Boolean = false,
)

@Serializable
data class ShiftTemplate(
    val codes: List<String> = emptyList(),
    val start: String? = null,
    val end: String? = null,
    val endDayOffset: Int = 0,
    val defaultLeadMinutes: Int = DEFAULT_LEAD_MINUTES,
    val defaultEnabled: Boolean = false,
    val note: String? = null,
)

@Serializable
data class MonthSchedule(
    val month: Int,
    val daysInMonth: Int,
    /** key = 班组，value = 长度 daysInMonth 的代码数组，index 0 = 1 号 */
    val shifts: Map<String, List<String>>,
)

@Serializable
data class ScheduleSnapshot(
    val schemaVersion: Int = 1,
    val year: Int,
    val revision: Int = 1,
    val version: String = "",
    val updatedAt: String = "",
    val source: SourceInfo? = null,
    val teams: List<String> = emptyList(),
    val coverage: SnapshotCoverage = SnapshotCoverage(),
    /** 原始键先按 String 解析，领域层再映射到 ShiftKind */
    val shiftTemplates: Map<String, ShiftTemplate> = emptyMap(),
    val months: List<MonthSchedule> = emptyList(),
)

@Serializable
data class CoverageGap(
    val kind: GapKind,
    val year: Int,
    val month: Int? = null,
    val team: String? = null,
    val from: String? = null,
    val to: String? = null,
    val message: String = "",
)

@Serializable
data class AlarmSourceRef(
    val sourceType: SourceType,
    val sourceId: String,
)

@Serializable
data class AlarmPayload(
    val soundUri: String? = null,
    val soundFallback: String = "default",
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    val shiftStart: Long? = null,
    val shiftEnd: Long? = null,
    val label: String = "",
    /** 本次注册的期望触发时间（原触发或 snoozedUntil） */
    val triggerAt: Long = 0L,
    val snoozedUntil: Long? = null,
)

@Serializable
data class PlannedAlarm(
    val occurrenceId: String,
    val registrationId: String,
    val triggerAt: Long,
    val kind: ShiftKind,
    val sources: List<AlarmSourceRef>,
    val primarySource: AlarmSourceRef,
    val label: String,
    val shiftStart: Long? = null,
    val shiftEnd: Long? = null,
    val soundUri: String? = null,
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
)

@Serializable
data class ScheduledOccurrence(
    val occurrenceId: String,
    val registrationId: String,
    val triggerAt: Long,
    val payloadHash: String,
    val payload: AlarmPayload,
    val status: AlarmStatus,
    val sources: List<AlarmSourceRef>,
    val primarySource: AlarmSourceRef,
    val kind: ShiftKind,
    val scheduledAt: Long,
    val ringingStartedAt: Long? = null,
    val serviceHeartbeatAt: Long? = null,
    val snoozedUntil: Long? = null,
    val handledAt: Long? = null,
    val isDebug: Boolean = false,
)

@Serializable
data class IntervalAlarm(
    val id: String,
    val label: String,
    val hour: Int,
    val minute: Int,
    val anchorDate: String,
    val intervalDays: Int,
    val enabled: Boolean = true,
    val soundUri: String? = null,
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
)

@Serializable
data class PlanState(
    val committedPlan: List<PlannedAlarm> = emptyList(),
    val occurrences: Map<String, ScheduledOccurrence> = emptyMap(),
    val committedTransactionId: String? = null,
    val generation: Int = 0,
    val schemaVersion: Int = 1,
    val lastMaintenanceAt: Long? = null,
)

@Serializable
data class PlanTransaction(
    val id: String,
    val createdAt: Long,
    val state: TransactionState,
    val desired: List<PlannedAlarm>,
    val previous: List<ScheduledOccurrence>,
    val cancelledRegistrationIds: List<String> = emptyList(),
    val attempts: Int = 0,
    val lastError: String? = null,
)

@Serializable
data class ScheduleMeta(
    val version: String = "",
    val etag: String = "",
    val lastSyncAt: Long = 0L,
    val lastCheckedAt: Long = 0L,
    val sourceName: String = "",
    val revision: Int = 0,
)

data class ShiftBlock(
    val kind: ShiftKind,
    val start: Instant,
    val end: Instant,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val sourceDates: List<LocalDate>,
    val sourceCodes: List<String>,
    val leadMinutes: Int = DEFAULT_LEAD_MINUTES,
)

data class AlarmPreferences(
    val team: String = "1班",
    val enabledKinds: Set<ShiftKind> = setOf(ShiftKind.DAY, ShiftKind.NIGHT, ShiftKind.REGULAR),
    val leadMinutes: Map<ShiftKind, Int> = mapOf(
        ShiftKind.DAY to DEFAULT_LEAD_MINUTES,
        ShiftKind.NIGHT to DEFAULT_LEAD_MINUTES,
        ShiftKind.REGULAR to DEFAULT_LEAD_MINUTES,
    ),
    val soundByKind: Map<ShiftKind, String?> = emptyMap(),
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
    val zoneId: String = PLANT_ZONE.id,
    val serverUrl: String = "https://alarm.jorinedu.top",
    val syncPeriodHours: Int = 12,
    val autoSync: Boolean = true,
)

data class AlarmCapability(
    val exactAlarmAllowed: Boolean,
    val notificationsAllowed: Boolean,
    val fullScreenAllowed: Boolean,
    val canStartAlarmForegroundService: Boolean,
)

data class AlarmHealth(
    val expectedCount: Int,
    val registeredCount: Int,
    val missingRegistrationCount: Int,
    val gaps: List<CoverageGap>,
    val nextAlarmAt: Long?,
    val critical: Boolean,
    val summary: String,
)

data class PlannedAlarmResult(
    val alarms: List<PlannedAlarm>,
    val gaps: List<CoverageGap>,
    val anomalies: List<String>,
)

fun shiftKindLabel(kind: ShiftKind): String = when (kind) {
    ShiftKind.DAY -> "白班"
    ShiftKind.NIGHT -> "中班（连续夜班）"
    ShiftKind.REGULAR -> "常白班"
    ShiftKind.REST -> "休息/自定义"
}

fun shiftKindShort(kind: ShiftKind): String = when (kind) {
    ShiftKind.DAY -> "白"
    ShiftKind.NIGHT -> "中"
    ShiftKind.REGULAR -> "常"
    ShiftKind.REST -> "休"
}

const val KNOWN_CODES_DOC = "白,中,夜,休,息,学,常"
val KNOWN_CODES = setOf("白", "中", "夜", "休", "息", "学", "常")

fun gapRangeLabel(gap: CoverageGap): String {
    val from = gap.from
    val to = gap.to
    return when {
        from != null && to != null && from == to -> from
        from != null && to != null -> "$from ~ $to"
        from != null -> from
        to != null -> to
        gap.month != null -> "${gap.year}-${gap.month.toString().padStart(2, '0')}"
        else -> gap.year.toString()
    }
}
