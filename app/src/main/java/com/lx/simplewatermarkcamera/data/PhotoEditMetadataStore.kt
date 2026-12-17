package com.lx.simplewatermarkcamera.data

import android.content.Context
import android.net.Uri
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.FontSizeLevel
import com.lx.simplewatermarkcamera.domain.HeadingAccuracy
import com.lx.simplewatermarkcamera.domain.HeadingSnapshot
import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import com.lx.simplewatermarkcamera.domain.LogoColorOption
import com.lx.simplewatermarkcamera.domain.LogoPosition
import com.lx.simplewatermarkcamera.domain.LogoSource
import com.lx.simplewatermarkcamera.domain.OpacityLevel
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import com.lx.simplewatermarkcamera.domain.WeatherSnapshot
import com.lx.simplewatermarkcamera.domain.WeatherSource
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

data class EditableStamp(
    val capturedAt: Instant,
    val place: String,
    val weather: String,
    val originalUri: String? = null,
)

data class PhotoEditRecord(
    val photoId: String,
    val capturedAt: Instant,
    val originalUri: String?,
    val originalFileName: String?,
    val metadata: CaptureMetadata,
    val config: WatermarkConfig,
    val stampEnabled: Boolean = true,
    val notesJson: String? = null,
)

class PhotoEditMetadataStore(context: Context) {
    private val prefs = context.getSharedPreferences("photo_edit_metadata", Context.MODE_PRIVATE)

    fun save(uri: Uri, metadata: CaptureMetadata, originalUri: Uri? = null) {
        val id = UUID.randomUUID().toString()
        saveRecord(
            uri = uri,
            record = PhotoEditRecord(
                photoId = id,
                capturedAt = metadata.capturedAt,
                originalUri = originalUri?.toString(),
                originalFileName = originalUri?.lastPathSegment?.substringAfterLast('/'),
                metadata = metadata,
                config = WatermarkConfig.Default.copy(
                    showAddress = !WatermarkFormatter.formatLocation(metadata.location).isNullOrBlank(),
                    showWeather = !metadata.weather?.text.isNullOrBlank(),
                ),
                stampEnabled = true,
            ),
        )
    }

    fun saveRecord(uri: Uri, record: PhotoEditRecord) {
        val json = encodeRecord(record).toString()
        val editor = prefs.edit()
            .putString(recordKey(record.photoId), json)
            .putString(uriPointerKey(uri), record.photoId)
        record.originalFileName?.takeIf { it.isNotBlank() }?.let { fileName ->
            editor.putString(origNamePointerKey(fileName), record.photoId)
        }
        editor.apply()
    }

    fun read(uri: Uri): EditableStamp? {
        val rec = readRecord(uri, null) ?: return null
        return EditableStamp(
            capturedAt = rec.capturedAt,
            place = WatermarkFormatter.formatLocation(rec.metadata.location).orEmpty(),
            weather = rec.metadata.weather?.text.orEmpty(),
            originalUri = rec.originalUri,
        )
    }

    fun readRecord(uri: Uri, exifPhotoId: String? = null): PhotoEditRecord? {
        exifPhotoId?.takeIf { it.isNotBlank() }?.let { id ->
            prefs.getString(recordKey(id), null)?.let { raw ->
                decodeRecord(raw, id)?.let { return it }
            }
        }
        prefs.getString(uriPointerKey(uri), null)?.let { mappedId ->
            prefs.getString(recordKey(mappedId), null)?.let { raw ->
                decodeRecord(raw, mappedId)?.let { return it }
            }
        }
        prefs.getString(uri.toString(), null)?.let { legacyRaw ->
            decodeLegacyRecord(legacyRaw)?.let { return it }
        }
        return null
    }

    fun readRecordByOriginalName(originalFileName: String?): PhotoEditRecord? {
        val name = originalFileName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mappedId = prefs.getString(origNamePointerKey(name), null) ?: return null
        val raw = prefs.getString(recordKey(mappedId), null) ?: return null
        return decodeRecord(raw, mappedId)
    }

    fun forget(uri: Uri) {
        prefs.edit().remove(uriPointerKey(uri)).apply()
    }

    fun saveEditStamp(metadata: CaptureMetadata, config: WatermarkConfig) {
        val json = JSONObject()
            .put("capturedAt", metadata.capturedAt.toString())
            .put("location", encodeLocation(metadata.location))
            .put("weatherObj", encodeWeather(metadata.weather))
            .put("heading", encodeHeading(metadata.heading))
            .put("config", encodeConfig(config))
        prefs.edit().putString(EDIT_STAMP_KEY, json.toString()).apply()
    }

    fun readEditStamp(capturedAt: Instant): Pair<CaptureMetadata, WatermarkConfig>? {
        val raw = prefs.getString(EDIT_STAMP_KEY, null) ?: return null
        val record = decodeRecord(raw, EDIT_STAMP_KEY) ?: return null
        return record.metadata.copy(capturedAt = capturedAt) to record.config
    }

    private fun recordKey(photoId: String) = "rec_$photoId"
    private fun uriPointerKey(uri: Uri) = "uri_$uri"
    private fun origNamePointerKey(fileName: String) = "orig_$fileName"

    private fun encodeRecord(record: PhotoEditRecord): JSONObject {
        val meta = record.metadata
        val cfg = record.config
        return JSONObject()
            .put("photoId", record.photoId)
            .put("capturedAt", record.capturedAt.toString())
            .put("originalUri", record.originalUri)
            .put("originalFileName", record.originalFileName)
            .put("stampEnabled", record.stampEnabled)
            .put("notesJson", record.notesJson)
            .put("place", WatermarkFormatter.formatLocation(meta.location).orEmpty())
            .put("weather", meta.weather?.text.orEmpty())
            .put("location", encodeLocation(meta.location))
            .put("weatherObj", encodeWeather(meta.weather))
            .put("heading", encodeHeading(meta.heading))
            .put("config", encodeConfig(cfg))
    }

    private fun encodeLocation(location: LocationSnapshot?): JSONObject? {
        location ?: return null
        return JSONObject()
            .put("lat", location.latitude)
            .put("lon", location.longitude)
            .put("acc", location.accuracyMeters?.toDouble())
            .put("alt", location.altitudeMeters)
            .put("addr", location.address)
            .put("at", location.capturedAt.toString())
    }

    private fun encodeWeather(weather: WeatherSnapshot?): JSONObject? {
        weather ?: return null
        return JSONObject()
            .put("text", weather.text)
            .put("temp", weather.temperatureCelsius)
            .put("at", weather.fetchedAt.toString())
            .put("source", weather.source.name)
    }

    private fun encodeHeading(heading: HeadingSnapshot?): JSONObject? {
        heading ?: return null
        return JSONObject()
            .put("deg", heading.azimuthDegrees.toDouble())
            .put("dir", heading.cardinalDirection)
            .put("acc", heading.accuracy.name)
    }

    private fun encodeConfig(cfg: WatermarkConfig): JSONObject = JSONObject()
        .put("title", cfg.title)
        .put("showLogo", cfg.showLogo)
        .put("logoSource", cfg.logoSource.name)
        .put("logoPosition", cfg.logoPosition.name)
        .put("logoColorOption", cfg.logoColorOption.name)
        .put("opacityLevel", cfg.opacityLevel.name)
        .put("fontSizeLevel", cfg.fontSizeLevel.name)
        .put("showTime", cfg.showTime)
        .put("showAddress", cfg.showAddress)
        .put("showWeather", cfg.showWeather)
        .put("showCoordinates", cfg.showCoordinates)
        .put("showAltitude", cfg.showAltitude)
        .put("showHeading", cfg.showHeading)
        .put("logoPath", cfg.logoPath)

    private fun decodeRecord(raw: String, fallbackId: String): PhotoEditRecord? = runCatching {
        val obj = JSONObject(raw)
        val capturedAt = Instant.parse(obj.getString("capturedAt"))
        val location = obj.optJSONObject("location")?.let { loc ->
            LocationSnapshot(
                latitude = loc.getDouble("lat"),
                longitude = loc.getDouble("lon"),
                accuracyMeters = if (loc.isNull("acc")) null else loc.getDouble("acc").toFloat(),
                altitudeMeters = if (loc.isNull("alt")) null else loc.getDouble("alt"),
                address = loc.optString("addr").takeIf { it.isNotBlank() },
                capturedAt = runCatching { Instant.parse(loc.getString("at")) }.getOrDefault(capturedAt),
            )
        } ?: obj.optString("place").takeIf { it.isNotBlank() }?.let { placeText ->
            LocationSnapshot(0.0, 0.0, address = placeText, capturedAt = capturedAt)
        }
        val weather = obj.optJSONObject("weatherObj")?.let { w ->
            WeatherSnapshot(
                text = w.optString("text"),
                temperatureCelsius = if (w.isNull("temp")) null else w.getDouble("temp"),
                fetchedAt = runCatching { Instant.parse(w.getString("at")) }.getOrDefault(capturedAt),
                source = parseEnum(w.optString("source"), WeatherSource.Unavailable),
            )
        } ?: obj.optString("weather").takeIf { it.isNotBlank() }?.let { wText ->
            WeatherSnapshot(wText, null, capturedAt, WeatherSource.Cache)
        }
        val heading = obj.optJSONObject("heading")?.let { h ->
            HeadingSnapshot(
                azimuthDegrees = h.getDouble("deg").toFloat(),
                cardinalDirection = h.optString("dir"),
                accuracy = parseEnum(h.optString("acc"), HeadingAccuracy.Medium),
            )
        }
        val cfgObj = obj.optJSONObject("config")
        val config = if (cfgObj != null) {
            WatermarkConfig(
                title = cfgObj.optString("title"),
                showLogo = cfgObj.optBoolean("showLogo", false),
                logoSource = parseEnum(cfgObj.optString("logoSource"), LogoSource.Company),
                logoPosition = parseEnum(cfgObj.optString("logoPosition"), LogoPosition.Above),
                logoColorOption = parseEnum(cfgObj.optString("logoColorOption"), LogoColorOption.Original),
                opacityLevel = parseEnum(cfgObj.optString("opacityLevel"), OpacityLevel.Full),
                fontSizeLevel = parseEnum(cfgObj.optString("fontSizeLevel"), FontSizeLevel.Medium),
                showTime = cfgObj.optBoolean("showTime", true),
                showAddress = cfgObj.optBoolean("showAddress", true),
                showWeather = cfgObj.optBoolean("showWeather", true),
                showCoordinates = cfgObj.optBoolean("showCoordinates", false),
                showAltitude = cfgObj.optBoolean("showAltitude", false),
                showHeading = cfgObj.optBoolean("showHeading", false),
                logoPath = cfgObj.optString("logoPath").takeIf { it.isNotBlank() },
            )
        } else {
            WatermarkConfig.Default
        }
        PhotoEditRecord(
            photoId = obj.optString("photoId").ifBlank { fallbackId },
            capturedAt = capturedAt,
            originalUri = obj.optString("originalUri").takeIf { it.isNotBlank() },
            originalFileName = obj.optString("originalFileName").takeIf { it.isNotBlank() },
            metadata = CaptureMetadata(capturedAt, location, weather, heading),
            config = config,
            stampEnabled = obj.optBoolean("stampEnabled", true),
            notesJson = obj.optString("notesJson").takeIf { it.isNotBlank() },
        )
    }.getOrNull()

    private fun decodeLegacyRecord(raw: String): PhotoEditRecord? = runCatching {
        val value = JSONObject(raw)
        val capturedAt = Instant.parse(value.getString("capturedAt"))
        val place = value.optString("place")
        val weatherText = value.optString("weather")
        val originalUri = value.optString("originalUri").takeIf { it.isNotBlank() }
        val location = place.takeIf { it.isNotBlank() }?.let {
            LocationSnapshot(0.0, 0.0, address = it, capturedAt = capturedAt)
        }
        val weather = weatherText.takeIf { it.isNotBlank() }?.let {
            WeatherSnapshot(it, null, capturedAt, WeatherSource.Cache)
        }
        PhotoEditRecord(
            photoId = UUID.randomUUID().toString(),
            capturedAt = capturedAt,
            originalUri = originalUri,
            originalFileName = originalUri?.let { Uri.parse(it).lastPathSegment?.substringAfterLast('/') },
            metadata = CaptureMetadata(capturedAt, location, weather, null),
            config = WatermarkConfig.Default,
            stampEnabled = true,
        )
    }.getOrNull()

    private companion object {
        const val EDIT_STAMP_KEY = "edit_stamp"
    }

    private inline fun <reified E : Enum<E>> parseEnum(raw: String?, fallback: E): E =
        runCatching { enumValueOf<E>(raw ?: "") }.getOrDefault(fallback)
}
