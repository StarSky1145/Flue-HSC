package com.example.wlauncher.hsc.bridge

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class BridgeForecastDay(val label: String, val cond: String, val hi: String, val lo: String, val code: Int? = null)
data class BridgeForecastHour(val time: String, val temp: String, val code: Int? = null, val isDay: Boolean? = null)

data class WeatherBridgeSnapshot(
    val city: String,
    val temp: String,
    val condition: String,
    val highLow: String,
    val updated: String,
    val weatherCode: Int?,
    val isDay: Boolean?,
    val forecast: List<BridgeForecastDay>,
    val hourly: List<BridgeForecastHour>,
)

/** Read-only client for Weather Wear's exported bridge provider. Returns null when unavailable. */
object WeatherBridgeClient {
    private val URI: Uri = Uri.parse("content://com.sky.weatherwear.bridge/weather")

    fun read(context: Context): WeatherBridgeSnapshot? = runCatching {
        val json = context.contentResolver.query(URI, arrayOf("json"), null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else c.getString(0)
        } ?: return null
        val o = JSONObject(json)
        if (!o.optBoolean("available", false)) return null
        val city = o.optString("city").takeIf { it.isNotBlank() } ?: return null
        WeatherBridgeSnapshot(
            city = city,
            temp = o.optString("temp"),
            condition = o.optString("condition"),
            highLow = o.optString("highLow"),
            updated = o.optString("updated"),
            weatherCode = o.optInt("weatherCode", -1).takeIf { it >= 0 },
            isDay = if (o.has("isDay")) o.optBoolean("isDay", true) else null,
            forecast = parseDays(o.optJSONArray("forecast")),
            hourly = parseHours(o.optJSONArray("hourly")),
        )
    }.getOrNull()

    private fun parseDays(arr: JSONArray?): List<BridgeForecastDay> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(BridgeForecastDay(o.optString("label"), o.optString("cond"), o.optString("hi"), o.optString("lo"), o.optInt("code", -1).takeIf { it >= 0 }))
            }
        }
    }

    private fun parseHours(arr: JSONArray?): List<BridgeForecastHour> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(BridgeForecastHour(o.optString("time"), o.optString("temp"), o.optInt("code", -1).takeIf { it >= 0 }, if (o.has("day")) o.optBoolean("day", true) else null))
            }
        }
    }
}
