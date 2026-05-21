package com.ikunbridge.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PhotoMetaDao {
    @Query("SELECT * FROM photo_meta ORDER BY exif_time_millis DESC, first_seen_at DESC")
    fun observeAll(): Flow<List<PhotoMetaEntity>>

    @Query("SELECT * FROM photo_meta WHERE filename = :name AND size_bytes = :size LIMIT 1")
    suspend fun findByNameSize(name: String, size: Long): PhotoMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PhotoMetaEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<PhotoMetaEntity>)

    @Query("UPDATE photo_meta SET in_camera_now = 0")
    suspend fun markAllOffCamera()

    @Query("UPDATE photo_meta SET in_camera_now = 0 WHERE last_synced_at < :ts")
    suspend fun markOffCameraStaleAfter(ts: Long)

    @Query("UPDATE photo_meta SET cached_thumb_path = :path WHERE filename = :name AND size_bytes = :size")
    suspend fun updateThumbPath(name: String, size: Long, path: String)

    @Query("UPDATE photo_meta SET exif_time_millis = :ts WHERE filename = :name AND size_bytes = :size")
    suspend fun updateExifTime(name: String, size: Long, ts: Long)

    @Query("UPDATE photo_meta SET exif_time_millis = :ts WHERE filename = :name AND size_bytes = :size AND exif_time_millis IS NULL")
    suspend fun updateExifTimeIfNull(name: String, size: Long, ts: Long)

    @Query("UPDATE photo_meta SET downloaded_uri = :uri WHERE filename = :name AND size_bytes = :size")
    suspend fun updateDownloadedUri(name: String, size: Long, uri: String)
}
