package com.mytvhome

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** City-level coordinates only; never the user's precise location. */
data class City(val name: String, val lat: Double, val lon: Double)

val CITIES = listOf(City("Mumbai", 19.08, 72.88))

data class DayForecast(val date: LocalDate, val code: Int, val max: Double, val min: Double)

/** First upcoming hour (within ~6 h) where rain is likely. */
data class RainAlert(val at: LocalTime, val probability: Int)

data class WeatherNow(
    val city: String,
    val temp: Double,
    val feels: Double,
    val humidity: Int,
    val code: Int,
    val isDay: Boolean,
    val days: List<DayForecast>,
    val sunrise: LocalTime? = null,
    val sunset: LocalTime? = null,
    val rain: RainAlert? = null,
)

/** Air quality on India's national AQI scale, estimated from 24-hour mean PM2.5 and PM10 (model data). */
data class AirNow(val aqi: Int, val category: String, val color: Long, val pollutant: String)

object Weather {
    /** Open-Meteo: free for non-commercial use, no key, < 10k calls/day. Data CC BY 4.0. */
    fun fetchRaw(city: City): String = get(
        "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset" +
            "&hourly=precipitation_probability&forecast_hours=8&timezone=auto&forecast_days=4"
    )

    /** Open-Meteo air quality (CAMS model): last 24 h of PM10 / PM2.5. */
    fun fetchAirRaw(city: City): String = get(
        "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${city.lat}&longitude=${city.lon}" +
            "&hourly=pm10,pm2_5&past_days=1&forecast_days=1&timezone=auto"
    )

    private fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "my-tv-home/0.2")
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
        val code = cur.getInt("weather_code")
        val sunrise = d.optJSONArray("sunrise")?.optString(0)?.let { runCatching { LocalDateTime.parse(it).toLocalTime() }.getOrNull() }
        val sunset = d.optJSONArray("sunset")?.optString(0)?.let { runCatching { LocalDateTime.parse(it).toLocalTime() }.getOrNull() }
        return WeatherNow(
            city, cur.getDouble("temperature_2m"), cur.getDouble("apparent_temperature"),
            cur.getInt("relative_humidity_2m"), code, cur.getInt("is_day") == 1, days,
            sunrise, sunset, rainAlert(j, code),
        )
    }

    /** Rain likely (>= 50 %) in the next 6 hours, unless it is already raining (the card says so). */
    private fun rainAlert(j: JSONObject, currentCode: Int): RainAlert? {
        if (isWet(currentCode)) return null
        val h = j.optJSONObject("hourly") ?: return null
        val times = h.optJSONArray("time") ?: return null
        val prob = h.optJSONArray("precipitation_probability") ?: return null
        val now = LocalDateTime.now()
        for (i in 0 until times.length()) {
            val at = runCatching { LocalDateTime.parse(times.getString(i)) }.getOrNull() ?: continue
            if (!at.isAfter(now) || at.isAfter(now.plusHours(6))) continue
            val p = if (prob.isNull(i)) continue else prob.getInt(i)
            if (p >= 50) return RainAlert(at.toLocalTime(), p)
        }
        return null
    }

    fun isWet(code: Int) = code in 51..67 || code in 80..82 || code in 95..99

    /**
     * India's National AQI (CPCB) sub-index from 24-hour means, PM2.5 and PM10 only, so it is an estimate:
     * the official index also uses other pollutants and measured (not modelled) data.
     */
    fun parseAir(raw: String): AirNow? {
        val h = JSONObject(raw).getJSONObject("hourly")
        val times = h.getJSONArray("time"); val pm10 = h.getJSONArray("pm10"); val pm25 = h.getJSONArray("pm2_5")
        val now = LocalDateTime.now()
        val s10 = ArrayList<Double>(); val s25 = ArrayList<Double>()
        for (i in 0 until times.length()) {
            val at = runCatching { LocalDateTime.parse(times.getString(i)) }.getOrNull() ?: continue
            if (at.isAfter(now) || at.isBefore(now.minusHours(24))) continue
            if (!pm10.isNull(i)) s10 += pm10.getDouble(i)
            if (!pm25.isNull(i)) s25 += pm25.getDouble(i)
        }
        if (s10.size < 16 && s25.size < 16) return null
        val i25 = if (s25.size >= 16) subIndex(s25.average(), PM25_BP) else -1
        val i10 = if (s10.size >= 16) subIndex(s10.average(), PM10_BP) else -1
        val aqi = maxOf(i25, i10)
        val (cat, color) = category(aqi)
        return AirNow(aqi, cat, color, if (i25 >= i10) "PM2.5" else "PM10")
    }

    private val PM25_BP = doubleArrayOf(0.0, 30.0, 60.0, 90.0, 120.0, 250.0, 380.0)
    private val PM10_BP = doubleArrayOf(0.0, 50.0, 100.0, 250.0, 350.0, 430.0, 510.0)
    private val AQI_BP = intArrayOf(0, 50, 100, 200, 300, 400, 500)

    private fun subIndex(c: Double, bp: DoubleArray): Int {
        for (k in 1 until bp.size) if (c <= bp[k]) {
            val f = (c - bp[k - 1]) / (bp[k] - bp[k - 1])
            return (AQI_BP[k - 1] + f * (AQI_BP[k] - AQI_BP[k - 1])).toInt()
        }
        return 500
    }

    /** CPCB category names and colours. */
    fun category(aqi: Int): Pair<String, Long> = when {
        aqi <= 50 -> "Good" to 0xFF55A84F
        aqi <= 100 -> "Satisfactory" to 0xFFA3C853
        aqi <= 200 -> "Moderate" to 0xFFF2D530
        aqi <= 300 -> "Poor" to 0xFFF29C33
        aqi <= 400 -> "Very poor" to 0xFFE93F33
        else -> "Severe" to 0xFFAF2D24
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

    /** Refresh forecast + air quality into prefs if older than [maxAgeMs]. Blocking; call off the main thread. */
    fun refreshIfStale(prefs: Prefs, maxAgeMs: Long = 30 * 60_000L): Boolean {
        if (System.currentTimeMillis() - prefs.weatherAt < maxAgeMs) return false
        val city = CITIES[0]
        val raw = fetchRaw(city)
        parse(city.name, raw)                                    // validate before storing
        prefs.weatherJson = raw; prefs.weatherAt = System.currentTimeMillis()
        runCatching { fetchAirRaw(city).also { parseAir(it) } }.onSuccess { prefs.airJson = it }
        return true
    }
}
