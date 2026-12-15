package top.jorinedu.alarmclock.platform.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import top.jorinedu.alarmclock.MainActivity
import top.jorinedu.alarmclock.core.model.AlarmPayload
import top.jorinedu.alarmclock.core.model.AlarmSourceRef
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.PlanState
import top.jorinedu.alarmclock.core.model.PlanTransaction
import top.jorinedu.alarmclock.core.model.PlannedAlarm
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.core.model.SourceType
import top.jorinedu.alarmclock.core.model.TransactionState
import top.jorinedu.alarmclock.data.PlanStateRepository
import top.jorinedu.alarmclock.domain.computeOccurrence
import top.jorinedu.alarmclock.domain.computePayloadHash
import top.jorinedu.alarmclock.domain.computeRegistrationId
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

const val EXTRA_OCCURRENCE_ID = "extra_occurrence_id"
const val EXTRA_REGISTRATION_ID = "extra_registration_id"
const val EXTRA_PAYLOAD_HASH = "extra_payload_hash"
const val EXTRA_TRIGGER_AT = "extra_trigger_at"
const val ACTION_RING = "top.jorinedu.alarmclock.action.RING"

fun regRequestCode(registrationId: String): Int = registrationId.hashCode() and 0x7fffffff

fun ringIntent(context: Context, registrationId: String, occurrenceId: String, payloadHash: String, expectedTriggerAt: Long): Intent {
    return Intent(context, AlarmReceiver::class.java).apply {
        action = ACTION_RING
        data = Uri.parse("alarmclock://registration/$registrationId")
        putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
        putExtra(EXTRA_REGISTRATION_ID, registrationId)
        putExtra(EXTRA_PAYLOAD_HASH, payloadHash)
        putExtra(EXTRA_TRIGGER_AT, expectedTriggerAt)
    }
}

fun pendingBroadcast(context: Context, intent: Intent, flags: Int): PendingIntent? {
    return PendingIntent.getBroadcast(context, regRequestCode(intent.data?.lastPathSegment ?: intent.dataString ?: "0"), intent, flags)
}

fun alarmPayloadFromPlanned(planned: PlannedAlarm): AlarmPayload = AlarmPayload(
    soundUri = planned.soundUri,
    soundFallback = "default",
    vibrate = planned.vibrate,
    snoozeMinutes = planned.snoozeMinutes,
    shiftStart = planned.shiftStart,
    shiftEnd = planned.shiftEnd,
    label = planned.label,
    triggerAt = planned.triggerAt,
    snoozedUntil = null,
)

fun plannedToOccurrence(planned: PlannedAlarm, now: Long): ScheduledOccurrence {
    val payload = alarmPayloadFromPlanned(planned)
    val hash = computePayloadHash(payload)
    return ScheduledOccurrence(
        occurrenceId = planned.occurrenceId,
        registrationId = planned.registrationId,
        triggerAt = planned.triggerAt,
        payloadHash = hash,
        payload = payload,
        status = AlarmStatus.SCHEDULED,
        sources = planned.sources,
        primarySource = planned.primarySource,
        kind = planned.kind,
        scheduledAt = now,
        isDebug = false,
    )
}

data class ApplyResult(val success: Boolean, val state: PlanState, val error: String? = null)

class AlarmScheduler(
    private val context: Context,
    private val stateRepo: PlanStateRepository,
    val stateLock: ReentrantLock,
) {
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val showIntent: PendingIntent by lazy {
        PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun canScheduleExact(): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= 31) alarmManager.canScheduleExactAlarms() else true
    }

    /** 注册一个闹钟；失败抛异常，由事务/调用方补偿 */
    fun register(
        registrationId: String,
        occurrenceId: String,
        payloadHash: String,
        expectedTriggerAt: Long,
    ) {
        val intent = ringIntent(context, registrationId, occurrenceId, payloadHash, expectedTriggerAt)
        val op = PendingIntent.getBroadcast(
            context,
            regRequestCode(registrationId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        if (!canScheduleExact()) {
            throw SecurityException("exact alarm permission not granted")
        }
        alarmManager.setAlarmClock(
            AlarmManager.AlarmClockInfo(expectedTriggerAt, showIntent),
            op,
        )
    }

    fun registerOccurrence(occ: ScheduledOccurrence, expectedTriggerAt: Long = occ.payload.triggerAt) {
        register(occ.registrationId, occ.occurrenceId, occ.payloadHash, expectedTriggerAt)
    }

    fun cancel(registrationId: String, occurrenceId: String? = null) {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            data = Uri.parse("alarmclock://registration/$registrationId")
        }
        val op = PendingIntent.getBroadcast(
            context,
            regRequestCode(registrationId),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (op != null) {
            alarmManager.cancel(op)
            op.cancel()
        }
    }

    /**
     * 调度事务：PREPARED -> APPLYING -> VERIFIED -> COMMITTING(state.json 提交点)
     * -> COMMITTED -> CLEANING(逐个取消旧注册) -> DONE
     */
    fun applyPlan(desired: List<PlannedAlarm>, now: Long = System.currentTimeMillis()): ApplyResult {
        stateLock.withLock {
            try {
                recoverIfNeededLocked(now)
            } catch (e: Exception) {
                return ApplyResult(false, stateRepo.loadState(), e.message ?: e.javaClass.simpleName)
            }
            val oldState = stateRepo.loadState()
            val txId = UUID.randomUUID().toString()
            val previous = oldState.occurrences.values.toList()
            var tx = PlanTransaction(
                id = txId,
                createdAt = now,
                state = TransactionState.PREPARED,
                desired = desired,
                previous = previous,
            )
            stateRepo.saveTransaction(tx)
            val target = buildTargetOccurrences(desired, oldState, now)
            tx = tx.copy(state = TransactionState.APPLYING, attempts = tx.attempts + 1)
            stateRepo.saveTransaction(tx)
            try {
                registerTargetOccurrences(target, oldState, now)
            } catch (e: Exception) {
                tx = tx.copy(
                    state = TransactionState.FAILED,
                    lastError = e.message ?: e.javaClass.simpleName,
                )
                stateRepo.saveTransaction(tx)
                return ApplyResult(false, oldState, tx.lastError)
            }
            tx = tx.copy(state = TransactionState.VERIFIED)
            stateRepo.saveTransaction(tx)
            tx = tx.copy(state = TransactionState.COMMITTING)
            stateRepo.saveTransaction(tx)
            val newState = oldState.copy(
                committedPlan = desired,
                occurrences = target,
                committedTransactionId = tx.id,
                generation = oldState.generation + 1,
            )
            // 原子提交点：state.json 同时包含计划与 occurrences
            stateRepo.saveState(newState)
            tx = tx.copy(state = TransactionState.COMMITTED)
            stateRepo.saveTransaction(tx)
            tx = cleanupLocked(tx, newState)
            return ApplyResult(true, newState)
        }
    }

    private fun buildTargetOccurrences(
        desired: List<PlannedAlarm>,
        oldState: PlanState,
        now: Long,
    ): Map<String, ScheduledOccurrence> {
        val out = LinkedHashMap<String, ScheduledOccurrence>()
        val desiredIds = desired.map { it.occurrenceId }.toSet()
        for (p in desired) {
            val old = oldState.occurrences[p.occurrenceId]
            if (old != null && (old.status == AlarmStatus.RINGING || old.status == AlarmStatus.SNOOZED)) {
                // 保护正在响铃/稍后的 occurrence，不被新计划覆盖
                out[p.occurrenceId] = old
            } else {
                out[p.occurrenceId] = plannedToOccurrence(p, now)
            }
        }
        for (old in oldState.occurrences.values) {
            if (out.containsKey(old.occurrenceId)) continue
            val protected = old.status == AlarmStatus.RINGING || old.status == AlarmStatus.SNOOZED
            val debugActive = old.isDebug && old.status == AlarmStatus.SCHEDULED && old.payload.triggerAt > now - 60_000
            if (protected || debugActive) {
                out[old.occurrenceId] = old
            }
        }
        // 去掉已过期的非保护 debug 项
        val expiredDebug = out.values.filter {
            it.isDebug && it.status == AlarmStatus.SCHEDULED && it.payload.triggerAt <= now - 60_000
        }.map { it.occurrenceId }
        for (id in expiredDebug) out.remove(id)
        return out
    }

    private fun registerTargetOccurrences(
        target: Map<String, ScheduledOccurrence>,
        oldState: PlanState,
        now: Long,
    ) {
        for (occ in target.values.sortedBy { it.payload.triggerAt }) {
            if (occ.status == AlarmStatus.RINGING) continue
            val old = oldState.occurrences[occ.occurrenceId]
            if (occ.status == AlarmStatus.SCHEDULED && occ.payload.triggerAt <= now) continue
            if (occ.status == AlarmStatus.SNOOZED && occ.payload.triggerAt <= now) continue
            // 同 registrationId 且参数未变仍重新 setAlarmClock（幂等，确保重启/丢失后补齐）
            if (old != null && old.registrationId == occ.registrationId &&
                old.payloadHash == occ.payloadHash && old.status == occ.status &&
                old.payload.triggerAt == occ.payload.triggerAt && occ.status != AlarmStatus.SNOOZED
            ) {
                // 仍重新设置一次，保证系统侧存在；setAlarmClock 对同一 PendingIntent 幂等覆盖
            }
            registerOccurrence(occ)
        }
    }

    private fun cleanupLocked(tx: PlanTransaction, newState: PlanState): PlanTransaction {
        var current = tx
        val keepRegs = newState.occurrences.values.map { it.registrationId }.toSet()
        val protectedOldRegs = newState.occurrences.values
            .filter { it.status == AlarmStatus.RINGING || it.status == AlarmStatus.SNOOZED }
            .map { it.registrationId }.toSet()
        val toCancel = tx.previous.map { it.registrationId }.distinct()
            .filter { it !in keepRegs && it !in protectedOldRegs && it !in current.cancelledRegistrationIds }
        current = current.copy(state = TransactionState.CLEANING)
        stateRepo.saveTransaction(current)
        for (reg in toCancel) {
            try {
                cancel(reg)
            } catch (_: Exception) {
                // 清理失败不阻塞新计划，留给 Reconciler 重试
            }
            current = current.copy(cancelledRegistrationIds = current.cancelledRegistrationIds + reg)
            stateRepo.saveTransaction(current)
        }
        current = current.copy(state = TransactionState.DONE)
        stateRepo.saveTransaction(current)
        stateRepo.deleteTransaction()
        return current
    }

    private fun recoverIfNeededLocked(now: Long) {
        val existingTx = stateRepo.loadTransaction() ?: return
        val state = stateRepo.loadState()
        if (existingTx.state == TransactionState.DONE) {
            stateRepo.deleteTransaction()
            return
        }
        // 提交点已越过：state 已包含新计划，只需完成旧注册清理
        if (state.committedTransactionId == existingTx.id) {
            var tx = existingTx.copy(state = TransactionState.COMMITTING)
            stateRepo.saveTransaction(tx)
            tx = tx.copy(state = TransactionState.COMMITTED)
            stateRepo.saveTransaction(tx)
            cleanupLocked(tx, state)
            return
        }
        // 提交点未越过：旧 state 仍权威，重放注册并提交
        var tx = existingTx
        val target = buildTargetOccurrences(tx.desired, state, now)
        tx = tx.copy(state = TransactionState.APPLYING, attempts = tx.attempts + 1)
        stateRepo.saveTransaction(tx)
        try {
            registerTargetOccurrences(target, state, now)
        } catch (e: Exception) {
            tx = tx.copy(state = TransactionState.FAILED, lastError = e.message ?: e.javaClass.simpleName)
            stateRepo.saveTransaction(tx)
            throw e
        }
        tx = tx.copy(state = TransactionState.VERIFIED)
        stateRepo.saveTransaction(tx)
        tx = tx.copy(state = TransactionState.COMMITTING)
        stateRepo.saveTransaction(tx)
        val newState = state.copy(
            committedPlan = tx.desired,
            occurrences = target,
            committedTransactionId = tx.id,
            generation = state.generation + 1,
        )
        stateRepo.saveState(newState)
        tx = tx.copy(state = TransactionState.COMMITTED)
        stateRepo.saveTransaction(tx)
        cleanupLocked(tx, newState)
    }

    /** 对账：确保 state 中未来应响的 occurrence 都已注册；返回最新 state */
    fun reconcile(now: Long = System.currentTimeMillis()): PlanState {
        stateLock.withLock {
            try {
                recoverIfNeededLocked(now)
            } catch (_: Exception) {
            }
            val state = stateRepo.loadState()
            var changed = false
            val updated = LinkedHashMap<String, ScheduledOccurrence>()
            for (occ in state.occurrences.values) {
                var cur = occ
                if (cur.status == AlarmStatus.SCHEDULED || cur.status == AlarmStatus.SNOOZED) {
                    val expected = cur.payload.triggerAt
                    if (expected > now - 15 * 60_000L) {
                        try {
                            if (expected > now || (cur.status == AlarmStatus.SCHEDULED && expected <= now)) {
                                // 未来的正常注册；刚过去 15 分钟内的仍尝试保留，等 Receiver 处理
                                if (expected > now) registerOccurrence(cur)
                            }
                        } catch (_: Exception) {
                            // 权限等问题不在这里修改状态，由健康/权限 UI 提示
                        }
                    } else {
                        cur = cur.copy(status = AlarmStatus.MISSED, handledAt = now)
                        changed = true
                    }
                }
                updated[cur.occurrenceId] = cur
            }
            val newState = if (changed) state.copy(occurrences = updated) else state
            if (changed) stateRepo.saveState(newState)
            return newState
        }
    }

    fun cancelForOccurrence(occ: ScheduledOccurrence) {
        cancel(occ.registrationId, occ.occurrenceId)
    }
}
