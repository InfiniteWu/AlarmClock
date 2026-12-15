package top.jorinedu.alarmclock

import android.app.Application
import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.jorinedu.alarmclock.data.AppContainer
import top.jorinedu.alarmclock.platform.ring.NotificationHelper
import top.jorinedu.alarmclock.platform.sync.ScheduleMaintenanceWorker
import top.jorinedu.alarmclock.platform.sync.ScheduleSyncWorker

class AlarmClockApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        NotificationHelper.createChannels(this)
        container = AppContainer(this)
        container.appScope.launch {
            container.initialize()
            try {
                val prefs = container.settingsRepo.current()
                ScheduleSyncWorker.enqueuePeriodic(this@AlarmClockApp, prefs.syncPeriodHours)
                ScheduleMaintenanceWorker.enqueuePeriodic(this@AlarmClockApp)
                if (prefs.autoSync) {
                    try {
                        container.sync(manual = false)
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
            delay(800)
            try {
                container.recoverRingings(this@AlarmClockApp)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        @Volatile
        private lateinit var instance: AlarmClockApp

        fun container(context: Context): AppContainer {
            val app = context.applicationContext as AlarmClockApp
            return app.container
        }
    }
}
