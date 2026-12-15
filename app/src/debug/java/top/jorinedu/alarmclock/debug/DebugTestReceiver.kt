package top.jorinedu.alarmclock.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import top.jorinedu.alarmclock.AlarmClockApp

/** debug-only: adb shell am broadcast -a top.jorinedu.alarmclock.DEBUG_TEST_ALARM --ei minutes 2 */
class DebugTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pending = goAsync()
        val minutes = intent?.getIntExtra("minutes", 2) ?: 2
        val appContext = context.applicationContext
        scope.launch {
            try {
                val error = AlarmClockApp.container(appContext).addTestAlarm(minutes)
                Log.i(TAG, "debug test alarm scheduled in $minutes min, error=$error")
            } catch (e: Exception) {
                Log.e(TAG, "debug test alarm failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val TAG = "DebugTestReceiver"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
