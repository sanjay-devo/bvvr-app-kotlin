package com.bvvr.icc.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val filePath: String,
    /** Wall-clock start (epoch ms). Never changed by rename. */
    val startTime: Long,
    /** Wall-clock end (epoch ms); null while recording. */
    val endTime: Long? = null,
    /** Recorded audio length in ms (paused time excluded). */
    val durationMs: Long = 0,
    val fileSize: Long = 0,
    val note: String = "",
    /** False while the recording is in progress. */
    val completed: Boolean = false,
)
