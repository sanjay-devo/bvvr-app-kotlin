package com.bvvr.icc.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * v1 (1.0.0–1.0.3): recordings (audio).
 * v2 (1.0.4): + videos. Added by an explicit migration; no destructive fallback, so audio data is kept.
 */
@Database(entities = [RecordingEntity::class, VideoEntity::class], version = 2, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun recordingDao(): RecordingDao
    abstract fun videoDao(): VideoDao

    companion object {
        /** Must match the `createSql` Room exports in schemas/…/2.json (checked by a unit test). */
        const val CREATE_VIDEOS_SQL =
            "CREATE TABLE IF NOT EXISTS `videos` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`fileName` TEXT NOT NULL, `filePath` TEXT NOT NULL, `startTime` INTEGER NOT NULL, " +
                "`endTime` INTEGER, `durationMs` INTEGER NOT NULL, `fileSize` INTEGER NOT NULL, " +
                "`note` TEXT NOT NULL, `completed` INTEGER NOT NULL, `width` INTEGER NOT NULL, " +
                "`height` INTEGER NOT NULL, `camera` TEXT NOT NULL)"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_VIDEOS_SQL)
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "bvvr.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
