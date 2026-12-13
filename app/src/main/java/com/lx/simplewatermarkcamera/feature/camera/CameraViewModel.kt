package com.lx.simplewatermarkcamera.feature.camera

import android.app.Application
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.camera.core.ImageCapture
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lx.simplewatermarkcamera.core.OperationResult
import com.lx.simplewatermarkcamera.core.runOperation
import com.lx.simplewatermarkcamera.data.LocationRepository
import com.lx.simplewatermarkcamera.data.LogoStore
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.PhotoEditMetadataStore
import com.lx.simplewatermarkcamera.data.SavedPhotoResult
import com.lx.simplewatermarkcamera.data.SettingsRepository
import com.lx.simplewatermarkcamera.data.WatermarkRenderer
import com.lx.simplewatermarkcamera.data.WeatherRepository
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.HeadingSnapshot
import com.lx.simplewatermarkcamera.domain.PhotoFileNameGenerator
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.time.Instant

data class CameraUiState(
    val config: WatermarkConfig = WatermarkConfig.Default,
    val latestHeading: HeadingSnapshot? = null,
    val flashMode: Int = ImageCapture.FLASH_MODE_AUTO,
    val isCapturing: Boolean = false,
    val status: String = "",
    val lastResult: SavedPhotoResult? = null,
    val latestPreviewUri: Uri? = null,
    val captureMetadata: CaptureMetadata? = null,
)

class CameraViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepository = SettingsRepository(application)
    private val storageRepository = PhotoStorageRepository(application)
    private val editMetadataStore = PhotoEditMetadataStore(application)
    private val locationRepository = LocationRepository(application)
    private val weatherRepository = WeatherRepository()
    private val renderer = WatermarkRenderer(application)
    private val mutable = MutableStateFlow(CameraUiState())
    private val preparationMutex = Mutex()
    private val savingMutex = Mutex()
    private var preparedMetadata: Pair<WatermarkConfig, CaptureMetadata>? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { storageRepository.cleanupOldTempFiles() }
        }
    }

    val uiState: StateFlow<CameraUiState> = combine(
        settingsRepository.configFlow,
        mutable,
    ) { config, state -> state.copy(config = config) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CameraUiState())

    fun createTempCaptureFile(): File = storageRepository.createTempCaptureFile()

    fun warmUpCapture() {
        viewModelScope.launch(Dispatchers.IO) {
            runOperation("地点天气准备失败") { loadCaptureMetadata(force = true) }
        }
    }

    suspend fun prepareCapture(): CaptureMetadata = withContext(Dispatchers.IO) {
        try {
            loadCaptureMetadata(force = false)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            CaptureMetadata(Instant.now(), heading = mutable.value.latestHeading)
        }
    }

    private suspend fun loadCaptureMetadata(force: Boolean): CaptureMetadata = preparationMutex.withLock {
        val config = uiState.value.config
        val now = Instant.now()
        val cached = preparedMetadata
        val app = getApplication<Application>()
        val hasLocationPermission = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(app,
            Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val missingGrantedLocation = config.needsLocation && hasLocationPermission && cached?.second?.location == null
        val missingWeather = config.showWeather && cached?.second?.weather == null
        if (!force && cached?.first == config &&
            !missingGrantedLocation && !missingWeather &&
            Duration.between(cached.second.capturedAt, now).toMinutes() < 2) {
            return@withLock cached.second.copy(capturedAt = now, heading = mutable.value.latestHeading)
        }
        mutable.update { it.copy(captureMetadata = null) }
        val location = try {
            if (config.needsLocation) locationRepository.currentOrLastKnownLocation(config.showAddress) else null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val weather = try {
            if (config.showWeather) weatherRepository.currentWeather(location) else null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        CaptureMetadata(now, location, weather, mutable.value.latestHeading).also {
            preparedMetadata = config to it
            mutable.update { state -> state.copy(captureMetadata = it) }
        }
    }

    fun updateHeading(heading: HeadingSnapshot) {
        mutable.update { it.copy(latestHeading = heading) }
    }

    fun setCapturing(isCapturing: Boolean) {
        mutable.update { it.copy(isCapturing = isCapturing) }
    }

    fun cycleFlash() {
        mutable.update {
            val next = when (it.flashMode) {
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                else -> ImageCapture.FLASH_MODE_AUTO
            }
            it.copy(flashMode = next)
        }
    }

    fun onCaptureError(message: String) {
        mutable.update { it.copy(isCapturing = false, status = message) }
    }

    fun clearStatus() {
        mutable.update { it.copy(status = "") }
    }

    fun updateConfig(transform: (WatermarkConfig) -> WatermarkConfig) {
        viewModelScope.launch { settingsRepository.update(transform) }
    }

    fun saveLogo(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runOperation("Logo 保存失败") { LogoStore.copyToPrivateStorage(getApplication(), uri) }
            when (result) {
                is OperationResult.Success ->
                    settingsRepository.update { it.copy(logoPath = result.value, showLogo = true) }
                is OperationResult.Failure ->
                    mutable.update { it.copy(status = result.message) }
            }
        }
    }

    fun processCapturedFile(source: File, metadata: CaptureMetadata) {
        mutable.update { it.copy(isCapturing = false) }
        viewModelScope.launch {
            val config = uiState.value.config
            val now = metadata.capturedAt
            val result = savingMutex.withLock { withContext(Dispatchers.IO) {
                runOperation("照片处理失败") {
                    val originalUri =
                        storageRepository.saveJpeg(
                            bytes = source.readBytes(),
                            fileName = PhotoFileNameGenerator.generate(now, "ORIGINAL"),
                            subFolder = "Original",
                        )
                    val watermarkedBytes = renderer.renderJpeg(source, config, metadata)
                    val locationForExif = if (config.writeGpsExif) metadata.location else null
                    val watermarkedUri = storageRepository.saveJpeg(
                        bytes = watermarkedBytes,
                        fileName = PhotoFileNameGenerator.generate(now, "WM"),
                        subFolder = "Watermarked",
                        locationForExif = locationForExif,
                    )
                    editMetadataStore.save(watermarkedUri, metadata)
                    editMetadataStore.save(originalUri, metadata)
                    source.delete()
                    SavedPhotoResult(watermarkedUri, originalUri)
                }
            } }
            when (result) {
                is OperationResult.Success -> {
                    val originalText = if (result.value.originalUri != null) "，原图已保存" else ""
                    mutable.update {
                        it.copy(
                            status = "水印照片已保存$originalText",
                            lastResult = result.value,
                            latestPreviewUri = result.value.watermarkedUri,
                        )
                    }
                }
                is OperationResult.Failure -> {
                    source.delete()
                    mutable.update { it.copy(status = "水印图保存失败：${result.message}；已保存的原图会保留") }
                }
            }
        }
    }
}
