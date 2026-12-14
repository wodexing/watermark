package com.lx.simplewatermarkcamera.feature.camera

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.camera.core.ImageCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lx.simplewatermarkcamera.core.OperationResult
import com.lx.simplewatermarkcamera.core.runOperation
import com.lx.simplewatermarkcamera.data.LocationRepository
import com.lx.simplewatermarkcamera.data.LogoStore
import com.lx.simplewatermarkcamera.data.PhotoEditMetadataStore
import com.lx.simplewatermarkcamera.data.PhotoEditRecord
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.SavedPhotoResult
import com.lx.simplewatermarkcamera.data.SettingsRepository
import com.lx.simplewatermarkcamera.data.WatermarkRenderer
import com.lx.simplewatermarkcamera.data.WeatherRepository
import com.lx.simplewatermarkcamera.data.originalTarget
import com.lx.simplewatermarkcamera.data.watermarkedTarget
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.HeadingSnapshot
import com.lx.simplewatermarkcamera.domain.PhotoFileNameGenerator
import com.lx.simplewatermarkcamera.domain.StorageMode
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

data class CameraUiState(
    val config: WatermarkConfig = WatermarkConfig.Default,
    val latestHeading: HeadingSnapshot? = null,
    val flashMode: Int = ImageCapture.FLASH_MODE_AUTO,
    val isCapturing: Boolean = false,
    val pendingSaveCount: Int = 0,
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
    private val renderSemaphore = Semaphore(MAX_CONCURRENT_SAVES)
    private val captureSequence = AtomicLong(0L)
    @Volatile private var latestAppliedSequence: Long = 0L
    @Volatile private var preparedMetadata: CaptureMetadata? = null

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
            runOperation("地点天气准备失败") { refreshMetadataBackground() }
        }
    }

    private suspend fun refreshMetadataBackground(): CaptureMetadata = preparationMutex.withLock {
        val config = uiState.value.config
        val now = Instant.now()
        val location = fetchLocationSafe(config, WARMUP_LOCATION_TIMEOUT_MS)
        val weather = fetchWeatherSafe(config, location, WARMUP_WEATHER_TIMEOUT_MS)
        CaptureMetadata(now, location, weather, mutable.value.latestHeading).also { fresh ->
            val merged = mergeWithPrevious(fresh, preparedMetadata)
            preparedMetadata = merged
            mutable.update { state -> state.copy(captureMetadata = merged) }
        }
    }

    private suspend fun resolveMetadataForCapture(
        config: WatermarkConfig,
        capturedAt: Instant,
        heading: HeadingSnapshot?,
    ): CaptureMetadata {
        val cached = preparedMetadata
        val isFresh = cached != null && Duration.between(cached.capturedAt, capturedAt).seconds < METADATA_FRESH_SECONDS
        val hasNeededLocation = !config.needsLocation || !hasLocationPermission() ||
            (cached?.location != null && (!config.showAddress || !cached.location.address.isNullOrBlank()))
        val hasNeededWeather = !config.showWeather || cached?.weather != null
        if (isFresh && hasNeededLocation && hasNeededWeather && cached != null) {
            return cached.copy(capturedAt = capturedAt, heading = heading)
        }
        val location = cached?.location?.takeIf { !config.showAddress || !it.address.isNullOrBlank() }
            ?: fetchLocationSafe(config, CAPTURE_LOCATION_TIMEOUT_MS)
            ?: cached?.location
        val weather = cached?.weather ?: fetchWeatherSafe(config, location, CAPTURE_WEATHER_TIMEOUT_MS)
        val resolved = CaptureMetadata(capturedAt, location, weather, heading)
        preparedMetadata = mergeWithPrevious(resolved, cached)
        mutable.update { state -> state.copy(captureMetadata = preparedMetadata) }
        if ((config.needsLocation && location == null) || (config.showWeather && weather == null)) {
            warmUpCapture()
        }
        return resolved
    }

    private fun mergeWithPrevious(fresh: CaptureMetadata, previous: CaptureMetadata?): CaptureMetadata {
        if (previous == null) return fresh
        val keepPreviousLocation = fresh.location == null &&
            Duration.between(previous.capturedAt, fresh.capturedAt).toMinutes() < 5
        return fresh.copy(
            location = if (keepPreviousLocation) previous.location else fresh.location,
            weather = fresh.weather ?: previous.weather,
        )
    }

    private suspend fun fetchLocationSafe(
        config: WatermarkConfig,
        timeoutMs: Long,
    ): com.lx.simplewatermarkcamera.domain.LocationSnapshot? {
        val loc: com.lx.simplewatermarkcamera.domain.LocationSnapshot? = try {
            if (config.needsLocation) locationRepository.currentOrLastKnownLocation(config.showAddress, timeoutMs) else null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return loc
    }

    private suspend fun fetchWeatherSafe(
        config: WatermarkConfig,
        location: com.lx.simplewatermarkcamera.domain.LocationSnapshot?,
        timeoutMs: Long,
    ): com.lx.simplewatermarkcamera.domain.WeatherSnapshot? {
        val weather: com.lx.simplewatermarkcamera.domain.WeatherSnapshot? = try {
            if (config.showWeather && location != null) {
                withTimeoutOrNull(timeoutMs) { weatherRepository.currentWeather(location) }
            } else null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        return weather
    }

    private fun hasLocationPermission(): Boolean {
        val app = getApplication<Application>()
        return ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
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

    fun selectStorageFolder(isWatermarked: Boolean, treeUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            val result = runOperation("目录授权保存失败") {
                getApplication<Application>().contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            when (result) {
                is OperationResult.Success -> {
                    settingsRepository.update { current ->
                        if (isWatermarked) {
                            current.copy(
                                watermarkedStorageMode = StorageMode.CustomFolder,
                                watermarkedCustomTreeUri = treeUri.toString(),
                            )
                        } else {
                            current.copy(
                                originalStorageMode = StorageMode.CustomFolder,
                                originalCustomTreeUri = treeUri.toString(),
                                saveOriginal = true,
                            )
                        }
                    }
                    val targetName = if (isWatermarked) "带水印照片" else "无水印原图"
                    mutable.update { it.copy(status = "${targetName}保存目录已更新") }
                }
                is OperationResult.Failure -> mutable.update { it.copy(status = result.message) }
            }
        }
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

    fun processCapturedFile(source: File, capturedAt: Instant) {
        val sequence = captureSequence.incrementAndGet()
        val configSnapshot = uiState.value.config
        val headingSnapshot = mutable.value.latestHeading
        mutable.update { it.copy(isCapturing = false, pendingSaveCount = it.pendingSaveCount + 1) }

        viewModelScope.launch(Dispatchers.IO) {
            val result = renderSemaphore.withPermit {
                try {
                    runOperation("照片处理失败") {
                        saveCapturedVariants(source, configSnapshot, capturedAt, headingSnapshot)
                    }
                } finally {
                    source.delete()
                }
            }
            applySaveResult(sequence, result)
        }
    }

    private suspend fun saveCapturedVariants(
        source: File,
        config: WatermarkConfig,
        capturedAt: Instant,
        heading: HeadingSnapshot?,
    ): SavedPhotoResult = coroutineScope {
        val metadata = resolveMetadataForCapture(config, capturedAt, heading)
        val locationForExif = if (config.writeGpsExif) metadata.location else null
        val photoId = java.util.UUID.randomUUID().toString()
        val originalName = PhotoFileNameGenerator.generate(capturedAt, "ORIGINAL")
        val originalDeferred = if (config.saveOriginal) {
            async {
                storageRepository.saveFileCopy(
                    source = source,
                    fileName = originalName,
                    target = config.originalTarget(),
                    locationForExif = locationForExif,
                    photoId = photoId,
                )
            }
        } else null

        val watermarkedOutcome = storageRepository.saveStream(
            fileName = PhotoFileNameGenerator.generate(capturedAt, "WM"),
            target = config.watermarkedTarget(),
            locationForExif = locationForExif,
            photoId = photoId,
        ) { output ->
            renderer.renderToStream(source, config, metadata, output)
        }
        val originalOutcome = originalDeferred?.await()
        val record = PhotoEditRecord(
            photoId = photoId,
            capturedAt = capturedAt,
            originalUri = originalOutcome?.uri?.toString(),
            originalFileName = originalOutcome?.let { originalName },
            metadata = metadata,
            config = config,
            stampEnabled = true,
        )
        editMetadataStore.saveRecord(watermarkedOutcome.uri, record)
        originalOutcome?.let { editMetadataStore.saveRecord(it.uri, record) }

        SavedPhotoResult(
            watermarkedUri = watermarkedOutcome.uri,
            originalUri = originalOutcome?.uri,
            watermarkedPathLabel = watermarkedOutcome.pathLabel,
            originalPathLabel = originalOutcome?.pathLabel,
            fellBackToPrivate = watermarkedOutcome.fellBackToPrivate || (originalOutcome?.fellBackToPrivate == true),
        )
    }

    private fun applySaveResult(sequence: Long, result: OperationResult<SavedPhotoResult>) {
        when (result) {
            is OperationResult.Success -> {
                val saved = result.value
                val statusMsg = buildSaveStatusMessage(saved)
                mutable.update { current ->
                    val isNewest = sequence >= latestAppliedSequence
                    if (isNewest) latestAppliedSequence = sequence
                    current.copy(
                        pendingSaveCount = (current.pendingSaveCount - 1).coerceAtLeast(0),
                        status = statusMsg,
                        lastResult = if (isNewest) saved else current.lastResult,
                        latestPreviewUri = if (isNewest) saved.watermarkedUri else current.latestPreviewUri,
                    )
                }
            }
            is OperationResult.Failure -> {
                mutable.update { current ->
                    current.copy(
                        pendingSaveCount = (current.pendingSaveCount - 1).coerceAtLeast(0),
                        status = "照片保存失败：${result.message}",
                    )
                }
            }
        }
    }

    private fun buildSaveStatusMessage(saved: SavedPhotoResult): String {
        val originalPart = if (saved.originalUri != null) "，无水印原图已分别保存" else ""
        val fallbackPart = if (saved.fellBackToPrivate) "（所选目录不可写，已自动回退到私有目录）" else ""
        return "水印照片已保存$originalPart$fallbackPart"
    }

    companion object {
        private const val MAX_CONCURRENT_SAVES = 2
        private const val METADATA_FRESH_SECONDS = 90L
        private const val WARMUP_LOCATION_TIMEOUT_MS = 2_500L
        private const val WARMUP_WEATHER_TIMEOUT_MS = 3_500L
        private const val CAPTURE_LOCATION_TIMEOUT_MS = 800L
        private const val CAPTURE_WEATHER_TIMEOUT_MS = 1_000L
    }
}
