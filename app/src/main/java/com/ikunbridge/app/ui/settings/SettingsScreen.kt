package com.ikunbridge.app.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * 设置页。
 *
 * 三段卡片：同步 / 显示 / 服务。下载目录通过 SAF [ActivityResultContracts.OpenDocumentTree]
 * 选择，并 takePersistableUriPermission 持久化授权，重启后仍可读写。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val shutterStatus by viewModel.shutterStatus.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val pickTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }
            viewModel.setDownloadTreeUri(uri.toString())
        }
    }

    val locationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.setGpsTagging(granted)
    }
    val onGpsTaggingChange: (Boolean) -> Unit = { wantOn ->
        if (!wantOn) {
            viewModel.setGpsTagging(false)
        } else {
            val hasPerm = ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            if (hasPerm) {
                viewModel.setGpsTagging(true)
            } else {
                locationPermLauncher.launch(arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ))
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            SyncSection(
                autoSyncThumbs = settings.autoSyncThumbs,
                wifiOnlySync = settings.wifiOnlySync,
                autoDownloadOriginal = settings.autoDownloadOriginal,
                onAutoSyncChange = viewModel::setAutoSyncThumbs,
                onWifiOnlyChange = viewModel::setWifiOnlySync,
                onAutoDownloadChange = viewModel::setAutoDownloadOriginal
            )

            DisplaySection(
                gridColumns = settings.gridColumns,
                onGridColumnsChange = viewModel::setGridColumns
            )

            LocationSection(
                gpsTagging = settings.gpsTagging,
                onGpsTaggingChange = onGpsTaggingChange
            )

            ServiceSection(
                keepAliveNotif = settings.keepAliveNotif,
                downloadTreeUri = settings.downloadTreeUri,
                onKeepAliveChange = viewModel::setKeepAliveNotif,
                onPickTree = { pickTreeLauncher.launch(null) },
                onClearTree = { viewModel.setDownloadTreeUri(null) }
            )

            ShutterCountSection(
                status = shutterStatus,
                onQuery = viewModel::queryShutterCount,
                onClear = viewModel::clearShutterResult
            )

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            content()
        }
    }
}

@Composable
private fun SyncSection(
    autoSyncThumbs: Boolean,
    wifiOnlySync: Boolean,
    autoDownloadOriginal: Boolean,
    onAutoSyncChange: (Boolean) -> Unit,
    onWifiOnlyChange: (Boolean) -> Unit,
    onAutoDownloadChange: (Boolean) -> Unit
) {
    SectionCard(title = "同步") {
        SwitchRow(
            title = "自动同步缩略图",
            subtitle = "连接相机后自动拉取所有缩略图",
            checked = autoSyncThumbs,
            onCheckedChange = onAutoSyncChange
        )
        SwitchRow(
            title = "仅 WiFi 时同步",
            subtitle = "移动数据网络下不自动同步",
            checked = wifiOnlySync,
            onCheckedChange = onWifiOnlyChange,
            enabled = autoSyncThumbs
        )
        SwitchRow(
            title = "自动下载原图",
            subtitle = "缩略图同步完成后自动下载完整图片",
            checked = autoDownloadOriginal,
            onCheckedChange = onAutoDownloadChange
        )
    }
}

@Composable
private fun DisplaySection(
    gridColumns: Int,
    onGridColumnsChange: (Int) -> Unit
) {
    SectionCard(title = "显示") {
        Text(
            text = "网格列数",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = "相册网格每行显示多少张",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val options = listOf(3, 5, 7)
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, count ->
                SegmentedButton(
                    selected = gridColumns == count,
                    onClick = { onGridColumnsChange(count) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size)
                ) {
                    Text("$count 列")
                }
            }
        }
    }
}

@Composable
private fun LocationSection(
    gpsTagging: Boolean,
    onGpsTaggingChange: (Boolean) -> Unit
) {
    SectionCard(title = "位置") {
        SwitchRow(
            title = "下载时添加 GPS",
            subtitle = "用手机当前定位写入下载照片的 EXIF。已有 GPS 的不会覆盖。\n打开时会请求定位权限。",
            checked = gpsTagging,
            onCheckedChange = onGpsTaggingChange
        )
    }
}

@Composable
private fun ServiceSection(
    keepAliveNotif: Boolean,
    downloadTreeUri: String?,
    onKeepAliveChange: (Boolean) -> Unit,
    onPickTree: () -> Unit,
    onClearTree: () -> Unit
) {
    SectionCard(title = "服务") {
        SwitchRow(
            title = "通知栏保活",
            subtitle = "前台服务通知，避免系统回收 PTP 会话",
            checked = keepAliveNotif,
            onCheckedChange = onKeepAliveChange
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surface,
            onClick = onPickTree
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = "下载目录",
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = downloadTreeUri?.let { prettyUri(it) } ?: "使用相册默认目录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (downloadTreeUri != null) {
                    androidx.compose.material3.TextButton(onClick = onClearTree) {
                        Text("清除自定义目录")
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = if (enabled) 1f else 0.4f
                )
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

private fun prettyUri(raw: String): String = runCatching {
    val uri = Uri.parse(raw)
    val last = uri.lastPathSegment ?: return@runCatching raw
    val decoded = Uri.decode(last)
    val tail = decoded.substringAfterLast(':', decoded)
    if (tail.isBlank()) decoded else tail
}.getOrDefault(raw)

@Composable
private fun ShutterCountSection(
    status: ShutterQueryStatus,
    onQuery: () -> Unit,
    onClear: () -> Unit
) {
    SectionCard(title = "相机工具") {
        Text(
            text = "查询总快门数",
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = "从相机下载最新一张 JPEG 的头部 ~256 KB，解析 MakerNote 中的快门计数。" +
                "只读操作，不会修改相机上的照片。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when (val s = status) {
            is ShutterQueryStatus.Idle -> {
                Button(onClick = onQuery, modifier = Modifier.fillMaxWidth()) {
                    Text("查询快门数")
                }
            }
            is ShutterQueryStatus.Loading -> {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CircularProgressIndicator(strokeWidth = 3.dp, modifier = Modifier.height(20.dp))
                    Text("查询中...", style = MaterialTheme.typography.bodyMedium)
                }
            }
            is ShutterQueryStatus.Success -> {
                val r = s.result
                Text(
                    text = "总快门数：${r.total}",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "样本：${r.filename}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = onClear, modifier = Modifier.fillMaxWidth()) {
                    Text("关闭")
                }
            }
            is ShutterQueryStatus.Error -> {
                Text(
                    text = "查询失败：${s.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Button(onClick = onQuery, modifier = Modifier.fillMaxWidth()) {
                    Text("重试")
                }
            }
        }
    }
}
