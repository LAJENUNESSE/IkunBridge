package com.ikunbridge.app.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val cameraId: String,
    val lastFullScanAt: Long,
    val knownHandleCount: Int
)
