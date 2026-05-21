package com.ikunbridge.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [PhotoMetaEntity::class, SyncStateEntity::class],
    version = 1,
    exportSchema = true
)
abstract class IkunBridgeDatabase : RoomDatabase() {
    abstract fun photoMetaDao(): PhotoMetaDao

    companion object {
        @Volatile private var INSTANCE: IkunBridgeDatabase? = null

        fun get(context: Context): IkunBridgeDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                IkunBridgeDatabase::class.java,
                "ikunbridge.db"
            ).build().also { INSTANCE = it }
        }
    }
}
