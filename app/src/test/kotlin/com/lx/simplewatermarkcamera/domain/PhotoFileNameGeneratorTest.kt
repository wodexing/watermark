package com.lx.simplewatermarkcamera.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PhotoFileNameGeneratorTest {
    @Test
    fun generatesSafeJpegFileName() {
        val name = PhotoFileNameGenerator.generate(Instant.parse("2026-06-13T01:03:07.123Z"), "wm")

        assertTrue(name.startsWith("IMG_"))
        assertTrue(name.endsWith("_WM.jpg"))
        assertFalse(name.contains(" "))
    }

    @Test
    fun editedPhotoKeepsSourceImgName() {
        val t = Instant.parse("2026-06-13T01:03:07.123Z")
        assertEquals("IMG_20261213_150000_123_WM.jpg", PhotoFileNameGenerator.editedName("IMG_20261213_150000_123_WM.jpg", t))
        assertEquals("IMG_20261213_150000_123_WM_1.jpg", PhotoFileNameGenerator.editedName("IMG_20261213_150000_123_WM_1.jpg", t))
        assertEquals("IMG_20261213_150000_123_WM.jpg", PhotoFileNameGenerator.editedName("IMG_20261213_150000_123_WM.JPEG", t))
    }

    @Test
    fun editedOriginalBecomesWatermarkedName() {
        val t = Instant.parse("2026-06-13T01:03:07.123Z")
        assertEquals("IMG_20261213_150000_123_WM.jpg", PhotoFileNameGenerator.editedName("IMG_20261213_150000_123_ORIGINAL.jpg", t))
        assertEquals("IMG_20261213_150000_123_WM (1).jpg", PhotoFileNameGenerator.editedName("IMG_20261213_150000_123_ORIGINAL (1).jpg", t))
    }

    @Test
    fun nonImgSourceGetsGeneratedImgName() {
        val t = Instant.parse("2026-06-13T01:03:07.123Z")
        listOf(null, "", "PXL_20261213_150000.jpg", "EDIT_1700000000_0.jpg", "IMG_x.png").forEach { source ->
            val name = PhotoFileNameGenerator.editedName(source, t)
            assertTrue(name, name.startsWith("IMG_") && name.endsWith("_WM.jpg"))
        }
    }

    @Test
    fun sanitizesUnsafeSuffix() {
        assertEquals("ORIGINAL_1", PhotoFileNameGenerator.sanitize(" original 1!"))
    }
}
