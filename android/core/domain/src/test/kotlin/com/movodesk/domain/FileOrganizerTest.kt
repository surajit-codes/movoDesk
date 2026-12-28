package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileOrganizerTest {
    @Test
    fun categorize_sortsCommonExtensions() {
        assertEquals("Photos", FileOrganizer.categorize("IMG_001.HEIC"))
        assertEquals("Videos", FileOrganizer.categorize("clip.mkv"))
        assertEquals("APKs", FileOrganizer.categorize("app-debug.apk"))
        assertEquals("Docs", FileOrganizer.categorize("notes.md"))
        assertEquals("Audio", FileOrganizer.categorize("track.mp3"))
        assertEquals("Archives", FileOrganizer.categorize("bundle.zip"))
        assertEquals("Other", FileOrganizer.categorize("data.dat"))
    }

    @Test
    fun isSafeRelativePath_rejectsTraversalAndAbsolutePaths() {
        assertTrue(FileOrganizer.isSafeRelativePath(""))
        assertTrue(FileOrganizer.isSafeRelativePath("Videos/movie.mp4"))
        assertFalse(FileOrganizer.isSafeRelativePath("../etc/passwd"))
        assertFalse(FileOrganizer.isSafeRelativePath("a/../../secret"))
        assertFalse(FileOrganizer.isSafeRelativePath("/system/build.prop"))
        assertFalse(FileOrganizer.isSafeRelativePath("C:\\Windows\\win.ini"))
    }
}
