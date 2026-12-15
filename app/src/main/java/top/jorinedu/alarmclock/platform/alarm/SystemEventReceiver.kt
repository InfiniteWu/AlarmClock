package top.jorinedu.alarmclock.platform.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.jorinedu.alarmclock.AlarmClockApp

/** 重启、升级、时间/时区变化、精确闹钟权限授予广播后重建/对账 */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val pending = goAsync()
        val appContext = context.applicationContext
        scope.launch {
            try {
                AlarmClockApp.container(appContext).handleSystemEvent(action)
            } catch (e: Exception) {
                Log.e(TAG, "handle system event failed: $action", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "SystemEventReceiver"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
