package com.lx.simplewatermarkcamera.feature.preview

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Matrix
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import com.lx.simplewatermarkcamera.data.PhotoEditMetadataStore
import com.lx.simplewatermarkcamera.data.editedTarget
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class PhotoEditorActivity : androidx.activity.ComponentActivity() {
    private enum class NoteStyle { Plain, Outline, Label, Arrow }
    private enum class Gesture { None, Move, Tip, Delete, Reverse, ResizeRotate }
    private data class Note(
        var text: String, var x: Float, var y: Float, var scale: Float,
        var style: NoteStyle, var rotation: Float = 0f, var arrowReversed: Boolean = false,
        var textColor: Int = Color.WHITE, var backgroundColor: Int = Color.rgb(0, 147, 255),
        var outlineColor: Int = Color.BLACK, var bold: Boolean = false,
        var tipX: Float = 0.35f, var tipY: Float = 0.6f,
    )

    private lateinit var editRoot: LinearLayout
    private var textPanel: LinearLayout? = null
    private lateinit var photo: Bitmap
    private lateinit var sourceUri: Uri
    private lateinit var editor: EditorView
    private lateinit var fontControls: LinearLayout
    private lateinit var watermarkButton: Button
    private lateinit var saveButton: Button
    private var batchUris = listOf<Uri>()
    private var saving = false
    private val notes = mutableListOf<Note>()
    private var stamp = false
    private var stampTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
    private var stampDate = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
    private var stampWeek = LocalDateTime.now().format(DateTimeFormatter.ofPattern("EEEE", java.util.Locale.CHINA))
    private var stampPlace = ""
    private var stampWeather = ""
    private var loadingStamp = false
    private val stampPermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.any { it }) loadStampMetadata()
        else Toast.makeText(this, "请允许定位权限以获取地点和天气", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val chosen = intent.getStringExtra("photo_uri")?.let(Uri::parse) ?: run { finish(); return }
        batchUris = intent.getStringArrayListExtra("photo_uris")?.map(Uri::parse).orEmpty()
        PhotoEditMetadataStore(this).read(chosen)?.let { saved ->
            val captured = saved.capturedAt.atZone(java.time.ZoneId.systemDefault())
            stampTime = captured.format(DateTimeFormatter.ofPattern("HH:mm"))
            stampDate = captured.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
            stampWeek = captured.format(DateTimeFormatter.ofPattern("EEEE", java.util.Locale.CHINA))
            stampPlace = saved.place
            stampWeather = saved.weather
        }
        val original = findOriginal(chosen)
        stamp = original != null || batchUris.isNotEmpty()
        sourceUri = original ?: chosen
        photo = decodePhoto(sourceUri, 4096) ?: run { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(21, 21, 21)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.rgb(21, 21, 21)) }
        header.addView(button("返回") { finish() }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply { text = if (batchUris.isEmpty()) "编辑照片" else "批量 ${batchUris.size} 张\n预览首张，统一水印"; textSize = 17f; setTextColor(Color.WHITE); gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, -2, 2f))
        saveButton = button("保存") { saveImage() }
        header.addView(saveButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        editor = EditorView()
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        fontControls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        root.addView(fontControls)
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER }
        actions.addView(button("加字") { chooseTextStyle() }, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(button("编辑文字") { editor.selectedNote?.let(::editNote) }, LinearLayout.LayoutParams(0, -2, 1f))
        watermarkButton = button("加水印") {
            stamp = !stamp
            updateWatermarkButton(); editor.invalidate()
            if (stamp) ensureStampMetadata()
        }
        updateWatermarkButton()
        actions.addView(watermarkButton, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(actions)
        val footer = LinearLayout(this)
        footer.addView(button("编辑水印") { editStamp() }, LinearLayout.LayoutParams(0, -2, 1f))
        footer.addView(button("删除文字") { editor.selectedNote?.let { notes.remove(it); editor.selectedNote = null; updateFontControls(); editor.invalidate() } },
            LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(footer)
        editRoot = root
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContentView(root)
        if (stamp) ensureStampMetadata()
    }

    private fun ensureStampMetadata() {
        if (stampPlace.isNotBlank() && stampWeather.isNotBlank()) return
        val granted = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION).any {
            androidx.core.content.ContextCompat.checkSelfPermission(this, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (granted) loadStampMetadata() else stampPermissions.launch(arrayOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun loadStampMetadata() {
        if (loadingStamp) return
        loadingStamp = true
        watermarkButton.text = "获取地点天气中…"
        lifecycleScope.launch {
            try {
                val location = com.lx.simplewatermarkcamera.data.LocationRepository(this@PhotoEditorActivity)
                    .currentOrLastKnownLocation(true)
                val weather = com.lx.simplewatermarkcamera.data.WeatherRepository().currentWeather(location)
                if (stampPlace.isBlank()) stampPlace = com.lx.simplewatermarkcamera.domain.WatermarkFormatter.formatLocation(location).orEmpty()
                if (stampWeather.isBlank()) stampWeather = weather?.text.orEmpty()
                editor.invalidate()
                if (stampPlace.isBlank() || stampWeather.isBlank()) Toast.makeText(this@PhotoEditorActivity,
                    "地点或天气未获取，请检查定位和网络，再点击加水印重试", Toast.LENGTH_LONG).show()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(this@PhotoEditorActivity, "获取失败，请检查定位和网络后重试", Toast.LENGTH_LONG).show()
            } finally {
                loadingStamp = false
                updateWatermarkButton()
            }
        }
    }

    private fun button(textValue: String, click: () -> Unit) = Button(this).apply {
        text = textValue
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.rgb(34, 34, 34))
        setOnClickListener { click() }
    }

    private fun updateWatermarkButton() {
        watermarkButton.text = if (stamp) "去水印" else "加水印"
        watermarkButton.setTextColor(if (stamp) Color.rgb(0, 147, 255) else Color.WHITE)
    }

    private fun chooseTextStyle() = addNote(NoteStyle.Arrow)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun addNote(style: NoteStyle) {
        val unit = min(photo.width, photo.height) * 48f / 1080f
        editNote(Note("", 0.5f, 0.45f, 1f, style, textColor = Color.RED, outlineColor = Color.WHITE,
            tipX = 0.5f - unit * 3f / photo.width,
            tipY = 0.45f + unit * 2.5f / photo.height), true)
    }

    private fun editNote(note: Note, isNew: Boolean = false) {
        if (textPanel != null) return
        val draft = note.copy()
        if (isNew) notes.add(draft) else notes[notes.indexOf(note)] = draft
        editor.selectedNote = draft
        for (i in 2 until editRoot.childCount) editRoot.getChildAt(i).visibility = View.GONE
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(28, 28, 28)) }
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
        val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val choices = listOf(NoteStyle.Plain to "标签", NoteStyle.Arrow to "标注", NoteStyle.Outline to "描边文字", NoteStyle.Label to "背景文字")
        fun refreshStyles() {
            for (i in 0 until styles.childCount) {
                styles.getChildAt(i).setBackgroundColor(if (choices[i].first == draft.style) Color.rgb(0, 147, 255) else Color.rgb(45, 45, 45))
            }
            editor.invalidate()
        }
        choices.forEach { (style, label) ->
            styles.addView(button(label) { draft.style = style; draft.outlineColor = Color.WHITE; refreshStyles() },
                LinearLayout.LayoutParams(dp(100), dp(56)).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        }
        scroll.addView(styles); panel.addView(scroll)
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.WHITE) }
        val input = EditText(this).apply { setText(draft.text); hint = "请输入文字"; setTextColor(Color.BLACK); maxLines = 3 }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        fun close() {
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
            editRoot.removeView(panel); textPanel = null
            for (i in 2 until editRoot.childCount) editRoot.getChildAt(i).visibility = View.VISIBLE
            updateFontControls(); editor.invalidate()
        }
        row.addView(button("完成") {
            if (draft.text.isBlank()) { notes.remove(draft); editor.selectedNote = null }
            close()
        })
        panel.addView(row); editRoot.addView(panel)
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { draft.text = s.toString(); editor.invalidate() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        refreshStyles(); input.requestFocus()
        input.postDelayed({ (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT) }, 150)
    }
    private fun updateFontControls() {
        fontControls.removeAllViews()
        val note = editor.selectedNote ?: run { fontControls.visibility = View.GONE; return }
        fontControls.visibility = View.VISIBLE
        fontControls.addView(TextView(this).apply { text = "A"; textSize = 16f; setTextColor(Color.WHITE) })
        val slider = SeekBar(this).apply {
            max = 365
            progress = ((note.scale - 0.35f) * 100).toInt().coerceIn(0, 365)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    note.scale = 0.35f + value / 100f
                    editor.invalidate()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        fontControls.addView(slider, LinearLayout.LayoutParams(0, -2, 1f))
        fontControls.addView(TextView(this).apply { text = "A"; textSize = 24f; setTextColor(Color.WHITE) })
        fontControls.addView(button("粗体") { note.bold = !note.bold; editor.invalidate() })
    }

    private fun editStamp() {
        val fields = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 8, 24, 8) }
        val time = EditText(this).apply { setText(stampTime); hint = "时间" }
        val date = EditText(this).apply { setText(stampDate); hint = "日期" }
        val place = EditText(this).apply { setText(stampPlace); hint = "地点" }
        val weather = EditText(this).apply { setText(stampWeather); hint = "天气" }
        fields.addView(time); fields.addView(date); fields.addView(place); fields.addView(weather)
        AlertDialog.Builder(this).setTitle("编辑水印").setView(fields)
            .setNegativeButton("取消", null).setPositiveButton("应用") { _, _ ->
                stampTime = time.text.toString(); stampDate = date.text.toString()
                stampPlace = place.text.toString()
                stampWeather = weather.text.toString(); stamp = true
                updateWatermarkButton(); editor.invalidate()
                ensureStampMetadata()
            }.show()
    }

    private fun findOriginal(uri: Uri, preloadedConfig: com.lx.simplewatermarkcamera.domain.WatermarkConfig? = null): Uri? {
        PhotoEditMetadataStore(this).read(uri)?.originalUri?.let(Uri::parse)?.let { candidate ->
            val ok = runCatching { contentResolver.openInputStream(candidate)?.use { true } ?: false }.getOrDefault(false)
            if (ok) return candidate
        }
        val config = preloadedConfig ?: kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            com.lx.simplewatermarkcamera.data.SettingsRepository(this@PhotoEditorActivity).currentConfig()
        }
        return com.lx.simplewatermarkcamera.data.PhotoStorageRepository(this).findOriginal(uri, config)
    }

    private fun decodePhoto(uri: Uri, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        if (maxEdge > 0) while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxEdge) sample *= 2
        val bitmap = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            })
        } ?: return null
        val orientation = runCatching { contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
            Matrix().apply { postRotate(degrees) }, true).also { bitmap.recycle() }
    }

    private fun selectionBounds(note: Note, imageWidth: Int, imageHeight: Int): RectF {
        val unit = min(imageWidth, imageHeight) * 48f / 1080f * note.scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = unit }
        val width = note.text.split('\n').maxOfOrNull(paint::measureText) ?: unit
        val height = note.text.split('\n').size * paint.fontSpacing
        val x = note.x * imageWidth
        val y = note.y * imageHeight
        val padding = unit * 0.65f
        val left = if (note.style == NoteStyle.Arrow) minOf(x - width / 2f, note.tipX * imageWidth) else x - width / 2f
        val bottom = if (note.style == NoteStyle.Arrow) maxOf(y + height / 2f, note.tipY * imageHeight) else y + height / 2f
        return RectF(left - padding, y - height / 2f - padding,
            x + width / 2f + padding, bottom + padding)
    }

    private fun drawSelection(canvas: Canvas, note: Note, imageWidth: Int, imageHeight: Int) {
        val rect = selectionBounds(note, imageWidth, imageHeight)
        val shortEdge = min(imageWidth, imageHeight).toFloat()
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = shortEdge * 0.002f
        }
        canvas.drawRect(rect, border)
        val radius = shortEdge * 0.027f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val symbol = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = radius * 1.2f; textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val handles = mutableListOf(Triple(rect.left, rect.top, "×"),
            Triple(rect.right, rect.bottom, "⤢"))
        if (note.style == NoteStyle.Arrow) handles += Triple(rect.right, rect.top, "↔")
        handles.forEach { (x, y, icon) ->
            canvas.drawCircle(x, y, radius, fill)
            canvas.drawText(icon, x, y - (symbol.ascent() + symbol.descent()) / 2f, symbol)
        }
    }

    private inner class EditorView : View(this@PhotoEditorActivity) {
        private val bounds = RectF()
        var selectedNote: Note? = null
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
            val w = photo.width * scale; val h = photo.height * scale
            bounds.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            canvas.drawBitmap(photo, null, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.save(); canvas.translate(bounds.left, bounds.top); canvas.scale(scale, scale)
            drawDecorations(canvas, photo.width, photo.height)
            selectedNote?.let { drawSelection(canvas, it, photo.width, photo.height) }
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
                        selectedNote = notes.asReversed().firstOrNull { note ->
                            selectionBounds(note, photo.width, photo.height).contains(px, py)
                        }
                        gesture = selectedNote?.let { note ->
                            val nearTip = note.style == NoteStyle.Arrow &&
                                distance(note.tipX, note.tipY, x, y) < 0.006f
                            if (nearTip) Gesture.Tip else Gesture.Move
                        } ?: Gesture.None
                    }
                    selectedNote?.let { note ->
                        val dx = px - note.x * photo.width
                        val dy = py - note.y * photo.height
                        startDistance = kotlin.math.hypot(dx, dy).coerceAtLeast(1f)
                        startAngle = atan2(dy, dx)
                        startScale = note.scale
                        startRotation = note.rotation
                    }
                    updateFontControls()
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> selectedNote?.let {
                    if (kotlin.math.hypot(event.x - downX, event.y - downY) > android.view.ViewConfiguration.get(context).scaledTouchSlop) moved = true
                    if (!moved) return true
                    when (gesture) {
                        Gesture.Tip -> { it.tipX = x; it.tipY = y }
                        Gesture.ResizeRotate -> {
                            val dx = px - it.x * photo.width
                            val dy = py - it.y * photo.height
                            it.scale = (startScale * kotlin.math.hypot(dx, dy) / startDistance).coerceIn(0.35f, 4f)
                            it.rotation = startRotation + Math.toDegrees((atan2(dy, dx) - startAngle).toDouble()).toFloat()
                        }
                        Gesture.Move -> {
                            val dx = x - it.x; val dy = y - it.y
                            it.x = x; it.y = y
                            it.tipX += dx; it.tipY += dy
                        }
                        else -> Unit
                    }
                    invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    val tapped = selectedNote?.takeIf { !moved && gesture == Gesture.Move }
                    when (gesture) {
                        Gesture.Delete -> selectedNote?.let { notes.remove(it); selectedNote = null }
                        Gesture.Reverse -> selectedNote?.let {
                            it.arrowReversed = !it.arrowReversed
                            it.tipX = (2f * it.x - it.tipX).coerceIn(0f, 1f)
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
            val rect = selectionBounds(note, photo.width, photo.height)
            val r = min(photo.width, photo.height) * 0.05f
            fun near(cx: Float, cy: Float) = kotlin.math.hypot(px - cx, py - cy) <= r
            return when {
                near(rect.left, rect.top) -> Gesture.Delete
                note.style == NoteStyle.Arrow && near(rect.right, rect.top) -> Gesture.Reverse
                near(rect.right, rect.bottom) -> Gesture.ResizeRotate
                else -> Gesture.None
            }
        }
        private fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float {
            val dx = ax - bx; val dy = ay - by; return dx * dx + dy * dy
        }
    }

    private fun drawDecorations(canvas: Canvas, imageWidth: Int, imageHeight: Int) {
        if (stamp) {
            val shortEdge = min(imageWidth, imageHeight).toFloat()
            val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; textSize = shortEdge * 0.07f; isFakeBoldText = true
                setShadowLayer(4f, 1f, 2f, Color.BLACK)
            }
            val small = Paint(big).apply { textSize = shortEdge * 0.032f }
            val x = shortEdge * 0.025f
            val bottom = imageHeight - shortEdge * 0.025f
            val bigY = bottom - small.textSize * 1.65f
            canvas.drawText(stampTime, x, bigY, big)
            val dividerX = x + big.measureText(stampTime) + shortEdge * 0.018f
            val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 192, 24); strokeWidth = shortEdge * 0.005f
            }
            canvas.drawLine(dividerX, bigY - big.textSize, dividerX, bigY + small.textSize * 0.15f, divider)
            val rightX = dividerX + shortEdge * 0.025f
            canvas.drawText(stampDate, rightX, bigY - small.textSize * 0.75f, small)
            canvas.drawText("$stampWeek  $stampWeather", rightX, bigY + small.textSize * 0.4f, small)
            canvas.drawText(stampPlace, x, bottom, small)
        }
        notes.forEach { drawNote(canvas, imageWidth, imageHeight, it) }
    }

    private fun drawNote(canvas: Canvas, imageWidth: Int, imageHeight: Int, note: Note) {
        val unit = min(imageWidth, imageHeight) * 48f / 1080f * note.scale
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = note.textColor; textSize = unit; isFakeBoldText = note.bold
            textAlign = Paint.Align.CENTER
        }
        val lines = note.text.split('\n')
        val textWidth = lines.maxOfOrNull(fill::measureText) ?: 0f
        val textHeight = lines.size * fill.fontSpacing
        canvas.save()
        canvas.translate(note.x * imageWidth, note.y * imageHeight)
        canvas.rotate(note.rotation)
        if (note.style == NoteStyle.Label) {
            val pad = unit * 0.38f
            val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = note.backgroundColor }
            canvas.drawRoundRect(-textWidth / 2f - pad, -textHeight / 2f - pad * 0.55f,
                textWidth / 2f + pad, textHeight / 2f + pad * 0.55f,
                unit / 6f, unit / 6f, background)
        }
        val outline = Paint(fill).apply {
            color = note.outlineColor; style = Paint.Style.STROKE
            strokeWidth = unit * 0.1f; strokeJoin = Paint.Join.ROUND
        }
        var baseline = -textHeight / 2f - fill.fontMetrics.ascent -
            if (note.style == NoteStyle.Arrow) unit * 0.3f else 0f
        lines.forEach { line ->
            if (note.style == NoteStyle.Outline || note.style == NoteStyle.Arrow) {
                canvas.drawText(line, 0f, baseline, outline)
            }
            canvas.drawText(line, 0f, baseline, fill)
            baseline += fill.fontSpacing
        }
        canvas.restore()
        if (note.style == NoteStyle.Arrow) {
            canvas.save()
            canvas.rotate(note.rotation, note.x * imageWidth, note.y * imageHeight)
            drawArrow(canvas, imageWidth, imageHeight, note, fill)
            canvas.restore()
        }
    }

    private fun drawArrow(canvas: Canvas, imageWidth: Int, imageHeight: Int, note: Note, paint: Paint) {
        val x = note.x * imageWidth; val y = note.y * imageHeight
        val tx = note.tipX * imageWidth; val ty = note.tipY * imageHeight
        val line = Paint(paint).apply {
            style = Paint.Style.STROKE; strokeWidth = paint.textSize * 0.14f
            strokeCap = Paint.Cap.ROUND
        }
        val startY = y + note.text.split('\n').size * paint.fontSpacing / 2f + paint.textSize * 0.25f
        val direction = if (tx < x) -1f else 1f
        val elbowX = x + direction * maxOf(paint.textSize * 1.7f, kotlin.math.abs(tx - x) * 0.65f)
        canvas.drawLine(x, startY, elbowX, startY, line)
        canvas.drawLine(elbowX, startY, tx, ty, line)
        val angle = atan2(ty - startY, tx - elbowX)
        val head = paint.textSize * 0.5f
        canvas.drawLine(tx, ty, tx - head * cos(angle - 0.49f), ty - head * sin(angle - 0.49f), line)
        canvas.drawLine(tx, ty, tx - head * cos(angle + 0.49f), ty - head * sin(angle + 0.49f), line)
    }

    private fun setEditingEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) setEditingEnabled(view.getChildAt(i), enabled)
    }

    private fun saveEditedPhoto(
        source: Uri,
        index: Int,
        config: com.lx.simplewatermarkcamera.domain.WatermarkConfig,
    ) {
        val output = decodePhoto(findOriginal(source, config) ?: source, 4096) ?: error("无法读取图片")
        try {
            drawDecorations(Canvas(output), output.width, output.height)
            val target = config.editedTarget()
            com.lx.simplewatermarkcamera.data.PhotoStorageRepository(this).saveStream(
                fileName = "EDIT_${System.currentTimeMillis()}_${index}.jpg",
                target = target,
            ) { check(output.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "无法写入图片" } }
        } finally { output.recycle() }
    }

    private fun saveImage() {
        if (saving) return
        if (stamp && loadingStamp) {
            Toast.makeText(this, "正在获取地点和天气，请稍候再保存", Toast.LENGTH_SHORT).show()
            return
        }
        val sources = batchUris.ifEmpty { listOf(sourceUri) }
        saving = true; setEditingEnabled(editRoot, false)
        Thread {
            val config = kotlinx.coroutines.runBlocking {
                com.lx.simplewatermarkcamera.data.SettingsRepository(this@PhotoEditorActivity).currentConfig()
            }
            val failed = mutableListOf<Uri>()
            sources.forEachIndexed { index, source ->
                runOnUiThread { saveButton.text = "${index + 1}/${sources.size}" }
                runCatching { saveEditedPhoto(source, index, config) }.onFailure { failed.add(source) }
            }
            runOnUiThread {
                saving = false; setEditingEnabled(editRoot, true); saveButton.text = "保存"
                if (failed.isEmpty()) {
                    Toast.makeText(this, "已保存 ${sources.size} 张图片，原图已保留", Toast.LENGTH_LONG).show(); finish()
                } else {
                    batchUris = failed
                    Toast.makeText(this, "成功 ${sources.size - failed.size} 张，失败 ${failed.size} 张，再点保存重试失败项", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
