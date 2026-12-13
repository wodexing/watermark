package com.lx.simplewatermarkcamera.data

import android.content.Context
import android.net.Uri
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import org.json.JSONObject
import java.time.Instant

data class EditableStamp(
    val capturedAt: Instant,
    val place: String,
    val weather: String,
    val originalUri: String? = null,
)

class PhotoEditMetadataStore(context: Context) {
    private val prefs = context.getSharedPreferences("photo_edit_metadata", Context.MODE_PRIVATE)

    fun save(uri: Uri, metadata: CaptureMetadata, originalUri: Uri? = null) {
        val value = JSONObject()
            .put("capturedAt", metadata.capturedAt.toString())
            .put("place", WatermarkFormatter.formatLocation(metadata.location).orEmpty())
            .put("weather", metadata.weather?.text.orEmpty())
        if (originalUri != null) {
            value.put("originalUri", originalUri.toString())
        }
        prefs.edit().putString(uri.toString(), value.toString()).apply()
    }

    fun read(uri: Uri): EditableStamp? = runCatching {
        val value = JSONObject(prefs.getString(uri.toString(), null) ?: return null)
        EditableStamp(
            capturedAt = Instant.parse(value.getString("capturedAt")),
            place = value.optString("place"),
            weather = value.optString("weather"),
            originalUri = value.optString("originalUri").takeIf { it.isNotBlank() },
        )
    }.getOrNull()
}
