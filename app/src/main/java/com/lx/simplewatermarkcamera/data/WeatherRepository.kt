package com.lx.simplewatermarkcamera.data

import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import com.lx.simplewatermarkcamera.domain.WeatherSnapshot
import com.lx.simplewatermarkcamera.domain.WeatherSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.Locale
import java.util.concurrent.CancellationException

class WeatherRepository(
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val fetcher: (suspend (LocationSnapshot) -> WeatherSnapshot?)? = null,
) {
    constructor(fetcher: (suspend (LocationSnapshot) -> WeatherSnapshot?)?) : this(
        nowProvider = System::currentTimeMillis,
        fetcher = fetcher,
    )

    @Volatile private var cache: CacheEntry? = null
    private val fetchMutex = Mutex()

    suspend fun currentWeather(location: LocationSnapshot?): WeatherSnapshot? = withContext(Dispatchers.IO) {
        if (location == null) return@withContext null
        val coarseKey = coarseKeyOf(location)
        val now = nowProvider()
        cache?.takeIf { it.coarseKey == coarseKey && it.expiresAt > now }?.let {
            return@withContext it.snapshot.copy(source = WeatherSource.Cache)
        }
        fetchMutex.withLock {
            val refreshedNow = nowProvider()
            val existing = cache
            if (existing != null && existing.coarseKey == coarseKey && existing.expiresAt > refreshedNow) {
                return@withLock existing.snapshot.copy(source = WeatherSource.Cache)
            }
            val fetched = (fetcher ?: ::fetchFromNetwork)(location)
            if (fetched != null) {
                cache = CacheEntry(
                    snapshot = fetched,
                    coarseKey = coarseKey,
                    expiresAt = refreshedNow + WEATHER_CACHE_TTL_MS,
                    staleUntil = refreshedNow + WEATHER_STALE_MAX_AGE_MS,
                )
                return@withLock fetched
            }
            existing?.takeIf { it.coarseKey == coarseKey && it.staleUntil > refreshedNow }
                ?.snapshot
                ?.copy(source = WeatherSource.Cache)
        }
    }

    private suspend fun fetchFromNetwork(location: LocationSnapshot): WeatherSnapshot? {
        var connection: HttpURLConnection? = null
        return try {
            val latitude = "%.3f".format(Locale.US, location.latitude)
            val longitude = "%.3f".format(Locale.US, location.longitude)
            val url = URL(
                "https://api.open-meteo.com/v1/forecast" +
                    "?latitude=$latitude" +
                    "&longitude=$longitude" +
                    "&current=temperature_2m,weather_code" +
                    "&timezone=auto"
            )
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = WEATHER_CONNECT_TIMEOUT_MS
                readTimeout = WEATHER_READ_TIMEOUT_MS
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }.let { body ->
                val temperature = TEMP_REGEX.find(body)?.groupValues?.get(1)?.toDoubleOrNull()
                val code = CODE_REGEX.find(body)?.groupValues?.get(1)?.toIntOrNull()
                val condition = weatherCodeText(code)
                val text = listOfNotNull(condition, temperature?.let { "%.1f℃".format(Locale.US, it) })
                    .joinToString(" ")
                    .ifBlank { "天气未获取" }
                WeatherSnapshot(text, temperature, Instant.now(), WeatherSource.Network)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun coarseKeyOf(location: LocationSnapshot): String =
        "%.3f,%.3f".format(Locale.US, location.latitude, location.longitude)

    private fun weatherCodeText(code: Int?): String? = when (code) {
        0 -> "晴"
        1, 2 -> "少云"
        3 -> "多云"
        45, 48 -> "雾"
        51, 53, 55 -> "毛毛雨"
        61, 63, 65 -> "雨"
        71, 73, 75 -> "雪"
        80, 81, 82 -> "阵雨"
        95, 96, 99 -> "雷暴"
        else -> code?.let { "天气码 $it" }
    }

    private data class CacheEntry(
        val snapshot: WeatherSnapshot,
        val coarseKey: String,
        val expiresAt: Long,
        val staleUntil: Long,
    )

    companion object {
        private const val WEATHER_CONNECT_TIMEOUT_MS = 3_500
        private const val WEATHER_READ_TIMEOUT_MS = 3_500
        private const val WEATHER_CACHE_TTL_MS = 10 * 60 * 1000L
        private const val WEATHER_STALE_MAX_AGE_MS = 60 * 60 * 1000L
        private val TEMP_REGEX = Regex("\"temperature_2m\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)")
        private val CODE_REGEX = Regex("\"weather_code\"\\s*:\\s*(\\d+)")
    }
}
