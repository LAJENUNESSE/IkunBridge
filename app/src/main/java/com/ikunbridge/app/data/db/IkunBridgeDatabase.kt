package com.ikunbridge.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PhotoMetaEntity::class, SyncStateEntity::class],
    version = 2,
    exportSchema = true
)
abstract class IkunBridgeDatabase : RoomDatabase() {
    abstract fun photoMetaDao(): PhotoMetaDao

    companion object {
        @Volatile private var INSTANCE: IkunBridgeDatabase? = null

        // v1 → v2: 给 photo_meta 加 in_camera_now / last_synced_at 索引，对账期扫表从 O(N) 降到 O(log N)
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photo_meta_in_camera_now` ON `photo_meta` (`in_camera_now`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_photo_meta_last_synced_at` ON `photo_meta` (`last_synced_at`)")
            }
        }

        fun get(context: Context): IkunBridgeDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                IkunBridgeDatabase::class.java,
                "ikunbridge.db"
            )
                .addMigrations(MIGRATION_1_2)
                .build()
                .also { INSTANCE = it }
        }
    }
}
