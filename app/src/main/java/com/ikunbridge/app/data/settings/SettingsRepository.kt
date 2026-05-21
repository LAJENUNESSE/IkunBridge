package com.ikunbridge.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "ikun_settings")

/**
 * 用户偏好仓库。
 *
 * 通过 Preferences DataStore 持久化设置项，提供 [settings] 响应式流和 [update] 写入入口。
 * 由 [com.ikunbridge.app.IkunBridgeApp] 持有单例，所有 ViewModel 经 `application` 注入。
 */
class SettingsRepository(context: Context) {

    private val store = context.applicationContext.dataStore

    val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            autoSyncThumbs = p[Keys.AUTO_SYNC_THUMBS] ?: AppSettings.DEFAULT.autoSyncThumbs,
            wifiOnlySync = p[Keys.WIFI_ONLY_SYNC] ?: AppSettings.DEFAULT.wifiOnlySync,
            autoDownloadOriginal = p[Keys.AUTO_DOWNLOAD_ORIGINAL] ?: AppSettings.DEFAULT.autoDownloadOriginal,
            keepAliveNotif = p[Keys.KEEP_ALIVE_NOTIF] ?: AppSettings.DEFAULT.keepAliveNotif,
            gridColumns = p[Keys.GRID_COLUMNS] ?: AppSettings.DEFAULT.gridColumns,
            downloadTreeUri = p[Keys.DOWNLOAD_TREE_URI],
            gpsTagging = p[Keys.GPS_TAGGING] ?: AppSettings.DEFAULT.gpsTagging
        )
    }

    suspend fun update(block: (MutablePreferences) -> Unit) {
        store.edit(block)
    }

    suspend fun setAutoSyncThumbs(value: Boolean) = update { it[Keys.AUTO_SYNC_THUMBS] = value }
    suspend fun setWifiOnlySync(value: Boolean) = update { it[Keys.WIFI_ONLY_SYNC] = value }
    suspend fun setAutoDownloadOriginal(value: Boolean) = update { it[Keys.AUTO_DOWNLOAD_ORIGINAL] = value }
    suspend fun setKeepAliveNotif(value: Boolean) = update { it[Keys.KEEP_ALIVE_NOTIF] = value }
    suspend fun setGridColumns(value: Int) = update { it[Keys.GRID_COLUMNS] = value }
    suspend fun setDownloadTreeUri(uri: String?) = update {
        if (uri == null) it.remove(Keys.DOWNLOAD_TREE_URI) else it[Keys.DOWNLOAD_TREE_URI] = uri
    }
    suspend fun setGpsTagging(value: Boolean) = update { it[Keys.GPS_TAGGING] = value }

    companion object Keys {
        val AUTO_SYNC_THUMBS = booleanPreferencesKey("auto_sync_thumbs")
        val WIFI_ONLY_SYNC = booleanPreferencesKey("wifi_only_sync")
        val AUTO_DOWNLOAD_ORIGINAL = booleanPreferencesKey("auto_dl_original")
        val KEEP_ALIVE_NOTIF = booleanPreferencesKey("keep_alive_notif")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val DOWNLOAD_TREE_URI = stringPreferencesKey("download_tree_uri")
        val GPS_TAGGING = booleanPreferencesKey("gps_tagging")
    }
}

data class AppSettings(
    val autoSyncThumbs: Boolean,
    val wifiOnlySync: Boolean,
    val autoDownloadOriginal: Boolean,
    val keepAliveNotif: Boolean,
    val gridColumns: Int,
    val downloadTreeUri: String?,
    val gpsTagging: Boolean
) {
    companion object {
        val DEFAULT = AppSettings(
            autoSyncThumbs = true,
            wifiOnlySync = true,
            autoDownloadOriginal = false,
            keepAliveNotif = true,
            gridColumns = 3,
            downloadTreeUri = null,
            gpsTagging = false
        )
    }
}
