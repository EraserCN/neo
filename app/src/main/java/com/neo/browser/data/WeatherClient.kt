package com.neo.browser.data

import android.content.Context
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 主页天气组件数据源：IP 定位（ipwho.is）+ Open-Meteo 当前天气（无需 API Key）。
 * 结果缓存 30 分钟，失败时返回 null，由调用方静默隐藏组件。
 */
object WeatherClient {

    private const val CACHE_PREFS = "neo_weather_prefs"
    private const val KEY_CACHE_JSON = "weather_cache"
    private const val KEY_CACHE_TIME = "weather_cache_time"
    private const val CACHE_TTL_MS = 30 * 60 * 1000L

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    data class WeatherInfo(
        val city: String,
        val temperatureC: Double,
        val weatherCode: Int,
        val isDay: Boolean
    )

    /** WMO weather code -> 中文描述 */
    fun describeZh(code: Int): String = when (code) {
        0 -> "晴"
        1 -> "多云转晴"
        2 -> "多云"
        3 -> "阴"
        45, 48 -> "雾"
        51, 53, 55 -> "毛毛雨"
        56, 57 -> "冻毛毛雨"
        61 -> "小雨"
        63 -> "中雨"
        65 -> "大雨"
        66, 67 -> "冻雨"
        71, 73, 75 -> "雪"
        77 -> "雪粒"
        80 -> "阵雨"
        81 -> "强阵雨"
        82 -> "暴雨"
        85, 86 -> "阵雪"
        95 -> "雷暴"
        96, 99 -> "雷暴伴冰雹"
        else -> "—"
    }

    /** WMO weather code -> 英文描述 */
    fun describeEn(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mostly Clear"
        2 -> "Partly Cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55 -> "Drizzle"
        56, 57 -> "Freezing Drizzle"
        61 -> "Light Rain"
        63 -> "Rain"
        65 -> "Heavy Rain"
        66, 67 -> "Freezing Rain"
        71, 73, 75 -> "Snow"
        77 -> "Snow Grains"
        80 -> "Rain Showers"
        81 -> "Heavy Showers"
        82 -> "Violent Showers"
        85, 86 -> "Snow Showers"
        95 -> "Thunderstorm"
        96, 99 -> "Thunderstorm + Hail"
        else -> "—"
    }

    fun iconFor(code: Int): String = when (code) {
        0 -> "☀️"
        1, 2 -> "🌤️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> "🌧️"
        71, 73, 75, 77, 85, 86 -> "🌨️"
        95, 96, 99 -> "⛈️"
        else -> "🌡️"
    }

    /**
     * 获取当前天气（同步阻塞，需在 IO 线程调用）。
     * 优先读取 30 分钟内的缓存；forceRefresh=true 时强制刷新。
     */
    fun fetchWeather(context: Context, forceRefresh: Boolean = false): WeatherInfo? {
        val prefs = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        if (!forceRefresh) {
            val cached = prefs.getString(KEY_CACHE_JSON, null)
            val ts = prefs.getLong(KEY_CACHE_TIME, 0L)
            if (!cached.isNullOrBlank() && System.currentTimeMillis() - ts < CACHE_TTL_MS) {
                return tryParse(cached)
            }
        }
        return try {
            // 1. IP 定位
            val locReq = Request.Builder()
                .url("https://ipwho.is/")
                .header("User-Agent", "NeoBrowser")
                .build()
            val locObj = client.newCall(locReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            }
            if (locObj.get("success")?.asBoolean != true) return null
            val lat = locObj.get("latitude")?.asDouble ?: return null
            val lon = locObj.get("longitude")?.asDouble ?: return null
            val city = locObj.get("city")?.asString.orEmpty().ifBlank {
                locObj.get("region")?.asString.orEmpty().ifBlank { "—" }
            }

            // 2. Open-Meteo 当前天气
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code,is_day"
            val wxReq = Request.Builder()
                .url(url)
                .header("User-Agent", "NeoBrowser")
                .build()
            val wxObj = client.newCall(wxReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
            }
            val current = wxObj.getAsJsonObject("current") ?: return null
            val info = WeatherInfo(
                city = city,
                temperatureC = current.get("temperature_2m")?.asDouble ?: return null,
                weatherCode = current.get("weather_code")?.asInt ?: 0,
                isDay = (current.get("is_day")?.asInt ?: 1) == 1
            )
            val cacheJson = """{"city":${JsonParser.parseString("\"${info.city.replace("\\", "\\\\").replace("\"", "\\\"")}\"")},""" +
                """"temp":${info.temperatureC},"code":${info.weatherCode},"isDay":${info.isDay}}"""
            prefs.edit()
                .putString(KEY_CACHE_JSON, cacheJson)
                .putLong(KEY_CACHE_TIME, System.currentTimeMillis())
                .apply()
            info
        } catch (_: Exception) {
            null
        }
    }

    private fun tryParse(json: String): WeatherInfo? {
        return try {
            val o = JsonParser.parseString(json).asJsonObject
            WeatherInfo(
                city = o.get("city")?.asString.orEmpty(),
                temperatureC = o.get("temp")?.asDouble ?: return null,
                weatherCode = o.get("code")?.asInt ?: 0,
                isDay = o.get("isDay")?.asBoolean ?: true
            )
        } catch (_: Exception) {
            null
        }
    }
}