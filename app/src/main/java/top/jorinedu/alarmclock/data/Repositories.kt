package top.jorinedu.alarmclock.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.jorinedu.alarmclock.core.model.AlarmPreferences
import top.jorinedu.alarmclock.core.model.DEFAULT_LEAD_MINUTES
import top.jorinedu.alarmclock.core.model.DEFAULT_SNOOZE_MINUTES
import top.jorinedu.alarmclock.core.model.IntervalAlarm
import top.jorinedu.alarmclock.core.model.PlanState
import top.jorinedu.alarmclock.core.model.PlanTransaction
import top.jorinedu.alarmclock.core.model.PLANT_ZONE
import top.jorinedu.alarmclock.core.model.ScheduleMeta
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.core.model.ShiftKind
import top.jorinedu.alarmclock.domain.validateSnapshot
import java.io.File
import java.io.FileOutputStream

val appJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
    isLenient = true
}

fun atomicWrite(file: File, text: String) {
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, "${file.name}.tmp")
    FileOutputStream(tmp).use { out ->
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
    }
    if (file.exists()) {
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    } else {
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }
}

fun readTextOrNull(file: File): String? = try {
    if (file.exists()) file.readText(Charsets.UTF_8) else null
} catch (_: Exception) {
    null
}

class ScheduleRepository(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "schedule")

    private fun snapshotFile(year: Int) = File(dir, "$year.json")
    private fun metaFile(year: Int) = File(dir, "meta-$year.json")

    fun ensureBundled() {
        dir.mkdirs()
        for (year in listOf(2026, 2027)) {
            val dst = snapshotFile(year)
            if (dst.exists() && loadYear(year) != null) continue
            try {
                context.assets.open("schedules/$year.json").use { input ->
                    val text = input.readBytes().toString(Charsets.UTF_8)
                    val snap = appJson.decodeFromString(ScheduleSnapshot.serializer(), text)
                    if (validateSnapshot(snap).isEmpty()) {
                        atomicWrite(dst, text)
                        if (!metaFile(year).exists()) {
                            saveMeta(
                                year,
                                ScheduleMeta(
                                    version = snap.version,
                                    etag = "\"${snap.version}\"",
                                    lastSyncAt = 0L,
                                    lastCheckedAt = 0L,
                                    sourceName = "内置示例",
                                    revision = snap.revision,
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // asset missing in some build variant; keep going
            }
        }
    }

    fun loadYear(year: Int): ScheduleSnapshot? {
        val text = readTextOrNull(snapshotFile(year)) ?: return null
        return try {
            val snap = appJson.decodeFromString(ScheduleSnapshot.serializer(), text)
            if (snap.year != year) null else snap
        } catch (_: Exception) {
            null
        }
    }

    fun loadAll(): Map<Int, ScheduleSnapshot> {
        ensureBundled()
        val years = dir.listFiles()?.mapNotNull { it.name.removeSuffix(".json").toIntOrNull() } ?: emptyList()
        val out = sortedMapOf<Int, ScheduleSnapshot>()
        for (y in years) {
            val snap = loadYear(y) ?: continue
            if (validateSnapshot(snap).isEmpty()) out[y] = snap
        }
        return out
    }

    fun saveSnapshot(snapshot: ScheduleSnapshot): List<String> {
        val errors = validateSnapshot(snapshot)
        if (errors.isNotEmpty()) return errors
        ensureDir()
        atomicWrite(snapshotFile(snapshot.year), appJson.encodeToString(ScheduleSnapshot.serializer(), snapshot))
        return emptyList()
    }

    private fun ensureDir() {
        dir.mkdirs()
    }

    fun loadMeta(year: Int): ScheduleMeta {
        val text = readTextOrNull(metaFile(year)) ?: return ScheduleMeta()
        return try {
            appJson.decodeFromString(ScheduleMeta.serializer(), text)
        } catch (_: Exception) {
            ScheduleMeta()
        }
    }

    fun saveMeta(year: Int, meta: ScheduleMeta) {
        ensureDir()
        atomicWrite(metaFile(year), appJson.encodeToString(ScheduleMeta.serializer(), meta))
    }

    fun localYears(): List<Int> {
        ensureDir()
        return dir.listFiles()
            ?.mapNotNull { it.name.takeIf { n -> n.matches(Regex("\\d{4}\\.json")) }?.removeSuffix(".json")?.toIntOrNull() }
            ?.sorted() ?: emptyList()
    }
}

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    private val dataStore get() = context.applicationContext.settingsDataStore

    private object Keys {
        val team = stringPreferencesKey("team")
        val enabledKinds = stringSetPreferencesKey("enabled_kinds")
        val leadDay = intPreferencesKey("lead_day")
        val leadNight = intPreferencesKey("lead_night")
        val leadRegular = intPreferencesKey("lead_regular")
        val vibrate = booleanPreferencesKey("vibrate")
        val snoozeMinutes = intPreferencesKey("snooze_minutes")
        val serverUrl = stringPreferencesKey("server_url")
        val syncPeriodHours = intPreferencesKey("sync_period_hours")
        val autoSync = booleanPreferencesKey("auto_sync")
    }

    val preferences: Flow<AlarmPreferences> = dataStore.data.map { p ->
        val kinds = p[Keys.enabledKinds]?.mapNotNull { name ->
            try {
                ShiftKind.valueOf(name)
            } catch (_: Exception) {
                null
            }
        }?.toSet() ?: setOf(ShiftKind.DAY, ShiftKind.NIGHT, ShiftKind.REGULAR)
        val d = p[Keys.leadDay] ?: DEFAULT_LEAD_MINUTES
        val n = p[Keys.leadNight] ?: DEFAULT_LEAD_MINUTES
        val r = p[Keys.leadRegular] ?: DEFAULT_LEAD_MINUTES
        AlarmPreferences(
            team = p[Keys.team] ?: "1班",
            enabledKinds = kinds,
            leadMinutes = mapOf(
                ShiftKind.DAY to d,
                ShiftKind.NIGHT to n,
                ShiftKind.REGULAR to r,
            ),
            soundByKind = emptyMap(),
            vibrate = p[Keys.vibrate] ?: true,
            snoozeMinutes = p[Keys.snoozeMinutes] ?: DEFAULT_SNOOZE_MINUTES,
            zoneId = PLANT_ZONE.id,
            serverUrl = p[Keys.serverUrl] ?: "https://alarm.jorinedu.top",
            syncPeriodHours = p[Keys.syncPeriodHours] ?: 12,
            autoSync = p[Keys.autoSync] ?: true,
        )
    }

    suspend fun current(): AlarmPreferences = preferences.first()

    suspend fun setTeam(team: String) = dataStore.edit { it[Keys.team] = team }

    suspend fun setEnabledKinds(kinds: Set<ShiftKind>) = dataStore.edit {
        it[Keys.enabledKinds] = kinds.map { k -> k.name }.toSet()
    }

    suspend fun setLeadMinutes(kinds: Map<ShiftKind, Int>) = dataStore.edit {
        it[Keys.leadDay] = (kinds[ShiftKind.DAY] ?: DEFAULT_LEAD_MINUTES).coerceIn(0, 180)
        it[Keys.leadNight] = (kinds[ShiftKind.NIGHT] ?: DEFAULT_LEAD_MINUTES).coerceIn(0, 180)
        it[Keys.leadRegular] = (kinds[ShiftKind.REGULAR] ?: DEFAULT_LEAD_MINUTES).coerceIn(0, 180)
    }

    suspend fun setVibrate(value: Boolean) = dataStore.edit { it[Keys.vibrate] = value }

    suspend fun setSnoozeMinutes(value: Int) = dataStore.edit { it[Keys.snoozeMinutes] = value.coerceIn(1, 60) }

    suspend fun setServerUrl(value: String) = dataStore.edit { it[Keys.serverUrl] = value.trim().trimEnd('/') }

    suspend fun setAutoSync(value: Boolean) = dataStore.edit { it[Keys.autoSync] = value }

    suspend fun setSyncPeriodHours(value: Int) = dataStore.edit { it[Keys.syncPeriodHours] = if (value == 24) 24 else 12 }
}

class PlanStateRepository(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "plan")
    val stateFile: File get() = File(dir, "state.json")
    val transactionFile: File get() = File(dir, "transaction.json")

    fun loadState(): PlanState {
        val text = readTextOrNull(stateFile)
        if (text != null) {
            try {
                val s = appJson.decodeFromString(PlanState.serializer(), text)
                if (s.schemaVersion <= 1) return s
            } catch (_: Exception) {
            }
        }
        return PlanState()
    }

    fun saveState(state: PlanState) {
        atomicWrite(stateFile, appJson.encodeToString(PlanState.serializer(), state))
    }

    fun loadTransaction(): PlanTransaction? {
        val text = readTextOrNull(transactionFile) ?: return null
        return try {
            appJson.decodeFromString(PlanTransaction.serializer(), text)
        } catch (_: Exception) {
            null
        }
    }

    fun saveTransaction(tx: PlanTransaction) {
        atomicWrite(transactionFile, appJson.encodeToString(PlanTransaction.serializer(), tx))
    }

    fun deleteTransaction() {
        transactionFile.delete()
    }
}

class IntervalAlarmRepository(private val context: Context) {
    private val file: File get() = File(context.filesDir, "alarms/interval.json")

    fun load(): List<IntervalAlarm> {
        val text = readTextOrNull(file) ?: return emptyList()
        return try {
            appJson.decodeFromString(ListSerializer(IntervalAlarm.serializer()), text)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(list: List<IntervalAlarm>) {
        atomicWrite(file, appJson.encodeToString(ListSerializer(IntervalAlarm.serializer()), list))
    }
}
