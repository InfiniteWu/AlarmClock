package top.jorinedu.alarmclock.platform.ring

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.jorinedu.alarmclock.AlarmClockApp
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.ScheduledOccurrence
import top.jorinedu.alarmclock.platform.alarm.EXTRA_OCCURRENCE_ID
import top.jorinedu.alarmclock.platform.alarm.EXTRA_REGISTRATION_ID
import top.jorinedu.alarmclock.ui.theme.AlarmClockTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLockScreenPresentation()
        val occurrenceId = intent?.getStringExtra(EXTRA_OCCURRENCE_ID)
        val registrationId = intent?.getStringExtra(EXTRA_REGISTRATION_ID)
        if (occurrenceId != null) {
            try {
                val promote = Intent(this, AlarmService::class.java).apply {
                    action = AlarmService.ACTION_PROMOTE
                    putExtra(EXTRA_OCCURRENCE_ID, occurrenceId)
                    if (registrationId != null) putExtra(EXTRA_REGISTRATION_ID, registrationId)
                }
                ContextCompat.startForegroundService(this, promote)
            } catch (_: Exception) {
            }
        }
        setContent {
            AlarmClockTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF0B1520)) {
                    AlarmRingingScreen(
                        occurrenceId = occurrenceId,
                        registrationId = registrationId,
                        onDismiss = { id, reg ->
                            startService(AlarmService.dismissIntent(this, id, reg))
                            finish()
                        },
                        onSnooze = { id, reg ->
                            startService(AlarmService.snoozeIntent(this, id, reg))
                            finish()
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockScreenPresentation()
    }

    /**
     * 直接覆盖在锁屏之上显示，不要调用 KeyguardManager.requestDismissKeyguard()：
     * 在设置了 PIN/图案/密码的安全锁屏上，它会弹出系统解锁凭证界面盖住响铃页，
     * 用户必须先解锁才能看到闹钟。showWhenLocked + turnScreenOn 可让响铃页直接显示在锁屏上，
     * 关闭/稍后按钮也无需解锁即可操作。
     */
    private fun applyLockScreenPresentation() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
        )
    }
}

@Composable
private fun AlarmRingingScreen(
    occurrenceId: String?,
    registrationId: String?,
    onDismiss: (String, String?) -> Unit,
    onSnooze: (String, String?) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = remember { AlarmClockApp.container(context) }
    val occurrence by produceState<ScheduledOccurrence?>(initialValue = null, occurrenceId) {
        value = withContext(Dispatchers.IO) {
            if (occurrenceId == null) null else container.stateRepo.loadState().occurrences[occurrenceId]
        }
    }
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = LocalTime.now()
            delay(1000L)
        }
    }
    val timeText = now.format(DateTimeFormatter.ofPattern("HH:mm"))
    val label = occurrence?.payload?.label?.ifBlank { "闹钟" } ?: "闹钟"
    val snoozeMinutes = occurrence?.payload?.snoozeMinutes ?: 10
    val stillRinging = occurrence == null || occurrence?.status == AlarmStatus.RINGING

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(32.dp))
            Text(
                text = timeText,
                color = Color(0xFFF7FBF9),
                fontSize = 88.sp,
                fontWeight = FontWeight.Light,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = label,
                color = Color(0xFF9CC9F5),
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (stillRinging) "闹钟响铃中" else "已处理",
                color = Color(0xFFAFC5D9),
                fontSize = 16.sp,
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            if (occurrenceId != null && stillRinging) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = { onSnooze(occurrenceId, registrationId) },
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF7FBF9)),
                    ) {
                        Text("稍后 $snoozeMinutes 分钟", fontSize = 18.sp)
                    }
                    Button(
                        onClick = { onDismiss(occurrenceId, registrationId) },
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp),
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9CC9F5), contentColor = Color(0xFF0B2238)),
                    ) {
                        Text("关闭闹钟", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            Text(
                text = "关闭后本次闹钟停止；稍后会在设定分钟后再次响铃。",
                color = Color(0xFF7F9DB8),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
