package com.lx.simplewatermarkcamera

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lx.simplewatermarkcamera.feature.camera.CameraScreen
import com.lx.simplewatermarkcamera.feature.camera.CameraViewModel
import com.lx.simplewatermarkcamera.feature.camera.QrScanActivity
import com.lx.simplewatermarkcamera.feature.preview.PhotoGalleryActivity
import com.lx.simplewatermarkcamera.feature.preview.PhotoPreviewScreen
import com.lx.simplewatermarkcamera.feature.settings.SettingsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                WatermarkCameraApp()
            }
        }
    }
}

private enum class Screen { Camera, Settings, Preview }

@Composable
private fun WatermarkCameraApp(viewModel: CameraViewModel = viewModel()) {
    val context = LocalContext.current
    var screen by remember { mutableStateOf(Screen.Camera) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.status) {
        val status = uiState.status
        if (status.isNotBlank()) {
            snackbarHostState.showSnackbar(status)
            viewModel.clearStatus()
        }
    }

    val lastResult = uiState.lastResult
    LaunchedEffect(screen, lastResult) {
        if (screen == Screen.Preview && lastResult == null) {
            screen = Screen.Camera
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (screen) {
            Screen.Camera -> CameraScreen(
                uiState = uiState,
                onOpenSettings = { screen = Screen.Settings },
                onCaptured = viewModel::processCapturedFile,
                onWarmUpCapture = viewModel::warmUpCapture,
                onCreateTempFile = viewModel::createTempCaptureFile,
                onCapturing = viewModel::setCapturing,
                onCaptureError = viewModel::onCaptureError,
                onHeading = viewModel::updateHeading,
                onCycleFlash = viewModel::cycleFlash,
                onOpenGallery = { context.startActivity(Intent(context, PhotoGalleryActivity::class.java)) },
                onOpenQr = { context.startActivity(Intent(context, QrScanActivity::class.java)) },
            )
            Screen.Settings -> {
                BackHandler { screen = Screen.Camera }
                SettingsScreen(
                    config = uiState.config,
                    onBack = { screen = Screen.Camera },
                    onUpdateConfig = viewModel::updateConfig,
                    onLogoPicked = viewModel::saveLogo,
                    onStorageFolderPicked = viewModel::selectStorageFolder,
                )
            }
            Screen.Preview -> {
                BackHandler { screen = Screen.Camera }
                val result = uiState.lastResult
                if (result != null) {
                    PhotoPreviewScreen(
                        result = result,
                        currentTitle = uiState.config.title,
                        onRetake = { screen = Screen.Camera },
                        onSaveTitle = { newTitle ->
                            viewModel.updateConfig { it.copy(title = newTitle) }
                        },
                    )
                }
            }
        }
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter))
    }
}
