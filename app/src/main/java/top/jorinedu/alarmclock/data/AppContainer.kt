package top.jorinedu.alarmclock.data

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.jorinedu.alarmclock.core.model.AlarmCapability
import top.jorinedu.alarmclock.core.model.AlarmHealth
import top.jorinedu.alarmclock.core.model.AlarmPayload
import top.jorinedu.alarmclock.core.model.AlarmPreferences
import top.jorinedu.alarmclock.core.model.AlarmSourceRef
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.CoverageGap
import top.jorinedu.alarmclock.core.model.DEFAULT_SNOOZE_MINUTES
import top.jorinedu.alarmclock.core.model.IntervalAlarm
import top.jorinedu.alarmclock.core.model.PLANT_ZONE
import top.jorinedu.alarmclock.core.model.PlanState
import top.jorinedu.alarmclock.core.model.ScheduleMeta
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.core.model.SourceType
import top.jorinedu.alarmclock.domain.AlarmPlanBuilder
import top.jorinedu.alarmclock.domain.computeOccurrence
import top.jorinedu.alarmclock.domain.computePayloadHash
import top.jorinedu.alarmclock.domain.computeRegistrationId
import top.jorinedu.alarmclock.domain.validateSnapshot
import top.jorinedu.alarmclock.platform.alarm.EXTRA_OCCURRENCE_ID
import top.jorinedu.alarmclock.platform.alarm.EXTRA_REGISTRATION_ID
import top.jorinedu.alarmclock.platform.alarm.AlarmScheduler
import top.jorinedu.alarmclock.platform.permissions.PermissionUtils
import top.jorinedu.alarmclock.platform.ring.AlarmService
import top.jorinedu.alarmclock.platform.ring.NotificationHelper
import top.jorinedu.alarmclock.platform.sync.ApiResult
import top.jorinedu.alarmclock.platform.sync.ScheduleApi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class AppUiState(
    val loading: Boolean = true,
    val prefs: AlarmPreferences = AlarmPreferences(),
    val snapshots: Map<Int, ScheduleSnapshot> = emptyMap(),
    val intervals: List<IntervalAlarm> = emptyList(),
    val planState: PlanState = PlanState(),
    val nextAlarm: ScheduledOccurrence? = null,
    val health: AlarmHealth? = null,
    val capability: AlarmCapability? = null,
    val gaps: List<CoverageGap> = emptyList(),
    val anomalies: List<String> = emptyList(),
    val lastSyncText: String = "",
    val versionsText: String = "",
    val syncing: Boolean = false,
    val message: String? = null,
    val error: String? = null,
    val lastMaintenanceAt: Long? = null,
    val batteryOptimized: Boolean = false,
)

class AppContainer(private val context: Context) {
    val scheduleRepo = ScheduleRepository(context)
    val settingsRepo = SettingsRepository(context)
    val stateRepo = PlanStateRepository(context)
    val intervalRepo = IntervalAlarmRepository(context)
    val stateLock = ReentrantLock()
    val scheduler = AlarmScheduler(context, stateRepo, stateLock)
    val api = ScheduleApi()
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val planBuilder = AlarmPlanBuilder()

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState

    @Volatile
    private var initialized = false

    suspend fun initialize() {
        if (initialized) return
        try {
            scheduleRepo.ensureBundled()
            refreshUi()
            // 启动/force-stop 后对账：重新注册 state 中缺失的未来闹钟（不依赖同步是否 304）
            try {
                scheduler.reconcile()
                refreshUi()
            } catch (_: Exception) {
            }
            initialized = true
        } catch (e: Exception) {
            _uiState.update { it.copy(loading = false, error = "初始化失败：${e.message}") }
        }
    }

    suspend fun refreshUi() {
        try {
            val prefs = settingsRepo.current()
            val snapshots = scheduleRepo.loadAll()
            val intervals = intervalRepo.load()
            val state = stateRepo.loadState()
            val now = System.currentTimeMillis()
            val plan = planBuilder.build(snapshots, prefs, intervals, Instant.ofEpochMilli(now))
            val expected = plan.alarms
            val registered = expected.count { p ->
                val o = state.occurrences[p.occurrenceId]
                o != null && o.registrationId == p.registrationId &&
                    (o.status == AlarmStatus.SCHEDULED || o.status == AlarmStatus.SNOOZED)
            }
            val missing = expected.size - registered
            val next = state.occurrences.values
                .filter { (it.status == AlarmStatus.SCHEDULED || it.status == AlarmStatus.SNOOZED) && it.payload.triggerAt > now }
                .minByOrNull { it.payload.triggerAt }
            val critical = missing > 0 || plan.anomalies.isNotEmpty()
            val health = AlarmHealth(
                expectedCount = expected.size,
                registeredCount = registered,
                missingRegistrationCount = missing,
                gaps = plan.gaps,
                nextAlarmAt = next?.payload?.triggerAt,
                critical = critical,
                summary = when {
                    plan.anomalies.isNotEmpty() -> "排班数据异常：${plan.anomalies.first()}"
                    missing > 0 -> "应有 ${expected.size} 个闹钟，已注册 $registered 个，缺少 $missing 个"
                    plan.gaps.isNotEmpty() -> "未来 30 天应有 ${expected.size} 个闹钟，已注册 $registered 个；存在排班缺口"
                    else -> "未来 30 天应有 ${expected.size} 个闹钟，已注册 $registered 个 · 正常"
                },
            )
            val localYears = scheduleRepo.localYears()
            val metas = localYears.associateWith { scheduleRepo.loadMeta(it) }
            val lastSync = metas.values.maxOfOrNull { it.lastSyncAt } ?: 0L
            val lastSyncText = if (lastSync <= 0L) "使用内置排班表" else {
                "排班表已同步 · " + Instant.ofEpochMilli(lastSync).atZone(PLANT_ZONE)
                    .format(DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA))
            }
            val versionsText = snapshots.values.sortedBy { it.year }.joinToString(" · ") { s ->
                val rev = if (s.revision > 0) " v${s.revision}" else ""
                "${s.year}$rev"
            }.ifEmpty { "无数据" }
            _uiState.update {
                it.copy(
                    loading = false,
                    prefs = prefs,
                    snapshots = snapshots,
                    intervals = intervals,
                    planState = state,
                    nextAlarm = next,
                    health = health,
                    capability = PermissionUtils.capability(context),
                    gaps = plan.gaps,
                    anomalies = plan.anomalies,
                    lastSyncText = lastSyncText,
                    versionsText = versionsText,
                    batteryOptimized = PermissionUtils.isIgnoringBatteryOptimizations(context),
                    lastMaintenanceAt = state.lastMaintenanceAt,
                )
            }
        } catch (e: Exception) {
            _uiState.update { it.copy(loading = false, error = "加载失败：${e.message}") }
        }
    }

    /** 重建计划并通过调度事务落系统闹钟；失败保留旧计划 */
    suspend fun rebuildPlanInternal(now: Long = System.currentTimeMillis()): Boolean {
        val prefs = settingsRepo.current()
        val snapshots = scheduleRepo.loadAll()
        val intervals = intervalRepo.load()
        val plan = planBuilder.build(snapshots, prefs, intervals, Instant.ofEpochMilli(now))
        val result = scheduler.applyPlan(plan.alarms, now)
        // reconcile 在事务成功后补齐/修复；失败也尝试但不覆盖旧状态
        if (result.success) {
            try {
                scheduler.reconcile(now)
            } catch (_: Exception) {
            }
        }
        refreshUi()
        if (!result.success) {
            _uiState.update { it.copy(error = "调度未完成：${result.error ?: "未知错误"}") }
        } else {
            _uiState.update { it.copy(error = null) }
        }
        return result.success
    }

    suspend fun maintenance() {
        val now = System.currentTimeMillis()
        rebuildPlanInternal(now)
        try {
            stateLock.withLock {
                val s = stateRepo.loadState()
                stateRepo.saveState(s.copy(lastMaintenanceAt = now))
            }
        } catch (_: Exception) {
        }
        refreshUi()
    }

    suspend fun sync(manual: Boolean): Boolean {
        val prefs = settingsRepo.current()
        if (!manual && !prefs.autoSync) return true
        if (_uiState.value.syncing) return false
        _uiState.update { it.copy(syncing = true, message = if (manual) "正在同步…" else it.message) }
        val now = System.currentTimeMillis()
        val today = LocalDate.now(PLANT_ZONE)
        val needed = (listOf(today.year, today.plusDays(30).year)).distinct().sorted()
        var changed = false
        val updatedYears = mutableListOf<Int>()
        val errors = mutableListOf<String>()
        val missingYears = mutableListOf<Int>()
        try {
            for (year in needed) {
                val meta = scheduleRepo.loadMeta(year)
                when (val r = api.fetchLatest(prefs.serverUrl, year, meta.etag)) {
                    is ApiResult.Success -> {
                        val issues = validateSnapshot(r.snapshot)
                        if (r.snapshot.year != year || issues.isNotEmpty()) {
                            errors += "$year 年数据校验失败：${issues.firstOrNull() ?: "年份不符"}"
                        } else {
                            val saveIssues = scheduleRepo.saveSnapshot(r.snapshot)
                            if (saveIssues.isNotEmpty()) {
                                errors += "$year 年保存失败：${saveIssues.first()}"
                            } else {
                                scheduleRepo.saveMeta(
                                    year,
                                    ScheduleMeta(
                                        version = r.snapshot.version,
                                        etag = r.etag,
                                        lastSyncAt = now,
                                        lastCheckedAt = now,
                                        sourceName = r.snapshot.source?.fileName ?: "",
                                        revision = r.snapshot.revision,
                                    ),
                                )
                                changed = true
                                updatedYears += year
                            }
                        }
                    }
                    ApiResult.NotModified -> {
                        scheduleRepo.saveMeta(
                            year,
                            meta.copy(version = if (meta.version.isBlank()) scheduleRepo.loadYear(year)?.version ?: "" else meta.version, lastSyncAt = now, lastCheckedAt = now),
                        )
                    }
                    ApiResult.NotFound -> {
                        if (scheduleRepo.loadYear(year) == null) missingYears += year
                    }
                    is ApiResult.Error -> errors += "$year 年同步失败：${r.message}"
                }
            }
            if (changed) {
                rebuildPlanInternal(now)
                NotificationHelper.notifyScheduleUpdated(
                    context,
                    "已更新 ${updatedYears.joinToString("、") { "$it 年" }} 排班表；下次闹钟将按新表执行",
                )
            } else {
                refreshUi()
            }
            val summary = buildString {
                if (changed) append("排班表已更新（${updatedYears.joinToString("、")}）")
                else if (errors.isEmpty()) append("已检查，暂无更新")
                if (missingYears.isNotEmpty()) append("；${missingYears.joinToString("、")} 年排班表尚未发布")
                if (errors.isNotEmpty()) append(errors.joinToString("；"))
            }
            _uiState.update {
                it.copy(
                    syncing = false,
                    message = summary,
                    error = if (errors.isNotEmpty() && changed.not()) errors.first() else it.error,
                )
            }
            if (errors.isNotEmpty() && changed.not()) {
                refreshUi()
                _uiState.update { it.copy(message = summary, error = errors.first()) }
            }
            return errors.isEmpty()
        } catch (e: Exception) {
            _uiState.update { it.copy(syncing = false, error = "同步失败：${e.message}", message = "同步失败") }
            return false
        }
    }

    suspend fun handleSystemEvent(action: String) {
        try {
            rebuildPlanInternal(System.currentTimeMillis())
            scheduler.reconcile()
            refreshUi()
        } catch (e: Exception) {
            _uiState.update { it.copy(error = "系统事件处理失败：${e.message}") }
        }
    }

    fun requestReconcile() {
        appScope.launch {
            try {
                scheduler.reconcile()
                refreshUi()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun recoverRingings(context: Context) {
        if (AlarmService.isRinging()) return
        val now = System.currentTimeMillis()
        val toStart = mutableListOf<ScheduledOccurrence>()
        val missed = mutableListOf<ScheduledOccurrence>()
        stateLock.withLock {
            val state = stateRepo.loadState()
            val ringing = state.occurrences.values.filter { it.status == AlarmStatus.RINGING }
            if (ringing.isEmpty()) return
            var changed = false
            for (occ in ringing) {
                val started = occ.ringingStartedAt ?: 0L
                if (now - started <= 15 * 60_000L && toStart.isEmpty()) {
                    toStart += occ
                } else {
                    val updated = occ.copy(status = AlarmStatus.MISSED, handledAt = now, serviceHeartbeatAt = null)
                    missed += updated
                    changed = true
                }
            }
            if (changed) {
                val updatedMap = state.occurrences.toMutableMap()
                missed.forEach { updatedMap[it.occurrenceId] = it }
                stateRepo.saveState(state.copy(occurrences = updatedMap))
            }
        }
        missed.forEach { NotificationHelper.notifyMissed(context, it, "响铃被系统中断，已标记为错过") }
        for (occ in toStart) {
            try {
                val intent = Intent(context, AlarmService::class.java).apply {
                    action = top.jorinedu.alarmclock.platform.alarm.ACTION_RING
                    putExtra(EXTRA_OCCURRENCE_ID, occ.occurrenceId)
                    putExtra(EXTRA_REGISTRATION_ID, occ.registrationId)
                }
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                stateLock.withLock {
                    val state = stateRepo.loadState()
                    val cur = state.occurrences[occ.occurrenceId]
                    if (cur != null && cur.status == AlarmStatus.RINGING) {
                        val updated = cur.copy(status = AlarmStatus.MISSED, handledAt = now, serviceHeartbeatAt = null)
                        stateRepo.saveState(state.copy(occurrences = state.occurrences + (cur.occurrenceId to updated)))
                        NotificationHelper.notifyMissed(context, updated, "响铃恢复失败，已标记为错过")
                    }
                }
            }
        }
        if (missed.isNotEmpty() || toStart.isNotEmpty()) refreshUi()
    }

    suspend fun addTestAlarm(minutes: Int = 2): String? {
        val prefs = settingsRepo.current()
        val now = System.currentTimeMillis()
        val trigger = now + minutes * 60_000L
        val payload = AlarmPayload(
            label = "测试闹钟（${minutes} 分钟后）",
            vibrate = true,
            snoozeMinutes = prefs.snoozeMinutes.coerceAtLeast(1),
            triggerAt = trigger,
        )
        val sources = listOf(AlarmSourceRef(SourceType.INTERVAL, "debug-${UUID.randomUUID().toString().take(8)}"))
        val (occId, regId) = computeOccurrence(payload, sources)
        val occ = ScheduledOccurrence(
            occurrenceId = occId,
            registrationId = regId,
            triggerAt = trigger,
            payloadHash = computePayloadHash(payload),
            payload = payload,
            status = AlarmStatus.SCHEDULED,
            sources = sources,
            primarySource = sources.first(),
            kind = top.jorinedu.alarmclock.core.model.ShiftKind.REST,
            scheduledAt = now,
            isDebug = true,
        )
        try {
            stateLock.withLock {
                val state = stateRepo.loadState()
                stateRepo.saveState(state.copy(occurrences = state.occurrences + (occId to occ)))
            }
            scheduler.registerOccurrence(occ, trigger)
        } catch (e: Exception) {
            stateLock.withLock {
                val state = stateRepo.loadState()
                stateRepo.saveState(state.copy(occurrences = state.occurrences - occId))
            }
            val msg = if (e is SecurityException) "缺少精确闹钟权限，无法设置测试闹钟" else "测试闹钟设置失败：${e.message}"
            _uiState.update { it.copy(error = msg) }
            return msg
        }
        refreshUi()
        return null
    }

    suspend fun upsertInterval(alarm: IntervalAlarm) {
        val list = intervalRepo.load().filter { it.id != alarm.id } + alarm
        intervalRepo.save(list.sortedBy { it.label })
        rebuildPlanInternal()
    }

    suspend fun deleteInterval(id: String) {
        intervalRepo.save(intervalRepo.load().filter { it.id != id })
        rebuildPlanInternal()
    }

    suspend fun updateSettings(block: suspend () -> Unit) {
        block()
        rebuildPlanInternal()
    }

    fun currentUi(): AppUiState = _uiState.value
}
