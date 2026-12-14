package com.lx.simplewatermarkcamera.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrowGeometryTest {
    private val box = ArrowTextBox(centerX = 500f, centerY = 500f, halfWidth = 100f, halfHeight = 30f)

    @Test
    fun anchorFacesTipInAllFourDirections() {
        assertEquals(ArrowSide.Right, ArrowGeometry.layout(box, 800f, 510f, 5f, 40f).side)
        assertEquals(ArrowSide.Left, ArrowGeometry.layout(box, 200f, 490f, 5f, 40f).side)
        assertEquals(ArrowSide.Top, ArrowGeometry.layout(box, 520f, 300f, 5f, 40f).side)
        assertEquals(ArrowSide.Bottom, ArrowGeometry.layout(box, 480f, 700f, 5f, 40f).side)
    }

    @Test
    fun anchorSitsOnFacingEdge() {
        val up = ArrowGeometry.layout(box, 500f, 200f, 5f, 40f)
        assertEquals(500f, up.anchor.x, 0.01f)
        assertEquals(465f, up.anchor.y, 0.01f)
        val right = ArrowGeometry.layout(box, 900f, 500f, 5f, 40f)
        assertEquals(605f, right.anchor.x, 0.01f)
        assertEquals(500f, right.anchor.y, 0.01f)
    }

    @Test
    fun straightArrowHasNoElbowAndDiagonalHasOne() {
        assertNull(ArrowGeometry.layout(box, 900f, 500f, 5f, 40f).elbow)
        val diagonal = ArrowGeometry.layout(box, 900f, 700f, 5f, 40f)
        val elbow = requireNotNull(diagonal.elbow)
        assertEquals(diagonal.anchor.y, elbow.y, 0.01f)
        assertTrue(elbow.x > diagonal.anchor.x)
    }

    @Test
    fun rotatedTextAnchorsInLocalFrame() {
        val rotated = box.copy(rotationDegrees = 90f)
        val layout = ArrowGeometry.layout(rotated, 500f, 900f, 5f, 40f)
        assertEquals(ArrowSide.Right, layout.side)
        assertEquals(500f, layout.anchor.x, 0.01f)
        assertEquals(605f, layout.anchor.y, 0.01f)
    }

    @Test
    fun directionButtonsKeepLengthAndClearTheText() {
        val up = ArrowGeometry.tipForDirection(box, 800f, 500f, ArrowDirection.Up, 50f)
        assertEquals(500f, up.x, 0.01f)
        assertEquals(200f, up.y, 0.01f)
        val leftShort = ArrowGeometry.tipForDirection(box, 510f, 500f, ArrowDirection.Left, 50f)
        assertEquals(350f, leftShort.x, 0.01f)
    }

    @Test
    fun cycleRotatesClockwiseThroughFourSides() {
        var tip = ArrowPoint(800f, 500f)
        val sides = mutableListOf<ArrowSide>()
        repeat(4) {
            tip = ArrowGeometry.rotateTipClockwise(box, tip.x, tip.y, 50f)
            sides += ArrowGeometry.layout(box, tip.x, tip.y, 5f, 40f).side
        }
        assertEquals(listOf(ArrowSide.Bottom, ArrowSide.Left, ArrowSide.Top, ArrowSide.Right), sides)
    }

    @Test
    fun clampKeepsTipInsideImage() {
        val p = ArrowGeometry.clampToImage(ArrowPoint(-20f, 5000f), 1000f, 800f, 10f)
        assertEquals(10f, p.x, 0.01f)
        assertEquals(790f, p.y, 0.01f)
    }
}
