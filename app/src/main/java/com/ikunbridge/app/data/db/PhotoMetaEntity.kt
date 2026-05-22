package com.ikunbridge.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "photo_meta",
    primaryKeys = ["filename", "size_bytes"],
    indices = [
        Index(value = ["in_camera_now"]),
        Index(value = ["last_synced_at"])
    ]
)
data class PhotoMetaEntity(
    val filename: String,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "current_handle") val currentHandle: Int?,
    @ColumnInfo(name = "exif_time_millis") val exifTimeMillis: Long?,
    @ColumnInfo(name = "cached_thumb_path") val cachedThumbPath: String?,
    @ColumnInfo(name = "downloaded_uri") val downloadedUri: String?,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_synced_at") val lastSyncedAt: Long,
    @ColumnInfo(name = "in_camera_now") val inCameraNow: Boolean
)
