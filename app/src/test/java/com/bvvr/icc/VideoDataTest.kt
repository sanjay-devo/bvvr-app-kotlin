package com.bvvr.icc

import com.bvvr.icc.data.AppDatabase
import com.bvvr.icc.util.FileNames
import com.bvvr.icc.util.Format
import com.bvvr.icc.video.VideoQuality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class VideoDataTest {

    /** The hand-written migration must create exactly the table Room expects in schema v2. */
    @Test fun migrationSqlMatchesExportedSchema() {
        val f = File("schemas/com.bvvr.icc.data.AppDatabase/2.json")
        assertTrue("Room schema v2 not exported: ${f.absolutePath}", f.exists())
        val db = JSONObject(f.readText()).getJSONObject("database")
        assertEquals(2, db.getInt("version"))
        val entities = db.getJSONArray("entities")
        var videosSql: String? = null
        var recordingsSql: String? = null
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            val sql = e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName"))
            if (e.getString("tableName") == "videos") videosSql = sql
            if (e.getString("tableName") == "recordings") recordingsSql = sql
        }
        assertEquals(AppDatabase.CREATE_VIDEOS_SQL, videosSql)
        // The audio table is unchanged from v1, so the migration does not need to touch it.
        val v1 = JSONObject(File("schemas/com.bvvr.icc.data.AppDatabase/1.json").readText())
            .getJSONObject("database").getJSONArray("entities").getJSONObject(0)
        assertEquals(v1.getString("createSql").replace("\${TABLE_NAME}", "recordings"), recordingsSql)
    }

    @Test fun videoFileNames() {
        val dir = kotlin.io.path.createTempDirectory("bvvr").toFile()
        try {
            val f = FileNames.uniqueFile(dir, 0L, FileNames.VIDEO_EXTENSION)
            assertTrue(f.name.endsWith(".mp4"))
            f.writeText("x")
            val g = FileNames.uniqueFile(dir, 0L, FileNames.VIDEO_EXTENSION)
            assertTrue(g.name.endsWith(" (1).mp4"))
        } finally {
            dir.deleteRecursively()
        }
        assertEquals("Trip", FileNames.sanitize("Trip.mp4", FileNames.VIDEO_EXTENSION))
        assertEquals("a_b", FileNames.sanitize("a/b", FileNames.VIDEO_EXTENSION))
        assertEquals("clip", FileNames.displayName("clip.mp4"))
        assertEquals("note", FileNames.displayName("note.m4a"))
    }

    @Test fun resolutionLabel() {
        assertEquals("1920 × 1080 (FHD)", Format.resolution(1920, 1080))
        assertEquals("720 × 1280 (HD)", Format.resolution(720, 1280))
        assertEquals("640 × 480 (SD)", Format.resolution(640, 480))
        assertEquals("—", Format.resolution(0, 0))
    }

    @Test fun qualityParse() {
        assertEquals(VideoQuality.HD, VideoQuality.parse("HD"))
        assertEquals(VideoQuality.FHD, VideoQuality.parse(null))
        assertEquals(VideoQuality.FHD, VideoQuality.parse("bogus"))
    }
}
