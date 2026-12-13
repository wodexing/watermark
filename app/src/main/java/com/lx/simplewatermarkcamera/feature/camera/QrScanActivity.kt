package com.lx.simplewatermarkcamera.feature.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QrScanActivity : ComponentActivity() {
    private val executor = Executors.newSingleThreadExecutor()
    private val found = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private var code = ""
    private var camera: androidx.camera.core.Camera? = null
    private var lastAdjustment = 0L
    private val reader = QRCodeReader()
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) showScanner() else showMessage("需要相机权限才能扫描二维码")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            showScanner()
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun showScanner() {
        found.set(false)
        val previewView = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FIT_CENTER }
        val root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        root.addView(button("返回") { finish() }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
        root.addView(TextView(this).apply {
            text = "将二维码放入画面中央"
            textSize = 18f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)
        startCamera(previewView)
    }

    private fun startCamera(previewView: PreviewView) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            runCatching {
                val cameraProvider = future.get()
                provider = cameraProvider
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor, ::analyze)
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }.onFailure { showMessage("无法启动扫码相机：${it.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(image: ImageProxy) {
        try {
            if (found.get()) return
            val gray = lumaBytes(image)
            val source = PlanarYUVLuminanceSource(gray, image.width, image.height,
                0, 0, image.width, image.height, false)
            val points = mutableListOf<com.google.zxing.ResultPoint>()
            val hints = mapOf(com.google.zxing.DecodeHintType.NEED_RESULT_POINT_CALLBACK to
                com.google.zxing.ResultPointCallback { points.add(it) })
            val result = runCatching { reader.decode(BinaryBitmap(HybridBinarizer(source)), hints) }.getOrNull()
            reader.reset()
            if (result == null && System.currentTimeMillis() - lastAdjustment > 1800) {
                lastAdjustment = System.currentTimeMillis()
                runOnUiThread {
                    val state = camera?.cameraInfo?.zoomState?.value
                    if (state != null) {
                        val ratio = if (points.size >= 2) state.zoomRatio * 1.35f else
                            if (state.zoomRatio > 2.8f) 1f else state.zoomRatio * 1.25f
                        camera?.cameraControl?.setZoomRatio(ratio.coerceIn(state.minZoomRatio, minOf(state.maxZoomRatio, 4f)))
                        val point = androidx.camera.core.SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f)
                        camera?.cameraControl?.startFocusAndMetering(androidx.camera.core.FocusMeteringAction.Builder(point).build())
                    }
                }
            }
            if (result != null && found.compareAndSet(false, true)) {
                runOnUiThread {
                    code = result.text
                    provider?.unbindAll()
                    showResult()
                }
            }
        } finally {
            image.close()
        }
    }

    private fun lumaBytes(image: ImageProxy): ByteArray {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val result = ByteArray(image.width * image.height)
        for (y in 0 until image.height) {
            if (plane.pixelStride == 1) {
                buffer.position(y * plane.rowStride)
                buffer.get(result, y * image.width, image.width)
            } else for (x in 0 until image.width) {
                result[y * image.width + x] = buffer.get(y * plane.rowStride + x * plane.pixelStride)
            }
        }
        return result
    }

    private fun showResult() {
        val uri = Uri.parse(code)
        if (uri.scheme == "https" && uri.host == "wms.bitfix.cc" && uri.path.orEmpty().startsWith("/mobile-upload/")) {
            startActivity(Intent(this, WmsUploadActivity::class.java).putExtra("upload_url", code))
            finish()
            return
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 24)
        }
        root.addView(TextView(this).apply { text = "扫描结果"; textSize = 24f })
        root.addView(TextView(this).apply { text = code; textSize = 16f; setTextIsSelectable(true) })
        if (code.startsWith("https://") || code.startsWith("http://")) {
            root.addView(TextView(this).apply {
                text = "打开上传页面后，在页面里选择照片并确认上传。二维码可能限时有效。"
                textSize = 16f
            })
            root.addView(button("打开上传页面") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code)))
            })
        }
        root.addView(button("重新扫描") { code = ""; showScanner() })
        setContentView(root)
    }

    private fun showMessage(message: String) {
        setContentView(TextView(this).apply { text = message; textSize = 18f; gravity = Gravity.CENTER })
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    override fun onDestroy() {
        provider?.unbindAll()
        executor.shutdown()
        super.onDestroy()
    }
}
