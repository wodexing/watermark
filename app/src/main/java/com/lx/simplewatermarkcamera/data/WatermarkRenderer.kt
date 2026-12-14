package com.lx.simplewatermarkcamera.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import androidx.exifinterface.media.ExifInterface
import com.lx.simplewatermarkcamera.R
import com.lx.simplewatermarkcamera.domain.CaptureMetadata
import com.lx.simplewatermarkcamera.domain.LogoPosition
import com.lx.simplewatermarkcamera.domain.LogoSource
import com.lx.simplewatermarkcamera.domain.RectSpec
import com.lx.simplewatermarkcamera.domain.WatermarkComposer
import com.lx.simplewatermarkcamera.domain.WatermarkConfig
import com.lx.simplewatermarkcamera.domain.WatermarkContent
import com.lx.simplewatermarkcamera.domain.WatermarkFormatter
import com.lx.simplewatermarkcamera.domain.WatermarkLayoutCalculator
import com.lx.simplewatermarkcamera.domain.WatermarkLine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import kotlin.math.min
import kotlin.math.roundToInt

class WatermarkRenderer(private val context: Context? = null) {
    private val logoLock = Any()
    private var cachedLogoKey: String? = null
    private var cachedLogoBitmap: Bitmap? = null
    private val boldTypeface: Typeface by lazy { Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

    fun renderJpeg(source: File, config: WatermarkConfig, metadata: CaptureMetadata): ByteArray =
        ByteArrayOutputStream(2 * 1024 * 1024).use { output ->
            renderToStream(source, config, metadata, output)
            output.toByteArray()
        }

    fun renderToStream(
        source: File,
        config: WatermarkConfig,
        metadata: CaptureMetadata,
        output: OutputStream,
    ) {
        val bitmap = decodeAndOrientMutable(source)
        try {
            drawOverlay(Canvas(bitmap), bitmap.width, bitmap.height, config, metadata)
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) { "无法编码水印照片" }
        } finally {
            bitmap.recycle()
        }
    }

    fun drawOverlay(
        canvas: Canvas,
        imageWidth: Int,
        imageHeight: Int,
        config: WatermarkConfig,
        metadata: CaptureMetadata,
    ) {
        val content = WatermarkComposer.compose(config, metadata)
        val fontScale = config.fontSizeLevel.scale * 0.85f
        val alphaFactor = config.opacityLevel.alpha
        val alphaInt = (255 * alphaFactor).roundToInt().coerceIn(0, 255)
        val hasLogo = config.showLogo && config.logoSource != LogoSource.None
        val filteredLines = content.lines.filter {
            !it.text.startsWith("🕒") && !it.label.contains("时间") && (!config.showTime || !it.label.contains("天气"))
        }
        val card = WatermarkLayoutCalculator.bottomCard(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            lineCount = filteredLines.size,
            hasLogo = hasLogo,
            fontScale = fontScale,
            logoPosition = config.logoPosition,
            hasTitle = content.title.isNotBlank(),
        )
        val shortEdge = min(imageWidth, imageHeight)
        val scale = (shortEdge / 1080f) * fontScale
        val padding = (18f * scale).coerceAtLeast(12f)
        val margin = (shortEdge * 0.03f).coerceAtLeast(12f)
        val maxAllowedBottom = imageHeight.toFloat() - margin
        val paints = createPaints(scale, alphaFactor, alphaInt, config)
        val logoBitmap = if (hasLogo) getOrDecodeLogo(config) else null

        renderCardContents(
            canvas = canvas,
            card = card,
            content = content,
            filteredLines = filteredLines,
            config = config,
            metadata = metadata,
            logoBitmap = logoBitmap,
            paints = paints,
            scale = scale,
            padding = padding,
            maxAllowedBottom = maxAllowedBottom,
        )
    }

    private fun renderCardContents(
        canvas: Canvas,
        card: RectSpec,
        content: WatermarkContent,
        filteredLines: List<WatermarkLine>,
        config: WatermarkConfig,
        metadata: CaptureMetadata,
        logoBitmap: Bitmap?,
        paints: OverlayPaints,
        scale: Float,
        padding: Float,
        maxAllowedBottom: Float,
    ) {
        var startY = card.top.toFloat() + padding
        val baseLeft = card.left.toFloat() + padding
        if (logoBitmap != null && config.logoPosition == LogoPosition.Above) {
            val h = drawLogo(canvas, logoBitmap, baseLeft, startY, 110f * scale, maxAllowedBottom, paints.logo)
            startY += h + 12f * scale
        }
        var textLeft = baseLeft
        if (logoBitmap != null && config.logoPosition == LogoPosition.Left) {
            val aspect = logoBitmap.width.toFloat() / logoBitmap.height.toFloat().coerceAtLeast(1f)
            val drawHeight = 130f * scale
            val drawWidth = drawHeight * aspect
            drawLogo(canvas, logoBitmap, baseLeft, startY, drawHeight, maxAllowedBottom, paints.logo)
            textLeft = baseLeft + drawWidth + 18f * scale
        }

        var y = startY - paints.title.fontMetrics.ascent
        if (content.title.isNotBlank()) {
            y = drawTitleTag(canvas, content.title, textLeft, startY, y, scale, maxAllowedBottom, paints)
        }
        if (config.showTime) {
            y = drawTimeBlock(canvas, config, metadata, textLeft, y, scale, maxAllowedBottom, paints)
        }
        val maxTextWidth = (card.right.toFloat() - padding - textLeft).coerceAtLeast(1f)
        filteredLines.forEach { line ->
            if (y <= maxAllowedBottom) {
                canvas.drawText(ellipsize(line.text, paints.line, maxTextWidth), textLeft, y, paints.line)
                y += paints.line.fontSpacing * 1.25f
            }
        }
        if (logoBitmap != null && config.logoPosition == LogoPosition.Below) {
            val drawHeight = 100f * scale
            val logoTop = (y + 6f * scale).coerceAtMost(maxAllowedBottom - drawHeight)
            drawLogo(canvas, logoBitmap, textLeft, logoTop, drawHeight, maxAllowedBottom, paints.logo)
        }
    }

    private fun drawLogo(
        canvas: Canvas,
        logoBitmap: Bitmap,
        left: Float,
        top: Float,
        drawHeight: Float,
        maxBottom: Float,
        paint: Paint,
    ): Float {
        val aspect = logoBitmap.width.toFloat() / logoBitmap.height.toFloat().coerceAtLeast(1f)
        val drawWidth = drawHeight * aspect
        val rect = RectF(left, top, left + drawWidth, (top + drawHeight).coerceAtMost(maxBottom))
        canvas.drawBitmap(logoBitmap, null, rect, paint)
        return drawHeight
    }

    private fun drawTitleTag(
        canvas: Canvas,
        titleText: String,
        textLeft: Float,
        startY: Float,
        baselineY: Float,
        scale: Float,
        maxBottom: Float,
        paints: OverlayPaints,
    ): Float {
        val titleWidth = paints.title.measureText(titleText)
        val tagPaddingX = 22f * scale
        val tagPaddingY = 10f * scale
        val tagRect = RectF(
            textLeft - 4f,
            startY - 2f,
            textLeft + titleWidth + tagPaddingX,
            (startY + paints.title.fontSpacing + tagPaddingY).coerceAtMost(maxBottom),
        )
        canvas.drawRoundRect(tagRect, 10f * scale, 10f * scale, paints.tagBg)
        canvas.drawText(
            titleText,
            textLeft + tagPaddingX / 3f,
            (baselineY + tagPaddingY / 2f).coerceAtMost(maxBottom),
            paints.title,
        )
        return baselineY + paints.title.fontSpacing * 1.6f
    }

    private fun drawTimeBlock(
        canvas: Canvas,
        config: WatermarkConfig,
        metadata: CaptureMetadata,
        textLeft: Float,
        startBaselineY: Float,
        scale: Float,
        maxBottom: Float,
        paints: OverlayPaints,
    ): Float {
        val bigTimeStr = WatermarkFormatter.formatBigTime(metadata.capturedAt)
        val dayOfWeekStr = WatermarkFormatter.formatDayOfWeek(metadata.capturedAt)
        val dateStr = WatermarkFormatter.formatDate(metadata.capturedAt)

        val bigTimeY = startBaselineY - paints.bigTime.fontMetrics.ascent
        canvas.drawText(bigTimeStr, textLeft, bigTimeY.coerceAtMost(maxBottom), paints.bigTime)

        val dividerX = textLeft + paints.bigTime.measureText(bigTimeStr) + 14f * scale
        val dividerTop = bigTimeY + paints.bigTime.fontMetrics.ascent + 8f * scale
        val dividerBottom = (bigTimeY + 4f * scale).coerceAtMost(maxBottom)
        canvas.drawLine(dividerX, dividerTop, dividerX, dividerBottom, paints.divider)

        val dateX = dividerX + 16f * scale
        val dateY1 = dividerTop - paints.dateSub.fontMetrics.ascent
        val dateY2 = dateY1 + paints.dateSub.fontSpacing * 1.05f
        val weatherText = if (config.showWeather) metadata.weather?.text.orEmpty() else ""
        canvas.drawText(dateStr, dateX, dateY1.coerceAtMost(maxBottom), paints.dateSub)
        canvas.drawText("$dayOfWeekStr  $weatherText", dateX, dateY2.coerceAtMost(maxBottom), paints.dateSub)

        return maxOf(
            bigTimeY + paints.bigTime.fontMetrics.descent,
            dateY2 + paints.dateSub.fontMetrics.descent,
        ) + paints.line.fontSpacing
    }

    private fun createPaints(
        scale: Float,
        alphaFactor: Float,
        alphaInt: Int,
        config: WatermarkConfig,
    ): OverlayPaints {
        val shadowColor = Color.argb((220 * alphaFactor).roundToInt(), 0, 0, 0)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (36f * scale).coerceAtLeast(16f)
            typeface = boldTypeface
            alpha = alphaInt
        }
        val bigTime = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (72f * scale).coerceAtLeast(32f)
            typeface = boldTypeface
            setShadowLayer(5f, 2f, 2f, shadowColor)
            alpha = alphaInt
        }
        val dateSub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (24f * scale).coerceAtLeast(12f)
            typeface = boldTypeface
            setShadowLayer(4f, 1.5f, 1.5f, shadowColor)
            alpha = alphaInt
        }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (28f * scale).coerceAtLeast(14f)
            typeface = boldTypeface
            setShadowLayer(4.5f, 1.5f, 1.5f, shadowColor)
            alpha = alphaInt
        }
        val logo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            alpha = alphaInt
            config.logoColorOption.hexColor?.let { hex ->
                colorFilter = PorterDuffColorFilter(Color.parseColor(hex), PorterDuff.Mode.SRC_IN)
            }
        }
        val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TAG_BG_COLOR
            alpha = alphaInt
        }
        val divider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = DIVIDER_COLOR
            strokeWidth = 3.5f * scale
            alpha = (alphaInt * 0.7f).roundToInt()
        }
        return OverlayPaints(title, bigTime, dateSub, line, logo, tagBg, divider)
    }

    private fun decodeAndOrientMutable(source: File): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdge = 4096)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        val decoded = requireNotNull(BitmapFactory.decodeFile(source.absolutePath, decodeOptions)) {
            "无法解码照片"
        }
        val orientation = ExifInterface(source.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> preScale(1f, -1f)
            }
        }
        if (matrix.isIdentity) {
            return if (decoded.isMutable) decoded else decoded.copy(Bitmap.Config.ARGB_8888, true).also { decoded.recycle() }
        }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        decoded.recycle()
        return if (rotated.isMutable) rotated else rotated.copy(Bitmap.Config.ARGB_8888, true).also { rotated.recycle() }
    }

    private fun getOrDecodeLogo(config: WatermarkConfig): Bitmap? {
        val key = when (config.logoSource) {
            LogoSource.None -> return null
            LogoSource.Company -> "company"
            LogoSource.Custom -> {
                val path = config.logoPath ?: return null
                val file = File(path)
                if (!file.isFile) return null
                "custom:$path:${file.lastModified()}"
            }
        }
        synchronized(logoLock) {
            cachedLogoBitmap?.takeIf { !it.isRecycled && cachedLogoKey == key }?.let { return it }
            val fresh = decodeLogoUncached(config) ?: return null
            cachedLogoBitmap?.takeIf { it !== fresh && !it.isRecycled }?.recycle()
            cachedLogoKey = key
            cachedLogoBitmap = fresh
            return fresh
        }
    }

    private fun decodeLogoUncached(config: WatermarkConfig): Bitmap? = runCatching {
        when (config.logoSource) {
            LogoSource.None -> null
            LogoSource.Company -> context?.let {
                BitmapFactory.decodeResource(it.resources, R.drawable.ic_jinghu_logo)
            }
            LogoSource.Custom -> config.logoPath?.let { path ->
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = calculateSampleSize(bounds.outWidth, bounds.outHeight, maxLongEdge = 512)
                }
                BitmapFactory.decodeFile(path, decodeOptions)
            }
        }
    }.getOrNull()

    private fun calculateSampleSize(width: Int, height: Int, maxLongEdge: Int): Int {
        var sampleSize = 1
        var sampledWidth = width
        var sampledHeight = height
        while (sampledWidth / 2 >= maxLongEdge || sampledHeight / 2 >= maxLongEdge) {
            sampleSize *= 2
            sampledWidth /= 2
            sampledHeight /= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    internal fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisWidth = paint.measureText(ellipsis)
        val availableWidth = maxWidth - ellipsisWidth
        if (availableWidth <= 0f) return ellipsis
        val count = paint.breakText(text, true, availableWidth, null)
        return if (count in 1..text.length) text.substring(0, count) + ellipsis else ellipsis
    }

    private data class OverlayPaints(
        val title: Paint,
        val bigTime: Paint,
        val dateSub: Paint,
        val line: Paint,
        val logo: Paint,
        val tagBg: Paint,
        val divider: Paint,
    )

    companion object {
        private const val JPEG_QUALITY = 92
        private val TAG_BG_COLOR = Color.parseColor("#7A36D6")
        private val DIVIDER_COLOR = Color.rgb(255, 192, 24)
    }
}
