package com.lx.simplewatermarkcamera.domain

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class ArrowPoint(val x: Float, val y: Float)

enum class ArrowSide { Left, Right, Top, Bottom }

enum class ArrowDirection { Left, Up, Right, Down }

data class ArrowLayout(
    val anchor: ArrowPoint,
    val elbow: ArrowPoint?,
    val tip: ArrowPoint,
    val side: ArrowSide,
    val headAngleRadians: Float,
)

data class ArrowTextBox(
    val centerX: Float,
    val centerY: Float,
    val halfWidth: Float,
    val halfHeight: Float,
    val rotationDegrees: Float = 0f,
)

object ArrowGeometry {

    fun layout(box: ArrowTextBox, tipX: Float, tipY: Float, gap: Float, lead: Float): ArrowLayout {
        val local = toLocal(box, tipX, tipY)
        val side = sideFacing(box, local)
        val anchorLocal = when (side) {
            ArrowSide.Right -> ArrowPoint(box.halfWidth + gap, 0f)
            ArrowSide.Left -> ArrowPoint(-box.halfWidth - gap, 0f)
            ArrowSide.Bottom -> ArrowPoint(0f, box.halfHeight + gap)
            ArrowSide.Top -> ArrowPoint(0f, -box.halfHeight - gap)
        }
        val elbowLocal = elbowFor(side, anchorLocal, local, lead)
        val anchor = toImage(box, anchorLocal)
        val elbow = elbowLocal?.let { toImage(box, it) }
        val from = elbow ?: anchor
        val angle = atan2(tipY - from.y, tipX - from.x)
        return ArrowLayout(anchor, elbow, ArrowPoint(tipX, tipY), side, angle)
    }

    fun tipForDirection(
        box: ArrowTextBox,
        tipX: Float,
        tipY: Float,
        direction: ArrowDirection,
        minLength: Float,
    ): ArrowPoint {
        val current = hypot(tipX - box.centerX, tipY - box.centerY)
        return when (direction) {
            ArrowDirection.Left -> ArrowPoint(box.centerX - max(current, box.halfWidth + minLength), box.centerY)
            ArrowDirection.Right -> ArrowPoint(box.centerX + max(current, box.halfWidth + minLength), box.centerY)
            ArrowDirection.Up -> ArrowPoint(box.centerX, box.centerY - max(current, box.halfHeight + minLength))
            ArrowDirection.Down -> ArrowPoint(box.centerX, box.centerY + max(current, box.halfHeight + minLength))
        }
    }

    fun rotateTipClockwise(box: ArrowTextBox, tipX: Float, tipY: Float, minLength: Float): ArrowPoint {
        val dx = tipX - box.centerX
        val dy = tipY - box.centerY
        val rotatedX = -dy
        val rotatedY = dx
        val length = hypot(rotatedX, rotatedY)
        if (length < 1e-3f) return ArrowPoint(box.centerX + box.halfWidth + minLength, box.centerY)
        val reach = if (abs(rotatedX) >= abs(rotatedY)) box.halfWidth + minLength else box.halfHeight + minLength
        val scale = max(1f, reach / max(abs(rotatedX), abs(rotatedY)))
        return ArrowPoint(box.centerX + rotatedX * scale, box.centerY + rotatedY * scale)
    }

    fun clampToImage(point: ArrowPoint, width: Float, height: Float, margin: Float): ArrowPoint = ArrowPoint(
        point.x.coerceIn(margin, max(margin, width - margin)),
        point.y.coerceIn(margin, max(margin, height - margin)),
    )

    internal fun sideFacing(box: ArrowTextBox, local: ArrowPoint): ArrowSide {
        val outsideX = abs(local.x) - box.halfWidth
        val outsideY = abs(local.y) - box.halfHeight
        return if (outsideX >= outsideY) {
            if (local.x >= 0f) ArrowSide.Right else ArrowSide.Left
        } else {
            if (local.y >= 0f) ArrowSide.Bottom else ArrowSide.Top
        }
    }

    private fun elbowFor(side: ArrowSide, anchor: ArrowPoint, tip: ArrowPoint, lead: Float): ArrowPoint? {
        val horizontal = side == ArrowSide.Left || side == ArrowSide.Right
        val along = if (horizontal) tip.x - anchor.x else tip.y - anchor.y
        val across = if (horizontal) tip.y - anchor.y else tip.x - anchor.x
        val sign = when (side) {
            ArrowSide.Right, ArrowSide.Bottom -> 1f
            ArrowSide.Left, ArrowSide.Top -> -1f
        }
        val forward = along * sign
        if (forward <= lead * 1.2f || abs(across) < lead * 0.35f) return null
        val step = sign * min(lead, forward * 0.5f)
        return if (horizontal) ArrowPoint(anchor.x + step, anchor.y) else ArrowPoint(anchor.x, anchor.y + step)
    }

    private fun toLocal(box: ArrowTextBox, x: Float, y: Float): ArrowPoint {
        val rad = Math.toRadians(-box.rotationDegrees.toDouble())
        val dx = x - box.centerX
        val dy = y - box.centerY
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return ArrowPoint(dx * c - dy * s, dx * s + dy * c)
    }

    private fun toImage(box: ArrowTextBox, p: ArrowPoint): ArrowPoint {
        val rad = Math.toRadians(box.rotationDegrees.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return ArrowPoint(box.centerX + p.x * c - p.y * s, box.centerY + p.x * s + p.y * c)
    }
}
