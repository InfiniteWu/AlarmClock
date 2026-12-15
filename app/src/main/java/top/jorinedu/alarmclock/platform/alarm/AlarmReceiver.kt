package top.jorinedu.alarmclock.platform.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import top.jorinedu.alarmclock.AlarmClockApp
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.platform.ring.AlarmService
import top.jorinedu.alarmclock.platform.ring.NotificationHelper
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import kotlin.math.abs

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val occurrenceId = intent.getStringExtra(EXTRA_OCCURRENCE_ID) ?: return
        val registrationId = intent.getStringExtra(EXTRA_REGISTRATION_ID) ?: return
        val payloadHash = intent.getStringExtra(EXTRA_PAYLOAD_HASH) ?: return
        val triggerAt = intent.getLongExtra(EXTRA_TRIGGER_AT, -1L)
        if (triggerAt <= 0) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        receiverScope.launch {
            try {
                withTimeout(8_000L) {
                    handle(appContext, occurrenceId, registrationId, payloadHash, triggerAt)
                }
            } catch (e: Exception) {
                Log.e(TAG, "receiver handling failed/timeout: ${e.message}", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private data class ValidationOutcome(
        val accepted: ScheduledOccurrence? = null,
        val previousStatus: AlarmStatus? = null,
        val missed: ScheduledOccurrence? = null,
        val needsReconcile: Boolean = false,
    )

    private suspend fun handle(
        context: Context,
        occurrenceId: String,
        registrationId: String,
        payloadHash: String,
        triggerAt: Long,
    ) {
        val container = AlarmClockApp.container(context)
        val now = System.currentTimeMillis()
        var outcome = ValidationOutcome()
        val locked = container.stateLock.tryLock(1, TimeUnit.SECONDS)
        if (!locked) {
            Log.w(TAG, "state lock busy, trigger reconcile")
            container.requestReconcile()
            return
        }
        try {
            val state = container.stateRepo.loadState()
            val occ = state.occurrences[occurrenceId]
            if (occ == null) {
                outcome = ValidationOutcome(needsReconcile = true)
            } else if (occ.registrationId != registrationId || occ.payloadHash != payloadHash) {
                Log.w(TAG, "stale registration for $occurrenceId")
                outcome = ValidationOutcome(needsReconcile = true)
            } else if (occ.status == AlarmStatus.RINGING) {
                Log.d(TAG, "duplicate delivery while RINGING, ignore")
            } else if (occ.status != AlarmStatus.SCHEDULED && occ.status != AlarmStatus.SNOOZED) {
                outcome = ValidationOutcome(needsReconcile = true)
            } else if (abs(occ.payload.triggerAt - triggerAt) > 1_000L) {
                Log.w(TAG, "triggerAt mismatch state=${occ.payload.triggerAt} intent=$triggerAt")
                outcome = ValidationOutcome(needsReconcile = true)
            } else if (abs(now - triggerAt) > 15 * 60_000L) {
                val missed = occ.copy(
                    status = AlarmStatus.MISSED,
                    handledAt = now,
                    serviceHeartbeatAt = null,
                )
                container.stateRepo.saveState(
                    state.copy(occurrences = state.occurrences + (occurrenceId to missed))
                )
                outcome = ValidationOutcome(missed = missed)
            } else {
                val updated = occ.copy(
                    status = AlarmStatus.RINGING,
                    ringingStartedAt = now,
                    serviceHeartbeatAt = now,
                    handledAt = null,
                )
                container.stateRepo.saveState(
                    state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                )
                outcome = ValidationOutcome(accepted = updated, previousStatus = occ.status)
            }
        } finally {
            container.stateLock.unlock()
        }

        outcome.missed?.let {
            NotificationHelper.notifyMissed(context, it, "已错过闹钟（延迟超过 15 分钟）")
        }
        if (outcome.needsReconcile) container.requestReconcile()
        val accepted = outcome.accepted ?: return
        try {
            val serviceIntent = Intent(context, AlarmService::class.java).apply {
                action = ACTION_RING
                putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
                putExtra(EXTRA_REGISTRATION_ID, registrationId)
            }
            ContextCompat.startForegroundService(context, serviceIntent)
            // 尝试直接把响铃界面带到前台（MIUI 需“后台弹出界面”权限；普通 Android 若被后台启动限制拦截会安全失败）。
            // 若成功，AlarmActivity 会再次触发 AlarmService 进入前台，绕过部分 ROM 的后台 FGS 限制。
            try {
                val activityIntent = Intent(context, top.jorinedu.alarmclock.platform.ring.AlarmActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
                    putExtra(EXTRA_REGISTRATION_ID, registrationId)
                }
                context.startActivity(activityIntent)
            } catch (e: Exception) {
                Log.w(TAG, "direct AlarmActivity launch blocked: ${e.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "startForegroundService failed", e)
            compensateStartFailure(context, occurrenceId, registrationId)
        }
    }

    private fun compensateStartFailure(context: Context, occurrenceId: String, registrationId: String) {
        val container = AlarmClockApp.container(context)
        var missed: ScheduledOccurrence? = null
        container.stateLock.withLock {
            val state = container.stateRepo.loadState()
            val occ = state.occurrences[occurrenceId]
            if (occ != null && occ.status == AlarmStatus.RINGING && occ.registrationId == registrationId) {
                val updated = occ.copy(
                    status = AlarmStatus.MISSED,
                    handledAt = System.currentTimeMillis(),
                    serviceHeartbeatAt = null,
                )
                container.stateRepo.saveState(
                    state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                )
                missed = updated
            }
        }
        missed?.let { NotificationHelper.notifyMissed(context, it, "闹钟服务启动失败，已标记为错过") }
    }

    companion object {
        private const val TAG = "AlarmReceiver"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
