package top.jorinedu.alarmclock.platform.sync

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.jorinedu.alarmclock.core.model.ScheduleSnapshot
import top.jorinedu.alarmclock.data.appJson
import java.net.HttpURLConnection
import java.net.URL

sealed class ApiResult {
    data class Success(val snapshot: ScheduleSnapshot, val etag: String) : ApiResult()
    data object NotModified : ApiResult()
    data object NotFound : ApiResult()
    data class Error(val message: String) : ApiResult()
}

class ScheduleApi {
    suspend fun fetchLatest(baseUrl: String, year: Int, etag: String?): ApiResult = withContext(Dispatchers.IO) {
        val base = baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) return@withContext ApiResult.Error("服务器地址为空")
        val url = URL("$base/api/v1/schedule/latest?year=$year")
        var conn: HttpURLConnection? = null
        try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 12_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "AlarmClock-Android/0.1")
                if (!etag.isNullOrBlank()) setRequestProperty("If-None-Match", etag)
            }
            val code = conn.responseCode
            when (code) {
                200 -> {
                    val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val snap = try {
                        appJson.decodeFromString(ScheduleSnapshot.serializer(), text)
                    } catch (e: Exception) {
                        return@withContext ApiResult.Error("响应 JSON 解析失败：${e.message}")
                    }
                    val responseEtag = conn.getHeaderField("ETag")?.ifBlank { null }
                        ?: "\"${snap.version}\""
                    ApiResult.Success(snap, responseEtag)
                }
                304 -> ApiResult.NotModified
                404 -> ApiResult.NotFound
                else -> {
                    val msg = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.take(200) ?: ""
                    ApiResult.Error("HTTP $code $msg".trim())
                }
            }
        } catch (e: Exception) {
            Log.w("ScheduleApi", "fetch failed: ${e.message}")
            ApiResult.Error(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }
}
