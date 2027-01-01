package com.andrerinas.openheadunit.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JunkRulesTest {

    @Test
    fun `apk and temp files are classified regardless of case`() {
        assertEquals(JunkCategory.APK, JunkRules.categoryForFile("update.APK"))
        assertEquals(JunkCategory.TEMP, JunkRules.categoryForFile("car.log"))
        assertEquals(JunkCategory.TEMP, JunkRules.categoryForFile("a.TMP"))
        assertEquals(JunkCategory.TEMP, JunkRules.categoryForFile("crash.dmp"))
        assertNull(JunkRules.categoryForFile("photo.jpg"))
        assertNull(JunkRules.categoryForFile("notes.txt"))
    }

    @Test
    fun `thumbnail directories and skipped paths are recognised`() {
        assertTrue(JunkRules.isThumbnailDir(".thumbnails"))
        assertTrue(JunkRules.isThumbnailDir(".Thumbnails"))
        assertFalse(JunkRules.isThumbnailDir("thumbnails"))
        assertTrue(JunkRules.isSkippedDirPath("Android/obb"))
        assertTrue(JunkRules.isSkippedDirPath("Android/obb/com.example"))
        assertTrue(JunkRules.isSkippedDirPath("lost.dir"))
        assertFalse(JunkRules.isSkippedDirPath("Android"))
        assertFalse(JunkRules.isSkippedDirPath("Android/data"))
    }

    @Test
    fun `default selection keeps only the safe categories checked`() {
        assertTrue(JunkCategory.TEMP.defaultSelected)
        assertTrue(JunkCategory.APK.defaultSelected)
        assertTrue(JunkCategory.EMPTY_DIR.defaultSelected)
        assertFalse(JunkCategory.THUMBNAILS.defaultSelected)
        assertFalse(JunkCategory.APP_CACHE.defaultSelected)
    }
}
