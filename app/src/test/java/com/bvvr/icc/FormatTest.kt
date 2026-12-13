package com.bvvr.icc

import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Calendar

class FormatTest {

    private fun time(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long =
        Calendar.getInstance().apply { set(y, mo - 1, d, h, mi, s); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test fun fileNameMatchesRequiredPattern() {
        assertEquals("13-12-2026_05.16.59-PM", FileNames.baseName(time(2026, 12, 13, 17, 16, 59)))
        assertEquals("01-01-2027_12.05.09-AM", FileNames.baseName(time(2027, 1, 1, 0, 5, 9)))
    }

    @Test fun uniqueFileNeverOverwrites() {
        val dir = Files.createTempDirectory("bvvr").toFile()
        val t = time(2026, 12, 13, 17, 16, 59)
        val first = FileNames.uniqueFile(dir, t)
        assertEquals("13-12-2026_05.16.59-PM.m4a", first.name)
        first.writeText("x")
        val second = FileNames.uniqueFile(dir, t)
        assertTrue(second.name != first.name && !second.exists())
        dir.deleteRecursively()
    }

    @Test fun sanitizeNames() {
        assertEquals("Meeting notes", FileNames.sanitize("  Meeting notes.m4a "))
        assertEquals("a_b_c", FileNames.sanitize("a/b:c"))
        assertNull(FileNames.sanitize("   "))
        assertNull(FileNames.sanitize(".m4a"))
    }

    @Test fun readableDurations() {
        assertEquals("45 seconds", Format.readableDuration(45_000))
        assertEquals("12 minutes 35 seconds", Format.readableDuration((12 * 60 + 35) * 1000L))
        assertEquals("2 hours 15 minutes 20 seconds", Format.readableDuration((2 * 3600 + 15 * 60 + 20) * 1000L))
        assertEquals("1 hour 1 second", Format.readableDuration(3_601_000))
        assertEquals("0 seconds", Format.readableDuration(400))
    }

    @Test fun timersAndClocks() {
        assertEquals("00:00:00", Format.timer(0))
        assertEquals("01:02:03", Format.timer(3_723_000))
        assertEquals("12:35", Format.clock(755_000))
        assertEquals("1:02:03", Format.clock(3_723_000))
    }

    @Test fun dateAndTime() {
        val start = time(2026, 12, 13, 17, 16, 59)
        assertEquals("13 December 2026", Format.date(start))
        assertEquals("05:16:59 PM", Format.time(start))
        assertEquals("05:29:34 PM", Format.endTime(start, time(2026, 12, 13, 17, 29, 34)))
        assertEquals("14 December 2026, 12:10:00 AM", Format.endTime(start, time(2026, 12, 14, 0, 10, 0)))
    }

    @Test fun fileSizes() {
        assertEquals("512 B", Format.fileSize(512))
        assertEquals("1.5 KB", Format.fileSize(1536))
        assertEquals("2.0 MB", Format.fileSize(2L * 1024 * 1024))
    }
}
