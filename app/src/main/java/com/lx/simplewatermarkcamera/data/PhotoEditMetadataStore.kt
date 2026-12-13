package com.lx.simplewatermarkcamera.data

import android.content.Context
import android.net.Uri
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import org.json.JSONObject
import java.time.Instant

data class EditableStamp(val capturedAt: Instant, val place: String, val weather: String)

class PhotoEditMetadataStore(context: Context) {
    private val prefs = context.getSharedPreferences("photo_edit_metadata", Context.MODE_PRIVATE)

    fun save(uri: Uri, metadata: CaptureMetadata) {
        val value = JSONObject()
            .put("capturedAt", metadata.capturedAt.toString())
            .put("place", WatermarkFormatter.formatLocation(metadata.location).orEmpty())
            .put("weather", metadata.weather?.text.orEmpty())
        prefs.edit().putString(uri.toString(), value.toString()).apply()
    }

    fun read(uri: Uri): EditableStamp? = runCatching {
        val value = JSONObject(prefs.getString(uri.toString(), null) ?: return null)
        EditableStamp(Instant.parse(value.getString("capturedAt")),
            value.optString("place"), value.optString("weather"))
    }.getOrNull()
}
