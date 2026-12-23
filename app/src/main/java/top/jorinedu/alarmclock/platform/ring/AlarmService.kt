package top.jorinedu.alarmclock.platform.ring

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import top.jorinedu.alarmclock.AlarmClockApp
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.data.appJson
import top.jorinedu.alarmclock.domain.computePayloadHash
import top.jorinedu.alarmclock.domain.computeRegistrationId
import top.jorinedu.alarmclock.platform.alarm.EXTRA_OCCURRENCE_ID
import top.jorinedu.alarmclock.platform.alarm.EXTRA_REGISTRATION_ID
import kotlinx.serialization.encodeToString
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock

class AlarmService : Service() {
    companion object {
        private const val TAG = "AlarmService"
        const val ACTION_DISMISS = "top.jorinedu.alarmclock.action.DISMISS"
        const val ACTION_SNOOZE = "top.jorinedu.alarmclock.action.SNOOZE"
        const val ACTION_PROMOTE = "top.jorinedu.alarmclock.action.PROMOTE"

        @Volatile
        var activeOccurrenceId: String? = null
            private set

        @Volatile
        var activeRegistrationId: String? = null
            private set

        fun isRinging(): Boolean = activeOccurrenceId != null

        fun dismissIntent(context: Context, occurrenceId: String, registrationId: String? = null): Intent =
            Intent(context, AlarmService::class.java).apply {
                action = ACTION_DISMISS
                putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
                if (registrationId != null) putExtra(EXTRA_REGISTRATION_ID, registrationId)
            }

        fun snoozeIntent(context: Context, occurrenceId: String, registrationId: String? = null): Intent =
            Intent(context, AlarmService::class.java).apply {
                action = ACTION_SNOOZE
                putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
                if (registrationId != null) putExtra(EXTRA_REGISTRATION_ID, registrationId)
            }
    }

    private lateinit var player: AlarmAudioPlayer
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var currentOccurrenceId: String? = null
    private var timeoutRunnable: Runnable? = null
    private var heartbeatRunnable: Runnable? = null
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        player = AlarmAudioPlayer(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val occurrenceId = intent?.getStringExtra(EXTRA_OCCURRENCE_ID)
        val registrationId = intent?.getStringExtra(EXTRA_REGISTRATION_ID)
        when (action) {
            ACTION_PROMOTE -> {
                // 由可见的 AlarmActivity 触发：此时应用在前台，允许把已运行的服务提升为前台服务
                try {
                    startForegroundCompat(NotificationHelper.buildPreparingNotification(this, occurrenceId, registrationId))
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "promote startForeground failed", e)
                }
                if (occurrenceId != null) io.execute { promote(occurrenceId, registrationId) }
                return START_NOT_STICKY
            }
            ACTION_DISMISS -> {
                if (occurrenceId != null) handleDismiss(occurrenceId) else stopRinging()
                return START_NOT_STICKY
            }
            ACTION_SNOOZE -> {
                if (occurrenceId != null) handleSnooze(occurrenceId) else stopRinging()
                return START_NOT_STICKY
            }
        }
        if (occurrenceId != null && activeOccurrenceId == occurrenceId && player.isPlaying) {
            // 重复 RING 启动（例如 RingRecovery 与正常触发竞争）：保留真实响铃通知，不覆盖成“准备中”
            return START_NOT_STICKY
        }
        // 响铃入口：先尽快进入前台，再异步校验/播放
        startForegroundCompat(NotificationHelper.buildPreparingNotification(this, occurrenceId, registrationId))
        if (occurrenceId == null) {
            stopRinging()
            return START_NOT_STICKY
        }
        io.execute { startRing(occurrenceId, registrationId) }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(notification: android.app.Notification) {
        // 响铃时通过 MediaPlayer 播放闹钟音频，统一使用 mediaPlayback 类型（API 29+ 均支持，
        // Android 14+ 对应 FOREGROUND_SERVICE_MEDIA_PLAYBACK 普通权限）。部分 ROM 在后台
        // 可能拒绝提升为前台服务，这里捕获异常并退回普通通知，音频仍继续播放。
        try {
            startForeground(
                NotificationHelper.NOTIF_ID_ALARM,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            foregroundStarted = true
        } catch (e: Exception) {
            // 调用方随后会单独 notify 真实闹钟通知，保证仍有“关闭/稍后”入口。
            Log.w(TAG, "startForeground denied by system: ${e.message}")
        }
    }

    private fun startRing(occurrenceId: String, registrationId: String?) {
        val container = AlarmClockApp.container(this)
        val occ: ScheduledOccurrence? = container.stateLock.withLock {
            val state = container.stateRepo.loadState()
            val o = state.occurrences[occurrenceId]
            if (o == null || o.status != AlarmStatus.RINGING) {
                null
            } else if (registrationId != null && o.registrationId != registrationId) {
                null
            } else {
                val updated = o.copy(serviceHeartbeatAt = System.currentTimeMillis())
                container.stateRepo.saveState(
                    state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                )
                updated
            }
        }
        if (occ == null) {
            Log.w(TAG, "service started for invalid occurrence $occurrenceId, stopping")
            handler.post { stopRinging() }
            return
        }
        currentOccurrenceId = occurrenceId
        activeOccurrenceId = occurrenceId
        activeRegistrationId = occ.registrationId
        handler.post {
            startForegroundCompat(NotificationHelper.buildAlarmNotification(this, occ))
            // 即使系统（如 MIUI 后台限制）拒绝 startForeground，也单独发通知保证用户能看到关闭/稍后入口
            NotificationHelper.updateAlarmNotification(this, occ)
            scheduleHeartbeat(occurrenceId)
            scheduleTimeout(occurrenceId)
        }
        io.execute { player.start(occ.payload) }
    }

    private fun promote(occurrenceId: String, registrationId: String?) {
        try {
            val container = AlarmClockApp.container(this)
            val occ = container.stateLock.withLock {
                val o = container.stateRepo.loadState().occurrences[occurrenceId]
                if (o != null && o.status == AlarmStatus.RINGING &&
                    (registrationId == null || o.registrationId == registrationId)
                ) o else null
            } ?: return
            handler.post {
                try {
                    startForegroundCompat(NotificationHelper.buildAlarmNotification(this, occ))
                    NotificationHelper.updateAlarmNotification(this, occ)
                } catch (e: Exception) {
                    Log.w(TAG, "promote failed", e)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun scheduleHeartbeat(occurrenceId: String) {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (currentOccurrenceId != occurrenceId) return
                io.execute {
                    try {
                        val container = AlarmClockApp.container(this@AlarmService)
                        container.stateLock.withLock {
                            val state = container.stateRepo.loadState()
                            val occ = state.occurrences[occurrenceId]
                            if (occ != null && occ.status == AlarmStatus.RINGING) {
                                val updated = occ.copy(serviceHeartbeatAt = System.currentTimeMillis())
                                container.stateRepo.saveState(
                                    state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                                )
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
                if (currentOccurrenceId == occurrenceId) handler.postDelayed(this, 15_000L)
            }
        }
        heartbeatRunnable = r
        handler.postDelayed(r, 15_000L)
    }

    private fun scheduleTimeout(occurrenceId: String) {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (currentOccurrenceId != occurrenceId) return@Runnable
            Log.w(TAG, "ring timeout after 10 minutes")
            val container = AlarmClockApp.container(this)
            val occ = container.stateRepo.loadState().occurrences[occurrenceId]
            if (occ != null && occ.payload.snoozeMinutes > 0) {
                handleSnooze(occurrenceId, automatic = true)
            } else {
                markMissedAndStop(occurrenceId, "闹钟超时未处理")
            }
        }
        timeoutRunnable = r
        handler.postDelayed(r, 10 * 60 * 1000L)
    }

    private fun handleDismiss(occurrenceId: String) {
        io.execute {
            val container = AlarmClockApp.container(this)
            container.stateLock.withLock {
                val state = container.stateRepo.loadState()
                val occ = state.occurrences[occurrenceId]
                if (occ != null && (occ.status == AlarmStatus.RINGING || occ.status == AlarmStatus.SNOOZED)) {
                    val updated = occ.copy(
                        status = AlarmStatus.DISMISSED,
                        handledAt = System.currentTimeMillis(),
                        serviceHeartbeatAt = null,
                    )
                    container.stateRepo.saveState(
                        state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                    )
                }
            }
            handler.post {
                stopRinging()
                container.requestReconcile()
            }
        }
    }

    private fun handleSnooze(occurrenceId: String, automatic: Boolean = false) {
        io.execute {
            val container = AlarmClockApp.container(this)
            var registered = false
            var snoozeOcc: ScheduledOccurrence? = null
            var oldReg: String? = null
            container.stateLock.withLock {
                val state = container.stateRepo.loadState()
                val occ = state.occurrences[occurrenceId]
                if (occ == null || occ.status != AlarmStatus.RINGING) return@withLock
                val now = System.currentTimeMillis()
                val snoozeMinutes = occ.payload.snoozeMinutes.coerceIn(1, 60)
                val newTrigger = now + snoozeMinutes * 60_000L
                val newPayload = occ.payload.copy(triggerAt = newTrigger, snoozedUntil = newTrigger)
                val newHash = computePayloadHash(newPayload)
                val newReg = computeRegistrationId(occ.occurrenceId, newHash)
                val newOcc = occ.copy(
                    registrationId = newReg,
                    payloadHash = newHash,
                    payload = newPayload,
                    status = AlarmStatus.SNOOZED,
                    snoozedUntil = newTrigger,
                    ringingStartedAt = null,
                    serviceHeartbeatAt = null,
                    handledAt = now,
                )
                container.stateRepo.saveState(
                    state.copy(occurrences = state.occurrences + (occurrenceId to newOcc))
                )
                snoozeOcc = newOcc
                oldReg = occ.registrationId
                try {
                    container.scheduler.cancel(occ.registrationId)
                    container.scheduler.registerOccurrence(newOcc, newTrigger)
                    registered = true
                } catch (e: Exception) {
                    Log.e(TAG, "snooze register failed", e)
                    val missed = newOcc.copy(status = AlarmStatus.MISSED, handledAt = now)
                    container.stateRepo.saveState(
                        state.copy(occurrences = state.occurrences + (occurrenceId to missed))
                    )
                }
            }
            if (!registered) {
                snoozeOcc?.let { NotificationHelper.notifyMissed(this, it, "稍后提醒设置失败，请检查精确闹钟权限") }
            }
            handler.post { stopRinging() }
        }
    }

    private fun markMissedAndStop(occurrenceId: String, reason: String) {
        io.execute {
            val container = AlarmClockApp.container(this)
            val missedOcc: ScheduledOccurrence? = container.stateLock.withLock {
                val state = container.stateRepo.loadState()
                val occ = state.occurrences[occurrenceId]
                if (occ != null && occ.status == AlarmStatus.RINGING) {
                    val updated = occ.copy(
                        status = AlarmStatus.MISSED,
                        handledAt = System.currentTimeMillis(),
                        serviceHeartbeatAt = null,
                    )
                    container.stateRepo.saveState(
                        state.copy(occurrences = state.occurrences + (occurrenceId to updated))
                    )
                    updated
                } else null
            }
            if (missedOcc != null) {
                NotificationHelper.notifyMissed(this, missedOcc, reason)
            }
            handler.post { stopRinging() }
        }
    }

    private fun stopRinging() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        timeoutRunnable = null
        heartbeatRunnable = null
        try {
            player.stop()
        } catch (_: Exception) {
        }
        currentOccurrenceId = null
        activeOccurrenceId = null
        activeRegistrationId = null
        try {
            if (foregroundStarted) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
            }
            // 即使 startForeground 被 ROM 拒绝、走的是普通通知兜底，也要移除响铃通知
            getSystemService(android.app.NotificationManager::class.java).cancel(NotificationHelper.NOTIF_ID_ALARM)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    override fun onDestroy() {
        timeoutRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        try {
            player.stop()
        } catch (_: Exception) {
        }
        activeOccurrenceId = null
        activeRegistrationId = null
        io.shutdown()
        super.onDestroy()
    }
}
