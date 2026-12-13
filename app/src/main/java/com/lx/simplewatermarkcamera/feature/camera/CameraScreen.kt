package com.lx.simplewatermarkcamera.feature.camera

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.view.CameraController
import androidx.camera.core.FocusMeteringAction
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import com.lx.simplewatermarkcamera.data.HeadingRepository
import com.lx.simplewatermarkcamera.domain.HeadingSnapshot
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import com.lx.simplewatermarkcamera.domain.WatermarkContent
import java.io.File
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun CameraScreen(
    uiState: CameraUiState,
    onOpenSettings: () -> Unit,
    onCaptured: (File, CaptureMetadata) -> Unit,
    onPrepareCapture: suspend () -> CaptureMetadata,
    onWarmUpCapture: () -> Unit,
    onCreateTempFile: () -> File,
    onCapturing: (Boolean) -> Unit,
    onCaptureError: (String) -> Unit,
    onHeading: (HeadingSnapshot) -> Unit,
    onCycleFlash: () -> Unit,
    onOpenGallery: () -> Unit,
    onOpenQr: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasLocationPermission by remember { mutableStateOf(hasAnyLocationPermission(context)) }

    val requestCameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
    val requestLocationPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasLocationPermission =
            grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasAnyLocationPermission(context)
    }

    val headingRepository = remember { HeadingRepository(context) }
    DisposableEffect(lifecycleOwner, headingRepository) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> headingRepository.start(onHeading)
                Lifecycle.Event.ON_STOP -> headingRepository.stop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // 不需要手动判断 isAtLeast(STARTED)：LifecycleEventObserver 注册时会自动补发
        // ON_CREATE/ON_START 等事件（catch-up delivery），避免双重 start 导致传感器重复注册
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            headingRepository.stop()
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) requestCameraPermission.launch(Manifest.permission.CAMERA)
    }
    LaunchedEffect(hasCameraPermission, uiState.config.needsLocation) {
        if (hasCameraPermission && uiState.config.needsLocation && !hasLocationPermission) {
            requestLocationPermissions.launch(arrayOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ))
        }
    }
    LaunchedEffect(hasCameraPermission, hasLocationPermission, uiState.config) {
        if (hasCameraPermission) onWarmUpCapture()
    }

    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    val cameraController = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            imageCaptureMode = if (uiState.config.preferFastCapture)
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            imageCaptureFlashMode = uiState.flashMode
        }
    }
    LaunchedEffect(uiState.flashMode) {
        cameraController.imageCaptureFlashMode = uiState.flashMode
    }
    LaunchedEffect(uiState.config.preferFastCapture) {
        cameraController.imageCaptureMode = if (uiState.config.preferFastCapture)
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
    }
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(1_000)
            focusPoint = null
        }
    }
    DisposableEffect(lifecycleOwner, hasCameraPermission, cameraController) {
        if (hasCameraPermission) cameraController.bindToLifecycle(lifecycleOwner)
        onDispose { cameraController.unbind() }
    }

    Scaffold { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (hasCameraPermission) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        ,
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            controller = cameraController
                            previewView = this
                            val zoom = android.view.ScaleGestureDetector(ctx,
                                object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
                                    override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                                        val state = cameraController.zoomState.value ?: return false
                                        cameraController.setZoomRatio((state.zoomRatio * detector.scaleFactor)
                                            .coerceIn(state.minZoomRatio, state.maxZoomRatio))
                                        return true
                                    }
                                })
                            val taps = android.view.GestureDetector(ctx,
                                object : android.view.GestureDetector.SimpleOnGestureListener() {
                                    override fun onDown(e: android.view.MotionEvent) = true
                                    override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                                        val density = resources.displayMetrics.density
                                        focusPoint = Offset(e.x / density - 36f, e.y / density - 36f)
                                        focusOnTap(this@apply, cameraController, Offset(e.x, e.y))
                                        return true
                                    }
                                    override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                                        cameraController.setLinearZoom(0f)
                                        return true
                                    }
                                })
                            setOnTouchListener { _, event ->
                                zoom.onTouchEvent(event)
                                if (!zoom.isInProgress && event.pointerCount == 1) taps.onTouchEvent(event)
                                true
                            }
                        }
                    },
                )
                focusPoint?.let { point ->
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .offset(x = point.x.dp, y = point.y.dp)
                            .size(72.dp),
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .border(2.dp, Color.White, CircleShape),
                        )
                    }
                }
            } else {
                CameraPermissionPrompt { requestCameraPermission.launch(Manifest.permission.CAMERA) }
            }

            val previewContent = remember(uiState.config, uiState.latestHeading, uiState.captureMetadata) {
                uiState.previewContent
            }
            WatermarkPreviewCard(
                content = previewContent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 16.dp, end = 16.dp, bottom = 144.dp),
            )

            // 顶栏：标题 + 闪光灯 + 设置
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "简易水印相机",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 8.dp),
                )
                Row {
                    IconButton(onClick = onCycleFlash) {
                        Icon(
                            imageVector = when (uiState.flashMode) {
                                ImageCapture.FLASH_MODE_ON -> Icons.Default.FlashOn
                                ImageCapture.FLASH_MODE_OFF -> Icons.Default.FlashOff
                                else -> Icons.Default.FlashAuto
                            },
                            contentDescription = "闪光灯",
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "设置")
                    }
                }
            }

            // 底部按钮区
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 80.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                val thumbnail = uiState.latestPreviewUri
                if (thumbnail != null) {
                    AsyncImage(model = thumbnail, contentDescription = "打开照片列表",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(54.dp).clickable(onClick = onOpenGallery))
                } else {
                    Button(onClick = onOpenGallery) { Text("照片") }
                }
                val needsLocation = uiState.config.needsLocation
                if (needsLocation && !hasLocationPermission) {
                    Button(onClick = {
                        requestLocationPermissions.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                            )
                        )
                    }) { Text("开启定位") }
                }
                Button(
                    enabled = hasCameraPermission && !uiState.isCapturing,
                    onClick = {
                        val outputFile = onCreateTempFile()
                        onCapturing(true)
                        scope.launch {
                            try {
                                val metadata = onPrepareCapture()
                                if (uiState.config.showAddress && metadata.location == null) {
                                    error("地点还未获取，请开启定位并稍后重试")
                                }
                                if (uiState.config.showWeather && metadata.weather == null) {
                                    error("天气还未获取，请检查网络并稍后重试")
                                }
                                val options = ImageCapture.OutputFileOptions.Builder(outputFile).build()
                                cameraController.takePicture(
                                    options,
                                    ContextCompat.getMainExecutor(context),
                                    object : ImageCapture.OnImageSavedCallback {
                                        override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                            onCaptured(outputFile, metadata)
                                        }
                                        override fun onError(exception: ImageCaptureException) {
                                            outputFile.delete()
                                            onCaptureError("拍照失败：${exception.message ?: "相机错误"}")
                                        }
                                    },
                                )
                            } catch (error: CancellationException) {
                                outputFile.delete()
                                onCapturing(false)
                                throw error
                            } catch (error: Exception) {
                                outputFile.delete()
                                onCaptureError("拍照准备失败：${error.message ?: "请重试"}")
                            }
                        }
                    },
                ) {
                    if (uiState.isCapturing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                        Text("拍照", modifier = Modifier.padding(start = 8.dp))
                    }
                }
                Button(onClick = onOpenQr) { Text("扫码") }
            }
        }
    }
}

@Composable
private fun WatermarkPreviewCard(content: WatermarkContent, modifier: Modifier = Modifier) {
    var now by remember { mutableStateOf(java.time.LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = java.time.LocalDateTime.now()
            delay(30_000)
        }
    }
    Box(modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp)) {
            if (content.title.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .background(Color(0xFF7A36D6), RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        content.title,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(now.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")),
                    color = Color.White, fontSize = 28.sp,
                    fontWeight = FontWeight.Bold)
                Text("│", color = Color(0xFFFFC018), style = MaterialTheme.typography.headlineLarge)
                Column {
                    Text(now.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd")),
                        color = Color.White, style = MaterialTheme.typography.bodySmall)
                    val weather = content.lines.firstOrNull { it.label == "天气" }?.text.orEmpty()
                    Text("${now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE", java.util.Locale.CHINA))}  $weather",
                        color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
            }
            content.lines.firstOrNull { it.label == "地点" }?.let { line ->
                Text(line.text, color = Color.White, style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CameraPermissionPrompt(onRequest: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("需要相机权限才能拍照", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        Text("定位权限是可选的；拒绝定位后仍可拍照，只是不显示地点、经纬度和海拔。")
        Spacer(Modifier.height(20.dp))
        Button(onClick = onRequest) { Text("授予相机权限") }
    }
}

private fun hasAnyLocationPermission(context: android.content.Context): Boolean {
    val fine = ContextCompat.checkSelfPermission(
        context, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(
        context, Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED
    return fine || coarse
}

private fun focusOnTap(previewView: PreviewView?, controller: LifecycleCameraController, offset: Offset) {
    val view = previewView ?: return
    val point = view.meteringPointFactory.createPoint(offset.x, offset.y) ?: return
    controller.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point,
        FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
        .setAutoCancelDuration(3, java.util.concurrent.TimeUnit.SECONDS).build())
}

// CameraUiState 扩展：计算预览内容（避免在 UI 层直接依赖 domain 逻辑）
val CameraUiState.previewContent: WatermarkContent
    get() = WatermarkContent(
        title = config.title.trim().ifEmpty { WatermarkConfig.Default.title },
        lines = buildList {
            if (config.showTime) add(com.lx.simplewatermarkcamera.domain.WatermarkLine("时间", "2024-01-01 12:00:00", icon = "🕒"))
            if (config.showCoordinates) add(com.lx.simplewatermarkcamera.domain.WatermarkLine("坐标", "拍照时自动写入", icon = "🌐"))
            if (config.showAltitude) add(com.lx.simplewatermarkcamera.domain.WatermarkLine("海拔", "拍照时自动写入", icon = "🏔️"))
            if (config.showHeading) latestHeading?.let {
                add(com.lx.simplewatermarkcamera.domain.WatermarkLine("方位", "${it.cardinalDirection} ${it.azimuthDegrees.toInt()}°", icon = "🧭"))
            }
            if (config.showWeather) add(com.lx.simplewatermarkcamera.domain.WatermarkLine("天气",
                captureMetadata?.weather?.text ?: if (captureMetadata == null) "正在获取天气" else "天气未获取",
                icon = "☀️"))
            if (config.showAddress) add(com.lx.simplewatermarkcamera.domain.WatermarkLine("地点",
                com.lx.simplewatermarkcamera.domain.WatermarkFormatter.formatLocation(captureMetadata?.location)
                    ?: if (captureMetadata == null) "正在获取地点" else "地点未获取",
                icon = "📍"))
        },
        logoPath = if (config.showLogo) config.logoPath else null,
    )
