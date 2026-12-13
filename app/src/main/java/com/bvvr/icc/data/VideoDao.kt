package com.bvvr.icc.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface VideoDao {
    @Query("SELECT * FROM videos WHERE completed = 1 ORDER BY startTime DESC, id DESC")
    fun observeCompleted(): Flow<List<VideoEntity>>

    @Query("SELECT * FROM videos WHERE id = :id")
    fun observe(id: Long): Flow<VideoEntity?>

    @Query("SELECT * FROM videos WHERE id = :id")
    suspend fun get(id: Long): VideoEntity?

    @Query("SELECT * FROM videos WHERE completed = 0 AND startTime < :before")
    suspend fun incompleteBefore(before: Long): List<VideoEntity>

    @Query("SELECT * FROM videos WHERE completed = 1")
    suspend fun allCompleted(): List<VideoEntity>

    @Insert
    suspend fun insert(entity: VideoEntity): Long

    @Update
    suspend fun update(entity: VideoEntity)

    @Query("UPDATE videos SET note = :note WHERE id = :id")
    suspend fun updateNote(id: Long, note: String)

    @Query("DELETE FROM videos WHERE id = :id")
    suspend fun delete(id: Long)
}
