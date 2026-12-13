package com.bvvr.icc.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** A video recording (1.0.4). Separate table from audio, added by [AppDatabase.MIGRATION_1_2]. */
@Entity(tableName = "videos")
data class VideoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val filePath: String,
    /** Wall-clock start (epoch ms). Never changed by rename. */
    val startTime: Long,
    /** Wall-clock end (epoch ms); null while recording. */
    val endTime: Long? = null,
    val durationMs: Long = 0,
    val fileSize: Long = 0,
    val note: String = "",
    /** False while the recording is in progress. */
    val completed: Boolean = false,
    /** Frame size, e.g. 1920×1080; 0 when unknown. */
    val width: Int = 0,
    val height: Int = 0,
    /** "back" or "front". */
    val camera: String = "back",
)
