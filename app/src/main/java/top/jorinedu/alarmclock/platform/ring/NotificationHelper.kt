package top.jorinedu.alarmclock.platform.ring

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import top.jorinedu.alarmclock.MainActivity
import top.jorinedu.alarmclock.R
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.platform.alarm.EXTRA_OCCURRENCE_ID
import top.jorinedu.alarmclock.platform.alarm.EXTRA_REGISTRATION_ID
import top.jorinedu.alarmclock.platform.alarm.regRequestCode

object NotificationHelper {
    const val CHANNEL_ALARM = "alarm"
    const val CHANNEL_UPDATES = "schedule_updates"
    const val CHANNEL_MISSED = "missed"
    const val NOTIF_ID_ALARM = 1001
    const val NOTIF_ID_UPDATE = 1002
    private const val NOTIF_ID_MISSED_BASE = 2000

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val alarm = NotificationChannel(CHANNEL_ALARM, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "闹钟响铃通知"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        val updates = NotificationChannel(CHANNEL_UPDATES, "排班更新", NotificationManager.IMPORTANCE_LOW).apply {
            description = "排班表更新提醒（不响铃）"
        }
        val missed = NotificationChannel(CHANNEL_MISSED, "错过/中断提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "闹钟错过或被系统中断的提示"
        }
        nm.createNotificationChannel(alarm)
        nm.createNotificationChannel(updates)
        nm.createNotificationChannel(missed)
    }

    private fun activityPendingIntent(
        context: Context,
        occurrenceId: String,
        registrationId: String?,
    ): PendingIntent {
        val intent = Intent(context, AlarmActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
            putExtra(EXTRA_REGISTRATION_ID, registrationId)
        }
        return PendingIntent.getActivity(
            context,
            regRequestCode(registrationId ?: occurrenceId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun activityPendingIntent(context: Context, occ: ScheduledOccurrence): PendingIntent =
        activityPendingIntent(context, occ.occurrenceId, occ.registrationId)

    fun buildPreparingNotification(
        context: Context,
        occurrenceId: String? = null,
        registrationId: String? = null,
    ): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("闹钟")
            .setContentText("正在准备响铃…")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSound(null)
            .setOngoing(true)
        if (occurrenceId != null) {
            // 起始通知也携带 fullScreenIntent：锁屏/息屏时由系统直接拉起响铃页，
            // 避免部分 ROM 只在通知首次发布时评估全屏 Intent。
            val fullScreen = activityPendingIntent(context, occurrenceId, registrationId)
            builder
                .setFullScreenIntent(fullScreen, true)
                .setContentIntent(fullScreen)
        }
        return builder.build()
    }

    fun buildAlarmNotification(context: Context, occ: ScheduledOccurrence): Notification {
        val fullScreen = activityPendingIntent(context, occ)
        val content = activityPendingIntent(context, occ)
        val dismiss = PendingIntent.getService(
            context,
            100 + regRequestCode(occ.registrationId),
            Intent(context, AlarmService::class.java).apply {
                action = AlarmService.ACTION_DISMISS
                putExtra(EXTRA_OCCURRENCE_ID, occ.occurrenceId)
                putExtra(EXTRA_REGISTRATION_ID, occ.registrationId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val snooze = PendingIntent.getService(
            context,
            200 + regRequestCode(occ.registrationId),
            Intent(context, AlarmService::class.java).apply {
                action = AlarmService.ACTION_SNOOZE
                putExtra(EXTRA_OCCURRENCE_ID, occ.occurrenceId)
                putExtra(EXTRA_REGISTRATION_ID, occ.registrationId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ALARM)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle(occ.payload.label.ifBlank { "闹钟" })
            .setContentText("点击查看 · 关闭或稍后提醒")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSound(null)
            .setFullScreenIntent(fullScreen, true)
            .setContentIntent(content)
            .addAction(0, "关闭", dismiss)
            .addAction(0, "稍后 ${occ.payload.snoozeMinutes} 分钟", snooze)
            .build()
    }

    fun updateAlarmNotification(context: Context, occ: ScheduledOccurrence) {
        try {
            context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID_ALARM, buildAlarmNotification(context, occ))
        } catch (_: SecurityException) {
        }
    }

    fun notifyMissed(context: Context, occ: ScheduledOccurrence, text: String) {
        val content = PendingIntent.getActivity(
            context,
            regRequestCode(occ.registrationId),
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle(occ.payload.label.ifBlank { "闹钟" })
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(content)
            .build()
        safeNotify(context, NOTIF_ID_MISSED_BASE + regRequestCode(occ.registrationId) % 1000, n)
    }

    fun notifyScheduleUpdated(context: Context, text: String) {
        val content = PendingIntent.getActivity(
            context,
            3001,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_notification_alarm)
            .setContentTitle("排班表已更新")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(content)
            .build()
        safeNotify(context, NOTIF_ID_UPDATE, n)
    }

    private fun safeNotify(context: Context, id: Int, n: Notification) {
        try {
            context.getSystemService(NotificationManager::class.java).notify(id, n)
        } catch (_: SecurityException) {
            // Android 13+ 通知权限未授予；UI 会提示
        }
    }
}
