package top.jorinedu.alarmclock

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.jorinedu.alarmclock.core.model.AlarmStatus
import top.jorinedu.alarmclock.core.model.CoverageGap
import top.jorinedu.alarmclock.core.model.GapKind
import top.jorinedu.alarmclock.core.model.IntervalAlarm
import top.jorinedu.alarmclock.core.model.PLANT_ZONE
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.core.model.ShiftKind
import top.jorinedu.alarmclock.core.model.gapRangeLabel
import top.jorinedu.alarmclock.core.model.shiftKindLabel
import top.jorinedu.alarmclock.data.AppContainer
import top.jorinedu.alarmclock.data.AppUiState
import top.jorinedu.alarmclock.domain.AlarmPlanBuilder
import top.jorinedu.alarmclock.domain.IntervalCalculator
import top.jorinedu.alarmclock.domain.formatAlarmTime
import top.jorinedu.alarmclock.domain.formatTime
import top.jorinedu.alarmclock.domain.shiftBlockForDate
import top.jorinedu.alarmclock.platform.permissions.PermissionUtils
import top.jorinedu.alarmclock.ui.theme.AlarmClockTheme
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = AlarmClockApp.container(this)
        setContent {
            AlarmClockTheme {
                val state by container.uiState.collectAsState()
                val lifecycleOwner = LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            container.appScope.launch { container.refreshUi() }
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AlarmClockRoot(container, state)
                }
            }
        }
    }
}

@Composable
private fun AlarmClockRoot(container: AppContainer, state: AppUiState) {
    var tab by rememberSaveable { mutableStateOf("home") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        scope.launch { container.refreshUi() }
    }
    val requestNotification: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            PermissionUtils.openNotificationSettings(context)
        }
    }
    val navItems = listOf("home" to "首页", "schedule" to "排班", "custom" to "自定义", "settings" to "设置")
    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                tonalElevation = 0.dp,
            ) {
                navItems.forEach { (key, label) ->
                    NavigationBarItem(
                        selected = tab == key,
                        onClick = { tab = key },
                        icon = { Text(label.take(1), fontWeight = FontWeight.Bold) },
                        label = { Text(label) },
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (tab) {
                "home" -> HomeScreen(container, state, requestNotification)
                "schedule" -> ScheduleScreen(container, state)
                "custom" -> CustomScreen(container, state)
                else -> SettingsScreen(container, state, requestNotification)
            }
        }
    }
}

@Composable
private fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            now = System.currentTimeMillis()
        }
    }
    return now
}

private fun formatCountdown(ms: Long): String {
    if (ms <= 0) return "即将响铃"
    val totalMin = ms / 60000
    val days = totalMin / (24 * 60)
    val hours = (totalMin % (24 * 60)) / 60
    val mins = totalMin % 60
    val secs = (ms / 1000) % 60
    return buildString {
        if (days > 0) append("${days}天 ")
        if (days > 0 || hours > 0) append("${hours}小时 ")
        append("${mins}分 ${secs}秒")
    }
}

@Composable
private fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun TeamSelector(
    team: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf("1班", "2班", "3班", "4班", "5班").forEach { t ->
            val selected = team == t
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface
                    )
                    .border(
                        width = 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        shape = RoundedCornerShape(12.dp),
                    )
                    .clickable { onSelect(t) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = t,
                    maxLines = 1,
                    softWrap = false,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(container: AppContainer, state: AppUiState, requestNotification: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val now = rememberNow()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        // 顶部：品牌 + 当前班组 + 刷新（对齐：左信息、右动作）
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "排班闹钟",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${state.prefs.team} · ${if (state.syncing) "正在同步…" else state.lastSyncText}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { scope.launch { container.sync(manual = true) } }, enabled = !state.syncing) {
                Text(if (state.syncing) "同步中" else "刷新", fontWeight = FontWeight.Bold)
            }
        }

        // 下次闹钟：唯一视觉焦点（Contrast / Proximity）
        val next = state.nextAlarm
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    "下次闹钟",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                )
                Spacer(Modifier.height(6.dp))
                if (next == null) {
                    Text(
                        "暂无未来闹钟",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "请确认排班表已同步，且精确闹钟与通知权限已开启。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                } else {
                    Text(
                        formatAlarmTime(next.payload.triggerAt),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        next.payload.label.ifBlank { shiftKindLabel(next.kind) },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    val start = next.payload.shiftStart
                    val end = next.payload.shiftEnd
                    if (start != null && end != null) {
                        val crossDay = top.jorinedu.alarmclock.domain.formatDate(start) != top.jorinedu.alarmclock.domain.formatDate(end)
                        Text(
                            if (crossDay) "班次 ${formatTime(start)} – 次日 ${formatTime(end)}" else "班次 ${formatTime(start)} – ${formatTime(end)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "还有 ${formatCountdown(next.payload.triggerAt - now)}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        if (next.status == AlarmStatus.SNOOZED) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "稍后提醒中",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }

        // 闹钟状态：只展示用户需要知道的结果，不展示开发诊断字段
        val health = state.health
        SectionCard("闹钟状态") {
            if (health == null) {
                Text("正在加载排班表…", style = MaterialTheme.typography.bodyMedium)
            } else {
                val statusText = when {
                    health.missingRegistrationCount > 0 -> "有 ${health.missingRegistrationCount} 个闹钟尚未设置成功"
                    health.expectedCount == 0 -> "暂无可用排班数据"
                    else -> "未来 30 天已设置 ${health.registeredCount} 个闹钟"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .width(10.dp)
                            .height(10.dp)
                            .background(
                                if (health.critical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                RoundedCornerShape(50),
                            ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = if (health.critical) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            // 仅在有数据缺口/异常时显示，文案保持用户可理解
            val gaps = state.gaps.take(4)
            if (gaps.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("排班提示", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
                gaps.forEach { gap ->
                    Text("· ${gap.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (state.anomalies.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "排班表存在异常，请联系管理员更新排班表",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // 权限提醒：只在有缺失时出现
        val cap = state.capability
        if (cap != null && (!cap.exactAlarmAllowed || !cap.notificationsAllowed || !cap.fullScreenAllowed)) {
            SectionCard("需要处理的设置") {
                if (!cap.exactAlarmAllowed) {
                    Text("精确闹钟权限未开启，闹钟不会准时响铃。", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { PermissionUtils.openExactAlarmSettings(context) }) { Text("开启精确闹钟") }
                    Spacer(Modifier.height(8.dp))
                }
                if (!cap.notificationsAllowed) {
                    Text("通知权限未开启，响铃提醒可能看不到。", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { requestNotification() }) { Text("开启通知") }
                    Spacer(Modifier.height(8.dp))
                }
                if (!cap.fullScreenAllowed) {
                    Text("全屏通知未开启，锁屏时可能只显示通知。")
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { PermissionUtils.openFullScreenSettings(context) }) { Text("开启全屏通知") }
                }
            }
        }

        // 同步失败时给用户一个简短说明；原始错误只作为内部状态，不在首页暴露
        if (state.error != null && state.message == null) {
            Text(
                "排班表同步暂时失败，已继续使用本地排班表；请检查网络后下拉刷新。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun ScheduleScreen(container: AppContainer, state: AppUiState) {
    val today = remember { LocalDate.now(PLANT_ZONE) }
    var yearMonth by rememberSaveable { mutableStateOf(today.year * 100 + today.monthValue) }
    var selectedDay by rememberSaveable { mutableStateOf(today.dayOfMonth) }
    val ym = remember(yearMonth) { YearMonth.of(yearMonth / 100, yearMonth % 100) }
    val snapshot = state.snapshots[ym.year]
    val month = snapshot?.months?.firstOrNull { it.month == ym.monthValue }
    val team = state.prefs.team
    val codes = month?.shifts?.get(team)
    val selectedDate = try {
        ym.atDay(selectedDay.coerceIn(1, ym.lengthOfMonth()))
    } catch (_: Exception) {
        ym.atDay(1)
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = {
                val prev = ym.minusMonths(1)
                yearMonth = prev.year * 100 + prev.monthValue
                selectedDay = 1
            }) { Text("上月") }
            Text("${ym.year} 年 ${ym.monthValue} 月 · $team", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = {
                val next = ym.plusMonths(1)
                yearMonth = next.year * 100 + next.monthValue
                selectedDay = 1
            }) { Text("下月") }
        }
        Spacer(Modifier.height(10.dp))
        TeamSelector(
            team = team,
            onSelect = { t ->
                container.appScope.launch { container.updateSettings { container.settingsRepo.setTeam(t) } }
            },
        )
        Spacer(Modifier.height(10.dp))
        if (snapshot == null) {
            Text("${ym.year} 年排班表尚未发布", color = MaterialTheme.colorScheme.error)
        } else if (month == null || codes == null) {
            val gap = state.gaps.firstOrNull { it.year == ym.year && it.month == ym.monthValue }
            Text("${ym.year} 年 ${ym.monthValue} 月暂无 $team 排班数据", color = MaterialTheme.colorScheme.error)
            if (gap != null) Text(gap.message, style = MaterialTheme.typography.bodySmall)
        } else {
            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("一", "二", "三", "四", "五", "六", "日").forEach { w ->
                    Text(w, modifier = Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(4.dp))
            val firstDow = ym.atDay(1).dayOfWeek.value // 1=Mon..7=Sun
            val offset = firstDow - 1
            val total = offset + ym.lengthOfMonth()
            val rows = (total + 6) / 7
            for (r in 0 until rows) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    for (c in 0..6) {
                        val idx = r * 7 + c
                        val day = idx - offset + 1
                        if (day in 1..ym.lengthOfMonth()) {
                            val code = codes.getOrNull(day - 1) ?: ""
                            val isToday = selectedDate.year == today.year && selectedDate.monthValue == today.monthValue && selectedDate.dayOfMonth == day
                            val bg = codeColor(code)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(0.82f)
                                    .padding(2.dp)
                                    .background(bg, RoundedCornerShape(8.dp))
                                    .border(
                                        width = if (isToday) 2.dp else 0.dp,
                                        color = if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        shape = RoundedCornerShape(8.dp),
                                    )
                                    .clickable { selectedDay = day }
                                    .padding(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(day.toString(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(code, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = textColorForCode(code))
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f).aspectRatio(0.82f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            val selectedCode = codes.getOrNull(selectedDate.dayOfMonth - 1) ?: ""
            SectionCard("${selectedDate} 排班详情") {
                Text("$team · $selectedCode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                val blocks = shiftBlockForDate(state.snapshots, team, selectedDate)
                if (blocks.isNotEmpty()) {
                    blocks.forEach { block ->
                        val lead = state.prefs.leadMinutes[block.kind] ?: 75
                        val alarmAt = block.start.minusSeconds(lead * 60L).toEpochMilli()
                        val label = when (block.kind) {
                            ShiftKind.NIGHT -> "中班（跨日连续夜班）"
                            else -> shiftKindLabel(block.kind)
                        }
                        Text(label, fontWeight = FontWeight.Bold)
                        Text("班次：${formatTime(block.start.toEpochMilli())} – ${if (block.startDate != block.endDate) "次日 " else ""}${formatTime(block.end.toEpochMilli())}")
                        Text("闹钟：${formatAlarmTime(alarmAt)}（提前 $lead 分钟）", color = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    Text(
                        when (selectedCode) {
                            "学" -> "学习日不设闹钟"
                            "休", "息" -> "休息日不设闹钟"
                            else -> "当天暂无班次安排"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        val legendRows = listOf(
            listOf("白" to "白班 08–22", "中" to "中班 22–24", "夜" to "夜 00–08"),
            listOf("常" to "常白 08–17", "学" to "学习日"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            legendRows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    row.forEach { (code, text) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .width(14.dp)
                                    .height(14.dp)
                                    .background(codeColor(code), RoundedCornerShape(3.dp)),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun codeColor(code: String): Color = when (code) {
    "白" -> Color(0xFFE3F0FF)
    "中", "夜" -> Color(0xFFDAD6FF)
    "常" -> Color(0xFFFFE8C7)
    "学" -> Color(0xFFDCE9F6)
    "休", "息" -> Color(0xFFE9ECEC)
    else -> Color(0xFFF1F1F1)
}

private fun textColorForCode(code: String): Color = when (code) {
    "白" -> Color(0xFF12406E)
    "中", "夜" -> Color(0xFF32268A)
    "常" -> Color(0xFF754500)
    "学" -> Color(0xFF36536B)
    else -> Color(0xFF4A5553)
}

@Composable
private fun CustomScreen(container: AppContainer, state: AppUiState) {
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<IntervalAlarm?>(null) }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("自定义循环闹钟", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Button(onClick = { editing = null; showDialog = true }) { Text("新建") }
        }
        Text("每 N 天同一时间响铃，可自定义起始日期、间隔与时间。", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        if (state.intervals.isEmpty()) {
            Text("还没有自定义循环闹钟", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val calc = remember { IntervalCalculator() }
        state.intervals.forEach { alarm ->
            SectionCard(alarm.label.ifBlank { "每 ${alarm.intervalDays} 天" }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("每 ${alarm.intervalDays} 天 · %02d:%02d".format(alarm.hour, alarm.minute), fontWeight = FontWeight.Bold)
                        Text("锚点 ${alarm.anchorDate}", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = alarm.enabled,
                        onCheckedChange = { enabled ->
                            scope.launch { container.upsertInterval(alarm.copy(enabled = enabled)) }
                        },
                    )
                }
                val next = calc.nextOccurrences(alarm, Instant.now(), 3)
                if (next.isNotEmpty()) {
                    Text(
                        "接下来：" + next.joinToString("、") { it.format(DateTimeFormatter.ofPattern("M月d日 HH:mm")) },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { editing = alarm; showDialog = true }) { Text("编辑") }
                    TextButton(onClick = { scope.launch { container.deleteInterval(alarm.id) } }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (showDialog) {
        IntervalEditDialog(
            initial = editing,
            onDismiss = { showDialog = false },
            onSave = { alarm ->
                showDialog = false
                scope.launch { container.upsertInterval(alarm) }
            },
        )
    }
}

@Composable
private fun IntervalEditDialog(
    initial: IntervalAlarm?,
    onDismiss: () -> Unit,
    onSave: (IntervalAlarm) -> Unit,
) {
    val today = remember { LocalDate.now(PLANT_ZONE) }
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var hour by remember { mutableStateOf(initial?.hour?.toString() ?: "7") }
    var minute by remember { mutableStateOf(initial?.minute?.toString() ?: "0") }
    var anchor by remember { mutableStateOf(initial?.anchorDate ?: today.toString()) }
    var days by remember { mutableStateOf(initial?.intervalDays?.toString() ?: "4") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建循环闹钟" else "编辑循环闹钟") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("名称") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hour,
                        onValueChange = { hour = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("时 (0-23)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = minute,
                        onValueChange = { minute = it.filter { c -> c.isDigit() }.take(2) },
                        label = { Text("分 (0-59)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(value = anchor, onValueChange = { anchor = it }, label = { Text("锚点日期 yyyy-MM-dd") }, singleLine = true)
                OutlinedTextField(
                    value = days,
                    onValueChange = { days = it.filter { c -> c.isDigit() }.take(3) },
                    label = { Text("每 N 天") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(onClick = {
                val h = hour.toIntOrNull()
                val m = minute.toIntOrNull()
                val d = days.toIntOrNull()
                val parsedAnchor = try { LocalDate.parse(anchor.trim()) } catch (_: Exception) { null }
                if (h == null || h !in 0..23 || m == null || m !in 0..59) {
                    error = "时间格式不正确"
                } else if (d == null || d !in 1..365) {
                    error = "间隔天数需为 1–365"
                } else if (parsedAnchor == null) {
                    error = "锚点日期格式应为 yyyy-MM-dd"
                } else {
                    onSave(
                        IntervalAlarm(
                            id = initial?.id ?: UUID.randomUUID().toString().take(8),
                            label = label.trim().ifBlank { "每 $d 天" },
                            hour = h,
                            minute = m,
                            anchorDate = parsedAnchor.toString(),
                            intervalDays = d,
                            enabled = initial?.enabled ?: true,
                            soundUri = initial?.soundUri,
                            vibrate = initial?.vibrate ?: true,
                            snoozeMinutes = initial?.snoozeMinutes ?: 10,
                        )
                    )
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun SettingsScreen(container: AppContainer, state: AppUiState, requestNotification: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs = state.prefs
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
    ) {
        Text(
            "设置",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(10.dp))

        SectionCard("我的班组") {
            TeamSelector(
                team = prefs.team,
                onSelect = { t ->
                    scope.launch { container.updateSettings { container.settingsRepo.setTeam(t) } }
                },
            )
        }

        SectionCard("班次闹钟") {
            listOf(
                ShiftKind.DAY to "白班 08:00–22:00",
                ShiftKind.NIGHT to "中班（连续夜班）22:00–次日 08:00",
                ShiftKind.REGULAR to "常白班 08:00–17:00",
            ).forEach { (kind, label) ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = kind in prefs.enabledKinds,
                        onCheckedChange = { on ->
                            val newSet = if (on) prefs.enabledKinds + kind else prefs.enabledKinds - kind
                            scope.launch { container.updateSettings { container.settingsRepo.setEnabledKinds(newSet) } }
                        },
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text("学习日、休息日不设闹钟。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        SectionCard("提前量与响铃") {
            listOf(
                ShiftKind.DAY to "白班",
                ShiftKind.NIGHT to "中班",
                ShiftKind.REGULAR to "常白班",
            ).forEach { (kind, label) ->
                val lead = prefs.leadMinutes[kind] ?: 75
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    OutlinedButton(onClick = {
                        val newMap = prefs.leadMinutes + (kind to (lead - 5).coerceAtLeast(0))
                        scope.launch { container.updateSettings { container.settingsRepo.setLeadMinutes(newMap) } }
                    }) { Text("−5") }
                    Text(
                        "$lead 分钟",
                        modifier = Modifier.padding(horizontal = 10.dp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    OutlinedButton(onClick = {
                        val newMap = prefs.leadMinutes + (kind to (lead + 5).coerceAtMost(180))
                        scope.launch { container.updateSettings { container.settingsRepo.setLeadMinutes(newMap) } }
                    }) { Text("+5") }
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("稍后提醒", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                OutlinedButton(onClick = {
                    scope.launch { container.updateSettings { container.settingsRepo.setSnoozeMinutes(prefs.snoozeMinutes - 1) } }
                }) { Text("−") }
                Text(
                    "${prefs.snoozeMinutes} 分钟",
                    modifier = Modifier.padding(horizontal = 10.dp),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedButton(onClick = {
                    scope.launch { container.updateSettings { container.settingsRepo.setSnoozeMinutes(prefs.snoozeMinutes + 1) } }
                }) { Text("+") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("震动", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(checked = prefs.vibrate, onCheckedChange = { on ->
                    scope.launch { container.updateSettings { container.settingsRepo.setVibrate(on) } }
                })
            }
        }

        SectionCard("同步") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("自动同步排班表", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (state.syncing) "正在同步…" else state.lastSyncText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = prefs.autoSync, onCheckedChange = { on ->
                    scope.launch {
                        container.settingsRepo.setAutoSync(on)
                        container.refreshUi()
                    }
                })
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { scope.launch { container.sync(manual = true) } },
                enabled = !state.syncing,
            ) { Text(if (state.syncing) "同步中…" else "立即同步") }
        }

        SectionCard("权限与系统设置") {
            val cap = state.capability
            val exactOk = cap?.exactAlarmAllowed == true
            val notifOk = cap?.notificationsAllowed == true
            val fullOk = cap?.fullScreenAllowed == true
            PermissionStatusRow("精确闹钟", if (exactOk) "已开启" else "未开启", exactOk)
            PermissionStatusRow("通知", if (notifOk) "已开启" else "未开启", notifOk)
            PermissionStatusRow("全屏通知", if (fullOk) "已开启" else "未开启", fullOk)
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { PermissionUtils.openExactAlarmSettings(context) }) { Text("精确闹钟") }
                OutlinedButton(onClick = { requestNotification() }) { Text("通知") }
                OutlinedButton(onClick = { PermissionUtils.openFullScreenSettings(context) }) { Text("全屏通知") }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "小米 / 澎湃系统建议",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "锁屏响铃需要允许「锁屏显示」和「后台弹出界面」；同时允许自启动，并将省电策略设为无限制，闹钟更稳定。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (!PermissionUtils.openOemPermissionEditor(context)) {
                        Toast.makeText(context, "请在系统设置中手动开启后台弹出界面", Toast.LENGTH_SHORT).show()
                        PermissionUtils.openAppDetails(context)
                    }
                }) { Text("权限设置") }
                OutlinedButton(onClick = {
                    if (!PermissionUtils.openAutostartSettings(context)) {
                        Toast.makeText(context, "请在手机管家中开启自启动", Toast.LENGTH_SHORT).show()
                        PermissionUtils.openAppDetails(context)
                    }
                }) { Text("自启动") }
                OutlinedButton(onClick = { PermissionUtils.openBatterySettings(context) }) { Text("省电策略") }
            }
        }

        SectionCard("使用提示") {
            Text(
                "闹钟依赖系统精确闹钟与通知权限。重启后首次解锁前、强制停止应用、关机或电量耗尽时不会响铃；请保持必要权限开启。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PermissionStatusRow(name: String, value: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}
