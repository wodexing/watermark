package com.lx.simplewatermarkcamera.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.abs

class LocationRepository(private val context: Context) {
    suspend fun currentOrLastKnownLocation(
        resolveAddress: Boolean,
        timeoutMs: Long = DEFAULT_LOCATION_TIMEOUT_MS,
    ): LocationSnapshot? = withContext(Dispatchers.IO) {
        if (!hasLocationPermission()) return@withContext null
        val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val freshKnown = lastKnown(manager, FRESH_LAST_KNOWN_MS)
        val latest = freshKnown
            ?: (if (timeoutMs > 0L) withTimeoutOrNull(timeoutMs) { requestCurrentLocationRace(manager) } else null)
            ?: lastKnown(manager, STALE_LAST_KNOWN_MS)
        latest?.toSnapshot(if (resolveAddress) resolveAddressCached(latest) else null)
    }

    private fun hasLocationPermission(): Boolean = hasFineLocationPermission() || hasCoarseLocationPermission()

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun hasCoarseLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun enabledProviders(manager: LocationManager): List<String> = buildList {
        if (hasCoarseLocationPermission() || hasFineLocationPermission()) add(LocationManager.NETWORK_PROVIDER)
        if (hasFineLocationPermission()) add(LocationManager.GPS_PROVIDER)
    }.filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }

    private suspend fun requestCurrentLocationRace(manager: LocationManager): Location? {
        val providers = enabledProviders(manager)
        if (providers.isEmpty()) return null
        return coroutineScope {
            val winner = CompletableDeferred<Location?>()
            val jobs = providers.map { provider ->
                launch {
                    val loc = requestSingleProvider(manager, provider)
                    if (loc != null) winner.complete(loc)
                }
            }
            launch {
                jobs.forEach { it.join() }
                winner.complete(null)
            }
            winner.await().also { jobs.forEach { job -> job.cancel() } }
        }
    }

    private suspend fun requestSingleProvider(manager: LocationManager, provider: String): Location? {
        val result: Location? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                suspendCancellableCoroutine<Location?> { continuation ->
                    val signal = android.os.CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    manager.getCurrentLocation(provider, signal, context.mainExecutor) { loc ->
                        if (continuation.isActive) continuation.resume(loc)
                    }
                }
            } else {
                requestLegacySingleUpdate(manager, provider)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return result
    }

    @Suppress("DEPRECATION")
    private suspend fun requestLegacySingleUpdate(manager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine<Location?> { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(location)
                }
                @Deprecated("Deprecated in API")
                override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(p: String) = Unit
                override fun onProviderDisabled(p: String) {
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            continuation.invokeOnCancellation { runCatching { manager.removeUpdates(listener) } }
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }

    private fun lastKnown(manager: LocationManager, maxAgeMillis: Long): Location? {
        val now = System.currentTimeMillis()
        return buildList {
            if (hasFineLocationPermission()) add(LocationManager.GPS_PROVIDER)
            if (hasCoarseLocationPermission() || hasFineLocationPermission()) add(LocationManager.NETWORK_PROVIDER)
        }
            .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
            .filter { location -> location.time <= 0L || now - location.time <= maxAgeMillis }
            .maxByOrNull { it.time }
    }

    private suspend fun resolveAddressCached(location: Location): String? {
        val key = "%.4f,%.4f".format(Locale.US, location.latitude, location.longitude)
        val now = System.currentTimeMillis()
        addressCache[key]?.takeIf { it.expiresAt > now }?.let { return it.address }
        val resolved = withTimeoutOrNull(GEOCODER_TIMEOUT_MS) {
            withContext(Dispatchers.IO) { resolveAddress(location) }
        }
        if (!resolved.isNullOrBlank()) {
            addressCache[key] = CachedAddress(resolved, now + ADDRESS_CACHE_TTL_MS)
        }
        return resolved
    }

    private fun resolveAddress(location: Location): String? = runCatching {
        if (!Geocoder.isPresent()) return@runCatching null
        @Suppress("DEPRECATION")
        val addressObj = Geocoder(context, Locale.getDefault())
            .getFromLocation(location.latitude, location.longitude, 1)
            ?.firstOrNull() ?: return@runCatching null

        val raw = addressObj.getAddressLine(0)?.trim()
        val cleaned = if (!raw.isNullOrBlank()) {
            raw.replace(Regex("^(中国|China)"), "").trim()
        } else {
            listOfNotNull(
                addressObj.adminArea,
                addressObj.locality,
                addressObj.subLocality,
                addressObj.thoroughfare,
                addressObj.subThoroughfare,
                addressObj.featureName,
            ).distinct().joinToString("")
        }
        cleaned.ifBlank { null }
    }.getOrNull()

    private fun Location.toSnapshot(address: String?): LocationSnapshot = LocationSnapshot(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = if (hasAccuracy()) accuracy else null,
        altitudeMeters = if (hasAltitude() && abs(altitude) > 0.001) altitude else null,
        address = address,
        capturedAt = Instant.ofEpochMilli(time.takeIf { it > 0L } ?: System.currentTimeMillis()),
    )

    private data class CachedAddress(val address: String, val expiresAt: Long)

    companion object {
        private const val DEFAULT_LOCATION_TIMEOUT_MS = 2_000L
        private const val FRESH_LAST_KNOWN_MS = 45_000L
        private const val STALE_LAST_KNOWN_MS = 10 * 60 * 1000L
        private const val GEOCODER_TIMEOUT_MS = 1_500L
        private const val ADDRESS_CACHE_TTL_MS = 10 * 60 * 1000L
        private val addressCache = ConcurrentHashMap<String, CachedAddress>()
    }
}
