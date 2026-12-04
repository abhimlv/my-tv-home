package com.mytvhome

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/** City-level coordinates only; never the user's precise location. */
data class City(val name: String, val lat: Double, val lon: Double)

val CITIES = listOf(City("Mumbai", 19.08, 72.88))

data class DayForecast(val date: LocalDate, val code: Int, val max: Double, val min: Double)

data class WeatherNow(
    val city: String,
    val temp: Double,
    val feels: Double,
    val humidity: Int,
    val code: Int,
    val isDay: Boolean,
    val days: List<DayForecast>,
)

object Weather {
    /** Open-Meteo: free for non-commercial use, no key, < 10k calls/day. Data CC BY 4.0. */
    fun fetchRaw(city: City): String {
        val url = URL(
            "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=4"
        )
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "my-tv-home/0.1")
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun parse(city: String, raw: String): WeatherNow {
        val j = JSONObject(raw)
        val cur = j.getJSONObject("current")
        val d = j.getJSONObject("daily")
        val t = d.getJSONArray("time"); val wc = d.getJSONArray("weather_code")
        val mx = d.getJSONArray("temperature_2m_max"); val mn = d.getJSONArray("temperature_2m_min")
        val days = (0 until t.length()).map {
            DayForecast(LocalDate.parse(t.getString(it)), wc.getInt(it), mx.getDouble(it), mn.getDouble(it))
        }
        return WeatherNow(
            city, cur.getDouble("temperature_2m"), cur.getDouble("apparent_temperature"),
            cur.getInt("relative_humidity_2m"), cur.getInt("weather_code"), cur.getInt("is_day") == 1, days,
        )
    }

    fun label(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        in 51..57 -> "Drizzle"
        in 61..67 -> "Rain"
        in 71..77 -> "Snow"
        in 80..82 -> "Showers"
        85, 86 -> "Snow showers"
        in 95..99 -> "Thunderstorm"
        else -> "—"
    }
}
