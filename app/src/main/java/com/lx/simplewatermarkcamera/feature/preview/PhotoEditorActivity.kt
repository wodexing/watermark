package com.lx.simplewatermarkcamera.feature.preview

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import coil.Coil
import com.lx.simplewatermarkcamera.data.LocationRepository
import com.lx.simplewatermarkcamera.data.PhotoEditMetadataStore
import com.lx.simplewatermarkcamera.data.PhotoEditRecord
import com.lx.simplewatermarkcamera.data.PhotoStorageRepository
import com.lx.simplewatermarkcamera.data.SettingsRepository
import com.lx.simplewatermarkcamera.data.WatermarkRenderer
import com.lx.simplewatermarkcamera.data.WeatherRepository
import com.lx.simplewatermarkcamera.data.editedTarget
import com.lx.simplewatermarkcamera.domain.ArrowDirection
import com.lx.simplewatermarkcamera.domain.ArrowGeometry
import com.lx.simplewatermarkcamera.domain.ArrowPoint
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import com.lx.simplewatermarkcamera.domain.PhotoFileNameGenerator
import com.lx.simplewatermarkcamera.domain.WeatherSnapshot
import com.lx.simplewatermarkcamera.domain.StoragePathNormalizer
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

class PhotoEditorActivity : ComponentActivity() {
    private enum class Gesture { None, Move, Tip, Delete, CycleTip, ResizeRotate }

    private lateinit var editRoot: LinearLayout
    private var textPanel: LinearLayout? = null
    private lateinit var photo: Bitmap
    private lateinit var chosenUri: Uri
    private lateinit var sourceUri: Uri
    private var originalUri: Uri? = null
    private var originalFileName: String? = null
    private var hasCleanOriginal = false
    private var isChosenOriginalFile = false
    private var photoId: String = UUID.randomUUID().toString()

    private lateinit var editor: EditorView
    private lateinit var fontControls: LinearLayout
    private lateinit var watermarkButton: Button
    private lateinit var saveButton: Button
    private var noticeBanner: TextView? = null

    private val storageRepo by lazy { PhotoStorageRepository(this) }
    private val metadataStore by lazy { PhotoEditMetadataStore(this) }
    private val watermarkRenderer by lazy { WatermarkRenderer(applicationContext) }

    private var batchUris = listOf<Uri>()
    private var saving = false
    private val notes = mutableListOf<EditorNote>()
    private var stamp = false
    private var editConfig = WatermarkConfig.Default
    private var editMetadata = CaptureMetadata(capturedAt = Instant.now())
    private var loadingStamp = false

    private val stampPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) loadStampMetadata()
        else Toast.makeText(this, "请允许定位权限以获取地点和天气", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val chosen = intent.getStringExtra("photo_uri")?.let(Uri::parse) ?: run { finish(); return }
        chosenUri = chosen
        batchUris = intent.getStringArrayListExtra("photo_uris")?.map(Uri::parse).orEmpty()

        if (!initializeEditState(chosen)) {
            Toast.makeText(this, "无法读取照片", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        buildLayout()
        if (stamp && editMetadata.location == null && editMetadata.weather == null) {
            ensureStampMetadata()
        }
    }

    private fun initializeEditState(chosen: Uri): Boolean {
        val currentSettings = runBlocking(Dispatchers.IO) {
            SettingsRepository(this@PhotoEditorActivity).currentConfig()
        }
        val exifId = storageRepo.readPhotoId(chosen)
        val chosenName = storageRepo.resolveDisplayName(chosen)
        isChosenOriginalFile = chosenName != null && StoragePathNormalizer.isOriginalPhotoName(chosenName)

        val record = metadataStore.readRecord(chosen, exifId)
            ?: chosenName?.let { metadataStore.readRecordByOriginalName(it) }

        val foundOriginal = storageRepo.findOriginal(chosen, currentSettings, record)
        originalUri = foundOriginal ?: chosen.takeIf { isChosenOriginalFile }
        originalFileName = record?.originalFileName
            ?: originalUri?.let { storageRepo.resolveDisplayName(it) }
            ?: chosenName?.takeIf { isChosenOriginalFile }
        hasCleanOriginal = originalUri != null
        photoId = record?.photoId ?: exifId ?: UUID.randomUUID().toString()

        sourceUri = foundOriginal ?: chosen
        photo = decodePhoto(sourceUri, 4096) ?: return false

        val now = Instant.now()
        val session = EditWatermarkSession.restore(now)
        editConfig = session?.first ?: record?.config ?: currentSettings
        editMetadata = session?.second
            ?: record?.metadata?.copy(capturedAt = now)
            ?: CaptureMetadata(capturedAt = now)
        notes.clear()
        notes += EditorNoteSerializer.decode(record?.notesJson)

        stamp = when {
            batchUris.isNotEmpty() -> true
            foundOriginal != null -> record?.stampEnabled ?: true
            isChosenOriginalFile -> record?.stampEnabled ?: false
            else -> false
        }
        return true
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(21, 21, 21))
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.rgb(21, 21, 21))
        }
        header.addView(button("返回") { finish() }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(
            TextView(this).apply {
                text = if (batchUris.isEmpty()) "编辑照片" else "批量 ${batchUris.size} 张\n预览首张，统一水印"
                textSize = 17f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
            },
            LinearLayout.LayoutParams(0, -2, 2f),
        )
        saveButton = button("保存") { onSaveClicked() }
        header.addView(saveButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        if (!hasCleanOriginal && batchUris.isEmpty()) {
            noticeBanner = TextView(this).apply {
                text = "未找到无水印原图，仅支持叠加新标注或水印（无法无损去除原图自带水印）"
                textSize = 12f
                setTextColor(Color.rgb(255, 204, 102))
                setBackgroundColor(Color.rgb(55, 42, 20))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                gravity = Gravity.CENTER
            }
            root.addView(noticeBanner)
        }

        editor = EditorView()
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))

        fontControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        root.addView(fontControls)

        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        actions.addView(button("加字") { addNote(EditorNoteStyle.Arrow) }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("编辑文字") { editor.selectedNote?.let(::editNote) }, LinearLayout.LayoutParams(0, -2, 1f))
        watermarkButton = button("加水印") {
            stamp = !stamp
            updateWatermarkButton()
            editor.invalidate()
            if (stamp && editMetadata.location == null && editMetadata.weather == null) {
                ensureStampMetadata()
            }
        }
        updateWatermarkButton()
        actions.addView(watermarkButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)

        val footer = LinearLayout(this)
        footer.addView(button("编辑水印") { openWatermarkEditor() }, LinearLayout.LayoutParams(0, -2, 1f))
        footer.addView(
            button("删除文字") {
                editor.selectedNote?.let {
                    notes.remove(it)
                    editor.selectedNote = null
                    updateFontControls()
                    editor.invalidate()
                }
            },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        root.addView(footer)

        editRoot = root
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(root)
    }

    private fun ensureStampMetadata() {
        val hasPlace = !WatermarkFormatter.formatLocation(editMetadata.location).isNullOrBlank()
        val hasWeather = !editMetadata.weather?.text.isNullOrBlank()
        if (hasPlace && hasWeather) return
        val granted = listOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
        ).any {
            ContextCompat.checkSelfPermission(this, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (granted) loadStampMetadata()
        else stampPermissions.launch(
            arrayOf(
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        )
    }

    private fun loadStampMetadata(onLoaded: ((LocationSnapshot?, WeatherSnapshot?) -> Unit)? = null) {
        if (loadingStamp) {
            onLoaded?.invoke(null, null)
            return
        }
        loadingStamp = true
        watermarkButton.text = "获取地点天气中…"
        lifecycleScope.launch {
            try {
                val location = LocationRepository(this@PhotoEditorActivity).currentOrLastKnownLocation(true)
                val weather = WeatherRepository().currentWeather(location)
                if (onLoaded != null) {
                    onLoaded(location, weather)
                } else {
                    editMetadata = editMetadata.copy(
                        location = editMetadata.location ?: location,
                        weather = editMetadata.weather ?: weather,
                    )
                    editor.invalidate()
                }
                val placeText = WatermarkFormatter.formatLocation(location)
                if (placeText.isNullOrBlank() && weather?.text.isNullOrBlank()) {
                    Toast.makeText(
                        this@PhotoEditorActivity,
                        "地点或天气未获取，可在“编辑水印”里手动输入或检查网络定位",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onLoaded?.invoke(null, null)
                Toast.makeText(this@PhotoEditorActivity, "获取失败，请检查定位和网络后重试", Toast.LENGTH_LONG).show()
            } finally {
                loadingStamp = false
                updateWatermarkButton()
            }
        }
    }

    private fun openWatermarkEditor() {
        showWatermarkEditDialog(
            context = this,
            currentConfig = editConfig,
            currentMetadata = editMetadata,
            onRefreshLocationWeather = { done ->
                loadStampMetadata { location, weather -> done(location, weather) }
            },
            onApply = { newConfig, newMetadata ->
                val minutes = java.time.temporal.ChronoUnit.MINUTES
                val timeChanged = newMetadata.capturedAt.truncatedTo(minutes) != editMetadata.capturedAt.truncatedTo(minutes)
                val fixedTime = if (timeChanged) newMetadata.capturedAt else EditWatermarkSession.fixedTime()
                editConfig = newConfig
                editMetadata = newMetadata
                EditWatermarkSession.remember(newConfig, newMetadata, fixedTime)
                stamp = true
                updateWatermarkButton()
                editor.invalidate()
            },
        )
    }

    private fun button(textValue: String, click: () -> Unit) = Button(this).apply {
        text = textValue
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(34, 34, 34))
        setOnClickListener { click() }
    }

    private fun updateWatermarkButton() {
        watermarkButton.text = when {
            hasCleanOriginal && stamp -> "去水印"
            hasCleanOriginal && !stamp -> "加水印"
            !hasCleanOriginal && stamp -> "去掉叠加"
            else -> "加水印"
        }
        watermarkButton.setTextColor(if (stamp) Color.rgb(0, 147, 255) else Color.WHITE)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun addNote(style: EditorNoteStyle) {
        val unit = min(photo.width, photo.height) * 48f / 1080f
        editNote(
            EditorNote(
                text = "",
                x = 0.5f,
                y = 0.45f,
                scale = 1f,
                style = style,
                textColor = Color.RED,
                outlineColor = Color.WHITE,
                tipX = 0.5f - unit * 3f / photo.width,
                tipY = 0.45f + unit * 2.5f / photo.height,
            ),
            isNew = true,
        )
    }

    private fun editNote(note: EditorNote, isNew: Boolean = false) {
        if (textPanel != null) return
        val draft = note.copy()
        if (isNew) notes.add(draft) else notes[notes.indexOf(note)] = draft
        editor.selectedNote = draft
        for (i in 2 until editRoot.childCount) editRoot.getChildAt(i).visibility = View.GONE
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(28, 28, 28))
        }
        textPanel = panel

        val palette = LinearLayout(this).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        palette.addView(TextView(this).apply { text = "颜色"; setTextColor(Color.WHITE) })
        intArrayOf(Color.RED, Color.WHITE, Color.BLACK, Color.YELLOW, Color.BLUE, Color.GREEN).forEach { color ->
            palette.addView(TextView(this).apply {
                text = "●"; textSize = 24f; setTextColor(color); setPadding(dp(8), 0, dp(8), 0)
                setOnClickListener { draft.textColor = color; editor.invalidate() }
            })
        }
        panel.addView(palette)

        val styles = LinearLayout(this)
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val choices = listOf(
            EditorNoteStyle.Plain to "标签",
            EditorNoteStyle.Arrow to "标注",
            EditorNoteStyle.Outline to "描边文字",
            EditorNoteStyle.Label to "背景文字",
        )
        fun refreshStyles() {
            for (i in 0 until styles.childCount) {
                styles.getChildAt(i).setBackgroundColor(
                    if (choices[i].first == draft.style) Color.rgb(0, 147, 255) else Color.rgb(45, 45, 45)
                )
            }
            editor.invalidate()
        }
        choices.forEach { (style, label) ->
            styles.addView(
                button(label) { draft.style = style; draft.outlineColor = Color.WHITE; refreshStyles() },
                LinearLayout.LayoutParams(dp(100), dp(56)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) },
            )
        }
        scroll.addView(styles)
        panel.addView(scroll)

        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.WHITE) }
        val input = EditText(this).apply {
            setText(draft.text); hint = "请输入文字"; setTextColor(Color.BLACK); maxLines = 3
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        fun close() {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            editRoot.removeView(panel)
            textPanel = null
            for (i in 2 until editRoot.childCount) editRoot.getChildAt(i).visibility = View.VISIBLE
            updateFontControls()
            editor.invalidate()
        }
        row.addView(button("完成") {
            if (draft.text.isBlank()) {
                notes.remove(draft)
                editor.selectedNote = null
            }
            close()
        })
        panel.addView(row)
        editRoot.addView(panel)

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                draft.text = s.toString()
                editor.invalidate()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        refreshStyles()
        input.requestFocus()
        input.postDelayed(
            {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            },
            150,
        )
    }

    private fun setTip(note: EditorNote, px: Float, py: Float) {
        val margin = min(photo.width, photo.height) * 0.01f
        val p = ArrowGeometry.clampToImage(ArrowPoint(px, py), photo.width.toFloat(), photo.height.toFloat(), margin)
        note.tipX = p.x / photo.width
        note.tipY = p.y / photo.height
    }

    private fun pointArrow(note: EditorNote, direction: ArrowDirection) {
        val unit = EditorNoteRenderer.unitOf(note, photo.width, photo.height)
        val tip = ArrowGeometry.tipForDirection(
            EditorNoteRenderer.textBox(note, photo.width, photo.height),
            note.tipX * photo.width, note.tipY * photo.height, direction, unit * 2.5f,
        )
        setTip(note, tip.x, tip.y)
        editor.invalidate()
    }

    private fun updateFontControls() {
        fontControls.removeAllViews()
        val note = editor.selectedNote ?: run { fontControls.visibility = View.GONE; return }
        fontControls.visibility = View.VISIBLE
        val sizeRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        fontControls.addView(sizeRow)
        sizeRow.addView(TextView(this).apply { text = "A"; textSize = 16f; setTextColor(Color.WHITE) })
        val slider = SeekBar(this).apply {
            max = 365
            progress = ((note.scale - 0.35f) * 100).toInt().coerceIn(0, 365)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    note.scale = 0.35f + value / 100f
                    editor.invalidate()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        sizeRow.addView(slider, LinearLayout.LayoutParams(0, -2, 1f))
        sizeRow.addView(TextView(this).apply { text = "A"; textSize = 24f; setTextColor(Color.WHITE) })
        sizeRow.addView(button("粗体") { note.bold = !note.bold; editor.invalidate() })
        if (note.style != EditorNoteStyle.Arrow) return
        val directionRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        directionRow.addView(TextView(this).apply {
            text = "箭头"; setTextColor(Color.WHITE); setPadding(dp(12), 0, dp(4), 0)
        })
        listOf(
            ArrowDirection.Left to "← 左", ArrowDirection.Up to "↑ 上",
            ArrowDirection.Down to "↓ 下", ArrowDirection.Right to "→ 右",
        ).forEach { (direction, label) ->
            directionRow.addView(button(label) { pointArrow(note, direction) }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        fontControls.addView(directionRow)
    }

    private fun decodePhoto(uri: Uri, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        if (maxEdge > 0) while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(
                it,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = true
                },
            )
        } ?: return null
        val orientation = runCatching {
            contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        return Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(degrees) }, true,
        ).also { bitmap.recycle() }
    }

    private inner class EditorView : View(this@PhotoEditorActivity) {
        private val bounds = RectF()
        var selectedNote: EditorNote? = null
        private var downX = 0f
        private var downY = 0f
        private var moved = false
        private var gesture = Gesture.None
        private var startDistance = 1f
        private var startAngle = 0f
        private var startScale = 1f
        private var startRotation = 0f

        override fun onDraw(canvas: Canvas) {
            val scale = min(width.toFloat() / photo.width, height.toFloat() / photo.height)
            val w = photo.width * scale
            val h = photo.height * scale
            bounds.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            canvas.drawBitmap(photo, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.save()
            canvas.translate(bounds.left, bounds.top)
            canvas.scale(scale, scale)
            drawDecorations(canvas, photo.width, photo.height)
            selectedNote?.let { EditorNoteRenderer.drawSelection(canvas, it, photo.width, photo.height) }
            canvas.restore()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (saving) return true
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !bounds.contains(event.x, event.y)) return false
            val x = ((event.x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
            val y = ((event.y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
            val px = x * photo.width
            val py = y * photo.height
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y; moved = false
                    gesture = handleGesture(px, py)
                    if (gesture == Gesture.None) {
                        selectedNote = notes.asReversed().firstOrNull {
                            EditorNoteRenderer.selectionBounds(it, photo.width, photo.height).contains(px, py)
                        }
                        gesture = selectedNote?.let { note ->
                            if (isNearTip(note, px, py)) Gesture.Tip else Gesture.Move
                        } ?: Gesture.None
                    }
                    selectedNote?.let { note ->
                        val dx = px - note.x * photo.width
                        val dy = py - note.y * photo.height
                        startDistance = hypot(dx, dy).coerceAtLeast(1f)
                        startAngle = atan2(dy, dx)
                        startScale = note.scale
                        startRotation = note.rotation
                    }
                    updateFontControls()
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> selectedNote?.let {
                    if (hypot(event.x - downX, event.y - downY) > ViewConfiguration.get(context).scaledTouchSlop) moved = true
                    if (!moved) return true
                    when (gesture) {
                        Gesture.Tip -> setTip(it, px, py)
                        Gesture.ResizeRotate -> {
                            val dx = px - it.x * photo.width
                            val dy = py - it.y * photo.height
                            it.scale = (startScale * hypot(dx, dy) / startDistance).coerceIn(0.35f, 4f)
                            it.rotation = startRotation + Math.toDegrees((atan2(dy, dx) - startAngle).toDouble()).toFloat()
                        }
                        Gesture.Move -> {
                            val dx = x - it.x; val dy = y - it.y
                            it.x = x; it.y = y
                            setTip(it, (it.tipX + dx) * photo.width, (it.tipY + dy) * photo.height)
                        }
                        else -> Unit
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val tapped = selectedNote?.takeIf { !moved && gesture == Gesture.Move }
                    when (gesture) {
                        Gesture.Delete -> selectedNote?.let { notes.remove(it); selectedNote = null }
                        Gesture.CycleTip -> selectedNote?.let { note ->
                            val unit = EditorNoteRenderer.unitOf(note, photo.width, photo.height)
                            val next = ArrowGeometry.rotateTipClockwise(
                                EditorNoteRenderer.textBox(note, photo.width, photo.height),
                                note.tipX * photo.width, note.tipY * photo.height, unit * 2.5f,
                            )
                            setTip(note, next.x, next.y)
                        }
                        else -> Unit
                    }
                    gesture = Gesture.None
                    updateFontControls()
                    invalidate()
                    tapped?.let { editNote(it) }
                }
                MotionEvent.ACTION_CANCEL -> gesture = Gesture.None
            }
            return true
        }

        private fun handleGesture(px: Float, py: Float): Gesture {
            val note = selectedNote ?: return Gesture.None
            val rect = EditorNoteRenderer.textBounds(note, photo.width, photo.height)
            val r = handleRadius()
            fun near(cx: Float, cy: Float) = hypot(px - cx, py - cy) <= r
            return when {
                isNearTip(note, px, py) -> Gesture.Tip
                near(rect.left, rect.top) -> Gesture.Delete
                note.style == EditorNoteStyle.Arrow && near(rect.right, rect.top) -> Gesture.CycleTip
                near(rect.right, rect.bottom) -> Gesture.ResizeRotate
                else -> Gesture.None
            }
        }

        private fun handleRadius() = min(photo.width, photo.height) * 0.05f

        private fun isNearTip(note: EditorNote, px: Float, py: Float): Boolean =
            note.style == EditorNoteStyle.Arrow &&
                hypot(px - note.tipX * photo.width, py - note.tipY * photo.height) <= handleRadius()
    }

    private fun drawDecorations(canvas: Canvas, imageWidth: Int, imageHeight: Int) {
        if (stamp) {
            watermarkRenderer.drawOverlay(canvas, imageWidth, imageHeight, editConfig, editMetadata)
        }
        notes.forEach { EditorNoteRenderer.drawNote(canvas, imageWidth, imageHeight, it) }
    }

    private fun setEditingEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) for (i in 0 until view.childCount) setEditingEnabled(view.getChildAt(i), enabled)
    }

    private fun onSaveClicked() {
        if (saving) return
        if (stamp && loadingStamp) {
            Toast.makeText(this, "正在获取地点和天气，请稍候再保存", Toast.LENGTH_SHORT).show()
            return
        }
        if (batchUris.isNotEmpty() || isChosenOriginalFile || stamp) {
            saveImages(overwriteCurrent = false)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("保存修改")
            .setMessage("覆盖当前照片会直接替换所选图片（对应的无水印原图依然保留，后续仍可继续改水印或去水印）。")
            .setPositiveButton("覆盖当前照片") { _, _ -> saveImages(overwriteCurrent = true) }
            .setNeutralButton("另存为新照片") { _, _ -> saveImages(overwriteCurrent = false) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun saveImages(overwriteCurrent: Boolean) {
        val sources = batchUris.ifEmpty { listOf(chosenUri) }
        saving = true
        setEditingEnabled(editRoot, false)

        lifecycleScope.launch {
            val failed = mutableListOf<Uri>()
            withContext(Dispatchers.IO) {
                val settings = SettingsRepository(this@PhotoEditorActivity).currentConfig()
                sources.forEachIndexed { index, itemUri ->
                    withContext(Dispatchers.Main) { saveButton.text = "${index + 1}/${sources.size}" }
                    runCatching {
                        saveSinglePhoto(
                            itemUri = itemUri,
                            index = index,
                            settings = settings,
                            overwriteCurrent = overwriteCurrent && batchUris.isEmpty(),
                        )
                    }.onFailure { failed.add(itemUri) }
                }
                runCatching {
                    Coil.imageLoader(this@PhotoEditorActivity).memoryCache?.clear()
                }
            }
            saving = false
            setEditingEnabled(editRoot, true)
            saveButton.text = "保存"
            if (failed.isEmpty()) {
                if (stamp) EditWatermarkSession.remember(editConfig, editMetadata, EditWatermarkSession.fixedTime())
                val hint = if (overwriteCurrent) "已更新当前照片，原图已保留" else "已保存 ${sources.size} 张新照片，原图已保留"
                Toast.makeText(this@PhotoEditorActivity, hint, Toast.LENGTH_LONG).show()
                setResult(RESULT_OK)
                finish()
            } else {
                batchUris = failed
                Toast.makeText(
                    this@PhotoEditorActivity,
                    "成功 ${sources.size - failed.size} 张，失败 ${failed.size} 张，再点保存重试",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun saveSinglePhoto(
        itemUri: Uri,
        index: Int,
        settings: WatermarkConfig,
        overwriteCurrent: Boolean,
    ) {
        val itemExifId = storageRepo.readPhotoId(itemUri)
        val itemRecord = metadataStore.readRecord(itemUri, itemExifId)
        val itemOriginal = if (batchUris.isEmpty()) {
            originalUri
        } else {
            storageRepo.findOriginal(itemUri, settings, itemRecord)
        }
        val decodeUri = itemOriginal ?: itemUri
        val output = decodePhoto(decodeUri, 4096) ?: error("无法读取图片")
        try {
            drawDecorations(Canvas(output), output.width, output.height)
            val targetRecordId = if (batchUris.isEmpty()) photoId else (itemExifId ?: itemRecord?.photoId ?: UUID.randomUUID().toString())
            val locationForExif = if (settings.writeGpsExif) editMetadata.location else null
            val savedUri = if (overwriteCurrent && storageRepo.overwriteStream(
                    targetUri = itemUri,
                    locationForExif = locationForExif,
                    photoId = targetRecordId,
                ) { check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "无法写入图片" } }
            ) {
                itemUri
            } else {
                storageRepo.saveStream(
                    fileName = PhotoFileNameGenerator.editedName(storageRepo.resolveDisplayName(itemUri), editMetadata.capturedAt),
                    target = settings.editedTarget(),
                    locationForExif = locationForExif,
                    photoId = targetRecordId,
                ) { check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "无法写入图片" } }.uri
            }
            val origUriStr = (itemOriginal ?: originalUri)?.toString()
            val origName = origUriStr?.let { storageRepo.resolveDisplayName(Uri.parse(it)) } ?: originalFileName
            val updatedRecord = PhotoEditRecord(
                photoId = targetRecordId,
                capturedAt = editMetadata.capturedAt,
                originalUri = origUriStr,
                originalFileName = origName,
                metadata = editMetadata,
                config = editConfig,
                stampEnabled = stamp,
                notesJson = EditorNoteSerializer.encode(notes),
            )
            metadataStore.saveRecord(savedUri, updatedRecord)
        } finally {
            output.recycle()
        }
    }
}
