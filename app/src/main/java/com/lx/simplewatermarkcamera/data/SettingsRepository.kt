package com.lx.simplewatermarkcamera.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lx.simplewatermarkcamera.domain.FontSizeLevel
import com.lx.simplewatermarkcamera.domain.LogoColorOption
import com.lx.simplewatermarkcamera.domain.LogoPosition
import com.lx.simplewatermarkcamera.domain.LogoSource
import com.lx.simplewatermarkcamera.domain.OpacityLevel
import com.lx.simplewatermarkcamera.domain.StorageMode
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "watermark_settings")

class SettingsRepository(private val context: Context) {
    val configFlow: Flow<WatermarkConfig> = context.settingsDataStore.data.map { it.toWatermarkConfig() }

    suspend fun currentConfig(): WatermarkConfig = configFlow.first()

    suspend fun update(transform: (WatermarkConfig) -> WatermarkConfig) {
        context.settingsDataStore.edit { preferences ->
            val next = transform(preferences.toWatermarkConfig())
            next.writeInto(preferences)
        }
    }

    private fun Preferences.toWatermarkConfig(): WatermarkConfig {
        val def = WatermarkConfig.Default
        val wmUri = this[Keys.watermarkedCustomTreeUri]?.takeIf { it.isNotBlank() }
        val origUri = this[Keys.originalCustomTreeUri]?.takeIf { it.isNotBlank() }
        val rawWmMode = parseEnum(this[Keys.watermarkedStorageMode], def.watermarkedStorageMode)
        val rawOrigMode = parseEnum(this[Keys.originalStorageMode], def.originalStorageMode)
        return WatermarkConfig(
            title = this[Keys.title] ?: def.title,
            showLogo = this[Keys.showLogo] ?: def.showLogo,
            logoSource = parseEnum(this[Keys.logoSource], def.logoSource),
            logoPosition = parseEnum(this[Keys.logoPosition], def.logoPosition),
            logoColorOption = parseEnum(this[Keys.logoColorOption], def.logoColorOption),
            opacityLevel = parseEnum(this[Keys.opacityLevel], def.opacityLevel),
            fontSizeLevel = parseEnum(this[Keys.fontSizeLevel], def.fontSizeLevel),
            showTime = this[Keys.showTime] ?: def.showTime,
            showAddress = this[Keys.showAddress] ?: def.showAddress,
            showWeather = this[Keys.showWeather] ?: def.showWeather,
            showCoordinates = this[Keys.showCoordinates] ?: def.showCoordinates,
            showAltitude = this[Keys.showAltitude] ?: def.showAltitude,
            showHeading = this[Keys.showHeading] ?: def.showHeading,
            saveOriginal = this[Keys.saveOriginal] ?: def.saveOriginal,
            writeGpsExif = this[Keys.writeGpsExif] ?: def.writeGpsExif,
            preferFastCapture = this[Keys.preferFastCapture] ?: def.preferFastCapture,
            logoPath = this[Keys.logoPath],
            watermarkedStorageMode = if (rawWmMode == StorageMode.CustomFolder && wmUri == null) StorageMode.AppPrivate else rawWmMode,
            watermarkedCustomTreeUri = wmUri,
            watermarkedPublicRelativePath = this[Keys.watermarkedPublicRelativePath] ?: def.watermarkedPublicRelativePath,
            originalStorageMode = if (rawOrigMode == StorageMode.CustomFolder && origUri == null) StorageMode.AppPrivate else rawOrigMode,
            originalCustomTreeUri = origUri,
            originalPublicRelativePath = this[Keys.originalPublicRelativePath] ?: def.originalPublicRelativePath,
        )
    }

    private fun WatermarkConfig.writeInto(prefs: MutablePreferences) {
        prefs[Keys.title] = title
        prefs[Keys.showLogo] = showLogo
        prefs[Keys.logoSource] = logoSource.name
        prefs[Keys.logoPosition] = logoPosition.name
        prefs[Keys.logoColorOption] = logoColorOption.name
        prefs[Keys.opacityLevel] = opacityLevel.name
        prefs[Keys.fontSizeLevel] = fontSizeLevel.name
        prefs[Keys.showTime] = showTime
        prefs[Keys.showAddress] = showAddress
        prefs[Keys.showWeather] = showWeather
        prefs[Keys.showCoordinates] = showCoordinates
        prefs[Keys.showAltitude] = showAltitude
        prefs[Keys.showHeading] = showHeading
        prefs[Keys.saveOriginal] = saveOriginal
        prefs[Keys.writeGpsExif] = writeGpsExif
        prefs[Keys.preferFastCapture] = preferFastCapture
        prefs[Keys.watermarkedStorageMode] = watermarkedStorageMode.name
        prefs[Keys.watermarkedPublicRelativePath] = watermarkedPublicRelativePath
        prefs[Keys.originalStorageMode] = originalStorageMode.name
        prefs[Keys.originalPublicRelativePath] = originalPublicRelativePath
        logoPath?.let { prefs[Keys.logoPath] = it } ?: prefs.remove(Keys.logoPath)
        watermarkedCustomTreeUri?.let { prefs[Keys.watermarkedCustomTreeUri] = it } ?: prefs.remove(Keys.watermarkedCustomTreeUri)
        originalCustomTreeUri?.let { prefs[Keys.originalCustomTreeUri] = it } ?: prefs.remove(Keys.originalCustomTreeUri)
    }

    private inline fun <reified E : Enum<E>> parseEnum(raw: String?, fallback: E): E =
        runCatching { enumValueOf<E>(raw ?: "") }.getOrDefault(fallback)

    private object Keys {
        val title = stringPreferencesKey("title")
        val showLogo = booleanPreferencesKey("show_logo")
        val logoSource = stringPreferencesKey("logo_source")
        val logoPosition = stringPreferencesKey("logo_position")
        val logoColorOption = stringPreferencesKey("logo_color_option")
        val opacityLevel = stringPreferencesKey("opacity_level")
        val fontSizeLevel = stringPreferencesKey("font_size_level")
        val showTime = booleanPreferencesKey("show_time")
        val showAddress = booleanPreferencesKey("show_address")
        val showWeather = booleanPreferencesKey("show_weather")
        val showCoordinates = booleanPreferencesKey("show_coordinates")
        val showAltitude = booleanPreferencesKey("show_altitude")
        val showHeading = booleanPreferencesKey("show_heading")
        val saveOriginal = booleanPreferencesKey("save_original")
        val writeGpsExif = booleanPreferencesKey("write_gps_exif")
        val preferFastCapture = booleanPreferencesKey("prefer_fast_capture")
        val logoPath = stringPreferencesKey("logo_path")
        val watermarkedStorageMode = stringPreferencesKey("watermarked_storage_mode")
        val watermarkedCustomTreeUri = stringPreferencesKey("watermarked_custom_tree_uri")
        val watermarkedPublicRelativePath = stringPreferencesKey("watermarked_public_relative_path")
        val originalStorageMode = stringPreferencesKey("original_storage_mode")
        val originalCustomTreeUri = stringPreferencesKey("original_custom_tree_uri")
        val originalPublicRelativePath = stringPreferencesKey("original_public_relative_path")
    }
}
