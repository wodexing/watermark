package com.lx.simplewatermarkcamera.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.lx.simplewatermarkcamera.data.PrivatePhotoStore

class StoragePathNormalizerTest {
    @Test
    fun normalizesCustomRelativePathIntoPicturesOrDcim() {
        assertEquals(
            "Pictures/巡检照片/带水印",
            StoragePathNormalizer.normalizePublicRelativePath("巡检照片/带水印", WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH),
        )
        assertEquals(
            "DCIM/Camera/Originals",
            StoragePathNormalizer.normalizePublicRelativePath("\\dcim\\Camera\\..\\Camera\\Originals\\", WatermarkConfig.DEFAULT_ORIGINAL_PUBLIC_PATH),
        )
        assertEquals(
            WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH,
            StoragePathNormalizer.normalizePublicRelativePath("   / .. / ", WatermarkConfig.DEFAULT_WATERMARKED_PUBLIC_PATH),
        )
    }

    @Test
    fun formatsSafTreeDocumentIdReadably() {
        assertEquals("内部存储 / DCIM/Watermark", StoragePathNormalizer.formatTreeDocumentId("primary:DCIM/Watermark"))
        assertEquals("内部存储", StoragePathNormalizer.formatTreeDocumentId("primary:"))
        assertEquals("存储卷(1A2B-3C4D) / Backup/Raw", StoragePathNormalizer.formatTreeDocumentId("1A2B-3C4D:Backup/Raw"))
        assertNull(StoragePathNormalizer.formatTreeDocumentId("   "))
    }

    @Test
    fun resolvesOriginalFileNameFromWatermarkedVariants() {
        assertEquals("IMG_20261213_150000_123_ORIGINAL.jpg", PrivatePhotoStore.toOriginalName("IMG_20261213_150000_123_WM.jpg"))
        assertEquals("IMG_20261213_150000_123_ORIGINAL.jpg", PrivatePhotoStore.toOriginalName("IMG_20261213_150000_123_WM_1.jpg"))
        assertEquals("IMG_20261213_150000_123_ORIGINAL.jpg", PrivatePhotoStore.toOriginalName("IMG_20261213_150000_123_WM (1).jpg"))
        assertNull(PrivatePhotoStore.toOriginalName("IMG_20261213_150000_123_ORIGINAL.jpg"))
    }

    @Test
    fun detectsOriginalPhotoNamesAccurately() {
        org.junit.Assert.assertTrue(StoragePathNormalizer.isOriginalPhotoName("IMG_20261213_150000_123_ORIGINAL.jpg"))
        org.junit.Assert.assertTrue(StoragePathNormalizer.isOriginalPhotoName("IMG_20261213_150000_123_ORIGINAL (1).JPG"))
        org.junit.Assert.assertTrue(StoragePathNormalizer.isOriginalPhotoName("IMG_20261213_150000_123_ORIGINAL_2.jpeg"))
        org.junit.Assert.assertFalse(StoragePathNormalizer.isOriginalPhotoName("IMG_20261213_150000_123_WM.jpg"))
        org.junit.Assert.assertFalse(StoragePathNormalizer.isOriginalPhotoName("EDIT_1700000000_0.jpg"))
    }
}
