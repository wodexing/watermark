package com.lx.simplewatermarkcamera.feature.preview

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import com.lx.simplewatermarkcamera.domain.ArrowGeometry
import com.lx.simplewatermarkcamera.domain.ArrowTextBox
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.FontSizeLevel
import com.lx.simplewatermarkcamera.domain.HeadingSnapshot
import com.lx.simplewatermarkcamera.domain.LocationSnapshot
import com.lx.simplewatermarkcamera.domain.OpacityLevel
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import com.lx.simplewatermarkcamera.domain.WeatherSnapshot
import com.lx.simplewatermarkcamera.domain.WeatherSource
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class EditorNoteStyle { Plain, Outline, Label, Arrow }

internal data class EditorNote(
    var text: String,
    var x: Float,
    var y: Float,
    var scale: Float,
    var style: EditorNoteStyle,
    var rotation: Float = 0f,
    var arrowReversed: Boolean = false,
    var textColor: Int = Color.WHITE,
    var backgroundColor: Int = Color.rgb(0, 147, 255),
    var outlineColor: Int = Color.BLACK,
    var bold: Boolean = false,
    var tipX: Float = 0.35f,
    var tipY: Float = 0.6f,
)

internal object EditorNoteSerializer {
    fun encode(notes: List<EditorNote>): String? {
        if (notes.isEmpty()) return null
        val arr = JSONArray()
        notes.forEach { n ->
            arr.put(
                JSONObject()
                    .put("text", n.text)
                    .put("x", n.x.toDouble())
                    .put("y", n.y.toDouble())
                    .put("scale", n.scale.toDouble())
                    .put("style", n.style.name)
                    .put("rot", n.rotation.toDouble())
                    .put("rev", n.arrowReversed)
                    .put("tc", n.textColor)
                    .put("bc", n.backgroundColor)
                    .put("oc", n.outlineColor)
                    .put("bold", n.bold)
                    .put("tx", n.tipX.toDouble())
                    .put("ty", n.tipY.toDouble())
            )
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<EditorNote> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { idx ->
                val o = arr.getJSONObject(idx)
                EditorNote(
                    text = o.optString("text"),
                    x = o.optDouble("x", 0.5).toFloat(),
                    y = o.optDouble("y", 0.45).toFloat(),
                    scale = o.optDouble("scale", 1.0).toFloat(),
                    style = runCatching { EditorNoteStyle.valueOf(o.optString("style")) }
                        .getOrDefault(EditorNoteStyle.Arrow),
                    rotation = o.optDouble("rot", 0.0).toFloat(),
                    arrowReversed = o.optBoolean("rev", false),
                    textColor = o.optInt("tc", Color.RED),
                    backgroundColor = o.optInt("bc", Color.rgb(0, 147, 255)),
                    outlineColor = o.optInt("oc", Color.WHITE),
                    bold = o.optBoolean("bold", false),
                    tipX = o.optDouble("tx", 0.35).toFloat(),
                    tipY = o.optDouble("ty", 0.6).toFloat(),
                )
            }
        }.getOrDefault(emptyList())
    }
}

internal fun showWatermarkEditDialog(
    context: Context,
    currentConfig: WatermarkConfig,
    currentMetadata: CaptureMetadata,
    onRefreshLocationWeather: (onDone: (location: LocationSnapshot?, weather: WeatherSnapshot?) -> Unit) -> Unit,
    onApply: (WatermarkConfig, CaptureMetadata) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val localDt = currentMetadata.capturedAt.atZone(zone).toLocalDateTime()
    val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    val timeFmt = DateTimeFormatter.ofPattern("HH:mm")

    val container = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(36, 20, 36, 12)
    }

    fun labelView(text: String) = TextView(context).apply {
        this.text = text
        textSize = 13f
        setPadding(0, 14, 0, 4)
    }

    val titleInput = EditText(context).apply {
        setText(currentConfig.title)
        hint = "例如：现场实拍 / 工程巡检（留空隐藏标签）"
    }
    val dateInput = EditText(context).apply {
        setText(localDt.format(dateFmt))
        hint = "yyyy-MM-dd"
    }
    val timeInput = EditText(context).apply {
        setText(localDt.format(timeFmt))
        hint = "HH:mm"
    }
    val placeInput = EditText(context).apply {
        setText(currentMetadata.location?.address.orEmpty())
        hint = "地点文本"
    }
    val weatherInput = EditText(context).apply {
        setText(currentMetadata.weather?.text.orEmpty())
        hint = "天气文本（如：晴 25.0℃）"
    }
    val latInput = EditText(context).apply {
        setText(currentMetadata.location?.latitude?.takeIf { it != 0.0 }?.toString().orEmpty())
        hint = "纬度（如 39.9042）"
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
    }
    val lonInput = EditText(context).apply {
        setText(currentMetadata.location?.longitude?.takeIf { it != 0.0 }?.toString().orEmpty())
        hint = "经度（如 116.4074）"
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
    }
    val altInput = EditText(context).apply {
        setText(currentMetadata.location?.altitudeMeters?.let { "%.1f".format(it) }.orEmpty())
        hint = "海拔（米）"
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
    }
    val headingInput = EditText(context).apply {
        setText(currentMetadata.heading?.let { "${it.cardinalDirection} ${it.azimuthDegrees.roundToInt()}" }.orEmpty())
        hint = "方位（如 东北 45）"
    }

    val refreshBtn = Button(context).apply {
        text = "重新获取当前地点和天气"
        isAllCaps = false
        setOnClickListener {
            isEnabled = false
            text = "正在获取地点和天气…"
            onRefreshLocationWeather { newLocation, newWeather ->
                isEnabled = true
                text = "重新获取当前地点和天气"
                newLocation?.let { loc ->
                    WatermarkFormatter.formatLocation(loc)?.takeIf { it.isNotBlank() }?.let(placeInput::setText)
                    latInput.setText(loc.latitude.takeIf { it != 0.0 }?.toString().orEmpty())
                    lonInput.setText(loc.longitude.takeIf { it != 0.0 }?.toString().orEmpty())
                    loc.altitudeMeters?.let { altInput.setText("%.1f".format(it)) }
                }
                newWeather?.text?.takeIf { it.isNotBlank() }?.let(weatherInput::setText)
            }
        }
    }

    val showTimeBox = CheckBox(context).apply { text = "显示时间"; isChecked = currentConfig.showTime }
    val showPlaceBox = CheckBox(context).apply { text = "显示地点"; isChecked = currentConfig.showAddress }
    val showWeatherBox = CheckBox(context).apply { text = "显示天气"; isChecked = currentConfig.showWeather }
    val showCoordsBox = CheckBox(context).apply { text = "显示经纬度"; isChecked = currentConfig.showCoordinates }
    val showAltBox = CheckBox(context).apply { text = "显示海拔"; isChecked = currentConfig.showAltitude }
    val showHeadingBox = CheckBox(context).apply { text = "显示方位"; isChecked = currentConfig.showHeading }
    val showLogoBox = CheckBox(context).apply { text = "显示 Logo"; isChecked = currentConfig.showLogo }

    val fontSpinner = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, FontSizeLevel.entries.map { it.label })
        setSelection(FontSizeLevel.entries.indexOf(currentConfig.fontSizeLevel).coerceAtLeast(0))
    }
    val opacitySpinner = Spinner(context).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, OpacityLevel.entries.map { it.label })
        setSelection(OpacityLevel.entries.indexOf(currentConfig.opacityLevel).coerceAtLeast(0))
    }

    container.addView(labelView("标题标签"))
    container.addView(titleInput)
    container.addView(labelView("日期与时间"))
    container.addView(dateInput)
    container.addView(timeInput)
    container.addView(labelView("地点与天气"))
    container.addView(placeInput)
    container.addView(weatherInput)
    container.addView(refreshBtn)
    container.addView(labelView("经纬度、海拔与方位"))
    container.addView(latInput)
    container.addView(lonInput)
    container.addView(altInput)
    container.addView(headingInput)
    container.addView(labelView("字体大小"))
    container.addView(fontSpinner)
    container.addView(labelView("水印透明度"))
    container.addView(opacitySpinner)
    container.addView(labelView("显示字段开关"))
    listOf(showTimeBox, showPlaceBox, showWeatherBox, showCoordsBox, showAltBox, showHeadingBox, showLogoBox)
        .forEach { container.addView(it) }

    val scroll = ScrollView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        addView(container)
    }

    AlertDialog.Builder(context)
        .setTitle("重新编辑水印")
        .setView(scroll)
        .setNegativeButton("取消", null)
        .setPositiveButton("应用") { _, _ ->
            val parsedDate = runCatching { LocalDate.parse(dateInput.text.toString().trim(), dateFmt) }
                .getOrDefault(localDt.toLocalDate())
            val parsedTime = runCatching { LocalTime.parse(timeInput.text.toString().trim(), timeFmt) }
                .getOrDefault(localDt.toLocalTime())
            val updatedInstant = LocalDateTime.of(parsedDate, parsedTime.withSecond(localDt.second))
                .atZone(zone)
                .toInstant()

            val prevLoc = currentMetadata.location
            val lat = latInput.text.toString().trim().toDoubleOrNull() ?: prevLoc?.latitude ?: 0.0
            val lon = lonInput.text.toString().trim().toDoubleOrNull() ?: prevLoc?.longitude ?: 0.0
            val alt = altInput.text.toString().trim().toDoubleOrNull()
            val placeText = placeInput.text.toString().trim()
            val newLocation = if (placeText.isNotEmpty() || lat != 0.0 || lon != 0.0 || alt != null) {
                LocationSnapshot(
                    latitude = lat,
                    longitude = lon,
                    accuracyMeters = prevLoc?.accuracyMeters,
                    altitudeMeters = alt,
                    address = placeText.ifEmpty { null },
                    capturedAt = updatedInstant,
                )
            } else null

            val weatherText = weatherInput.text.toString().trim()
            val newWeather = weatherText.takeIf { it.isNotEmpty() }?.let {
                WeatherSnapshot(
                    text = it,
                    temperatureCelsius = currentMetadata.weather?.temperatureCelsius,
                    fetchedAt = Instant.now(),
                    source = WeatherSource.Cache,
                )
            }

            val headingRaw = headingInput.text.toString().trim()
            val newHeading = parseHeading(headingRaw, currentMetadata.heading)

            val newConfig = currentConfig.copy(
                title = titleInput.text.toString().trim(),
                showTime = showTimeBox.isChecked,
                showAddress = showPlaceBox.isChecked,
                showWeather = showWeatherBox.isChecked,
                showCoordinates = showCoordsBox.isChecked,
                showAltitude = showAltBox.isChecked,
                showHeading = showHeadingBox.isChecked,
                showLogo = showLogoBox.isChecked,
                fontSizeLevel = FontSizeLevel.entries[fontSpinner.selectedItemPosition.coerceIn(0, FontSizeLevel.entries.lastIndex)],
                opacityLevel = OpacityLevel.entries[opacitySpinner.selectedItemPosition.coerceIn(0, OpacityLevel.entries.lastIndex)],
            )
            onApply(newConfig, CaptureMetadata(updatedInstant, newLocation, newWeather, newHeading))
        }
        .show()
}

private fun parseHeading(raw: String, fallback: HeadingSnapshot?): HeadingSnapshot? {
    if (raw.isBlank()) return null
    val deg = Regex("(-?\\d+(?:\\.\\d+)?)").find(raw)?.groupValues?.get(1)?.toFloatOrNull()
        ?: fallback?.azimuthDegrees ?: 0f
    val dir = raw.replace(Regex("[0-9.°\\s-]"), "").ifBlank { fallback?.cardinalDirection ?: "北" }
    return HeadingSnapshot(
        azimuthDegrees = deg,
        cardinalDirection = dir,
        accuracy = fallback?.accuracy ?: com.lx.simplewatermarkcamera.domain.HeadingAccuracy.Medium,
    )
}

internal object EditorNoteRenderer {
    private data class TextMetrics(val unit: Float, val width: Float, val height: Float)

    private fun metrics(note: EditorNote, imageWidth: Int, imageHeight: Int): TextMetrics {
        val unit = min(imageWidth, imageHeight) * 48f / 1080f * note.scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = unit; isFakeBoldText = note.bold }
        val lines = note.text.split('\n')
        val width = lines.maxOfOrNull(paint::measureText)?.coerceAtLeast(unit) ?: unit
        return TextMetrics(unit, width, lines.size * paint.fontSpacing)
    }

    fun textBox(note: EditorNote, imageWidth: Int, imageHeight: Int): ArrowTextBox {
        val m = metrics(note, imageWidth, imageHeight)
        return ArrowTextBox(
            centerX = note.x * imageWidth,
            centerY = note.y * imageHeight,
            halfWidth = m.width / 2f,
            halfHeight = m.height / 2f,
            rotationDegrees = note.rotation,
        )
    }

    fun unitOf(note: EditorNote, imageWidth: Int, imageHeight: Int): Float =
        min(imageWidth, imageHeight) * 48f / 1080f * note.scale

    fun textBounds(note: EditorNote, imageWidth: Int, imageHeight: Int): RectF {
        val m = metrics(note, imageWidth, imageHeight)
        val x = note.x * imageWidth
        val y = note.y * imageHeight
        val padding = m.unit * 0.65f
        return RectF(x - m.width / 2f - padding, y - m.height / 2f - padding, x + m.width / 2f + padding, y + m.height / 2f + padding)
    }

    fun selectionBounds(note: EditorNote, imageWidth: Int, imageHeight: Int): RectF {
        val rect = textBounds(note, imageWidth, imageHeight)
        if (note.style == EditorNoteStyle.Arrow) {
            val pad = unitOf(note, imageWidth, imageHeight) * 0.65f
            val tx = note.tipX * imageWidth
            val ty = note.tipY * imageHeight
            rect.union(tx - pad, ty - pad, tx + pad, ty + pad)
        }
        return rect
    }

    fun drawSelection(canvas: Canvas, note: EditorNote, imageWidth: Int, imageHeight: Int) {
        val rect = textBounds(note, imageWidth, imageHeight)
        val shortEdge = min(imageWidth, imageHeight).toFloat()
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = shortEdge * 0.002f
        }
        canvas.drawRect(rect, border)
        val radius = shortEdge * 0.027f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val symbol = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = radius * 1.2f; textAlign = Paint.Align.CENTER; isFakeBoldText = true
        }
        val handles = mutableListOf(Triple(rect.left, rect.top, "×"), Triple(rect.right, rect.bottom, "⤢"))
        if (note.style == EditorNoteStyle.Arrow) handles += Triple(rect.right, rect.top, "↻")
        handles.forEach { (x, y, icon) ->
            canvas.drawCircle(x, y, radius, fill)
            canvas.drawText(icon, x, y - (symbol.ascent() + symbol.descent()) / 2f, symbol)
        }
        if (note.style == EditorNoteStyle.Arrow) {
            val tx = note.tipX * imageWidth
            val ty = note.tipY * imageHeight
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(0, 147, 255); style = Paint.Style.STROKE; strokeWidth = shortEdge * 0.005f
            }
            canvas.drawCircle(tx, ty, radius * 0.85f, ring)
            canvas.drawCircle(tx, ty, radius * 0.85f, border)
        }
    }

    fun drawNote(canvas: Canvas, imageWidth: Int, imageHeight: Int, note: EditorNote) {
        val unit = unitOf(note, imageWidth, imageHeight)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = note.textColor; textSize = unit; isFakeBoldText = note.bold; textAlign = Paint.Align.CENTER
        }
        val outline = Paint(fill).apply {
            color = note.outlineColor; style = Paint.Style.STROKE
            strokeWidth = unit * 0.1f; strokeJoin = Paint.Join.ROUND
        }
        if (note.style == EditorNoteStyle.Arrow) drawArrow(canvas, imageWidth, imageHeight, note, fill, outline)
        val lines = note.text.split('\n')
        val textWidth = lines.maxOfOrNull(fill::measureText) ?: 0f
        val textHeight = lines.size * fill.fontSpacing
        canvas.save()
        canvas.translate(note.x * imageWidth, note.y * imageHeight)
        canvas.rotate(note.rotation)
        if (note.style == EditorNoteStyle.Label) {
            val pad = unit * 0.38f
            val background = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = note.backgroundColor }
            canvas.drawRoundRect(
                -textWidth / 2f - pad, -textHeight / 2f - pad * 0.55f,
                textWidth / 2f + pad, textHeight / 2f + pad * 0.55f,
                unit / 6f, unit / 6f, background,
            )
        }
        var baseline = -textHeight / 2f - fill.fontMetrics.ascent
        lines.forEach { line ->
            if (note.style == EditorNoteStyle.Outline || note.style == EditorNoteStyle.Arrow) {
                canvas.drawText(line, 0f, baseline, outline)
            }
            canvas.drawText(line, 0f, baseline, fill)
            baseline += fill.fontSpacing
        }
        canvas.restore()
    }

    private fun drawArrow(canvas: Canvas, imageWidth: Int, imageHeight: Int, note: EditorNote, fill: Paint, outline: Paint) {
        val unit = fill.textSize
        val layout = ArrowGeometry.layout(
            box = textBox(note, imageWidth, imageHeight),
            tipX = note.tipX * imageWidth,
            tipY = note.tipY * imageHeight,
            gap = unit * 0.3f,
            lead = unit * 1.2f,
        )
        val headLength = unit * 0.6f
        val path = Path().apply {
            moveTo(layout.anchor.x, layout.anchor.y)
            layout.elbow?.let { lineTo(it.x, it.y) }
            val a = layout.headAngleRadians
            lineTo(layout.tip.x - headLength * 0.6f * cos(a), layout.tip.y - headLength * 0.6f * sin(a))
        }
        val head = Path().apply {
            val a = layout.headAngleRadians
            moveTo(layout.tip.x, layout.tip.y)
            lineTo(layout.tip.x - headLength * cos(a - 0.45f), layout.tip.y - headLength * sin(a - 0.45f))
            lineTo(layout.tip.x - headLength * cos(a + 0.45f), layout.tip.y - headLength * sin(a + 0.45f))
            close()
        }
        val lineWidth = unit * 0.14f
        val halo = Paint(outline).apply {
            style = Paint.Style.STROKE; strokeWidth = lineWidth + unit * 0.1f
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val haloFill = Paint(outline).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = unit * 0.1f }
        val line = Paint(fill).apply {
            style = Paint.Style.STROKE; strokeWidth = lineWidth; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val headFill = Paint(fill).apply { style = Paint.Style.FILL }
        canvas.drawPath(path, halo)
        canvas.drawPath(head, haloFill)
        canvas.drawPath(path, line)
        canvas.drawPath(head, headFill)
    }
}
