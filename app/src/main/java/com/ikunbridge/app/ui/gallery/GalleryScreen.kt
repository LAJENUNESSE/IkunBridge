package com.ikunbridge.app.ui.gallery

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    onPhotoClick: (Int) -> Unit = {},
    onSettingsClick: () -> Unit = {},
    onDisconnected: () -> Unit = {},
    viewModel: GalleryViewModel = viewModel()
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(ui.transientMessage) {
        val msg = ui.transientMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeTransientMessage()
    }

    BackHandler(enabled = ui.selectionMode) { viewModel.exitSelection() }

    Scaffold(
        topBar = {
            if (ui.selectionMode) {
                SelectionTopBar(
                    count = ui.selectedHandles.size,
                    onExit = { viewModel.exitSelection() },
                    onSelectAll = { viewModel.selectAll() },
                    onDownload = { viewModel.downloadSelected() }
                )
            } else {
                TopAppBar(
                    title = {
                        Column {
                            Text("相册", style = MaterialTheme.typography.titleLarge)
                            if (ui.storageText.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Filled.SdStorage,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = " ${ui.storageText}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { viewModel.loadGallery() }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                        }
                        IconButton(onClick = onSettingsClick) {
                            Icon(Icons.Filled.Settings, contentDescription = "设置")
                        }
                        TextButton(onClick = {
                            viewModel.disconnect()
                            onDisconnected()
                        }) {
                            Text("断开")
                        }
                    }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                ui.isLoading && ui.photos.isEmpty() -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = ui.progressText.ifEmpty { "正在加载相册..." },
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                ui.errorMessage != null -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Filled.CloudOff,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = ui.errorMessage ?: "",
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(16.dp))
                        TextButton(onClick = { viewModel.loadGallery() }) {
                            Text("重试")
                        }
                    }
                }

                ui.photos.isEmpty() && !ui.isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            Icons.Filled.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))
                        Text("相机中没有照片", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                else -> {
                    val orientation = LocalConfiguration.current.orientation
                    val effectiveColumns = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        ui.columnCount + 2
                    } else {
                        ui.columnCount
                    }
                    Column(modifier = Modifier.fillMaxSize()) {
                        // 下载进度优先显示（更前台），否则显示对账进度
                        val activeText = ui.downloadingText.ifEmpty { ui.progressText }
                        val activeFraction = ui.downloadingFraction ?: ui.progressFraction
                        if (activeText.isNotEmpty() || activeFraction != null) {
                            ProgressBanner(text = activeText, fraction = activeFraction)
                        }
                        PhotoGrid(
                            photos = ui.photos,
                            isLoading = ui.isLoading,
                            columnCount = effectiveColumns,
                            selectionMode = ui.selectionMode,
                            selectedHandles = ui.selectedHandles,
                            onPhotoClick = { handle ->
                                if (ui.selectionMode) viewModel.toggleSelection(handle)
                                else onPhotoClick(handle)
                            },
                            onPhotoLongClick = { handle ->
                                if (!ui.selectionMode) viewModel.enterSelection(handle)
                            },
                            onZoomIn = { viewModel.setColumnCount(ui.columnCount - 2) },
                            onZoomOut = { viewModel.setColumnCount(ui.columnCount + 2) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressBanner(text: String, fraction: Float?) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        if (text.isNotEmpty()) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun PhotoGrid(
    photos: List<PhotoItem>,
    isLoading: Boolean,
    columnCount: Int,
    selectionMode: Boolean,
    selectedHandles: Set<Int>,
    onPhotoClick: (Int) -> Unit,
    onPhotoLongClick: (Int) -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Initial pass 父节点必然先收到事件，子节点 combinedClickable 截不走多指手势
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var baseDistance = 0f
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            val a = pressed[0].position
                            val b = pressed[1].position
                            val dx = a.x - b.x
                            val dy = a.y - b.y
                            val dist = sqrt(dx * dx + dy * dy)
                            if (baseDistance == 0f) {
                                baseDistance = dist
                            } else if (dist > 0f) {
                                val ratio = dist / baseDistance
                                when {
                                    ratio > 1.3f -> {
                                        onZoomIn()
                                        baseDistance = dist
                                    }
                                    ratio < 0.77f -> {
                                        onZoomOut()
                                        baseDistance = dist
                                    }
                                }
                            }
                        } else {
                            baseDistance = 0f
                        }
                    }
                }
            }
    ) {
        // 按日期分组（photos 已由 DAO 按 exif_time DESC, first_seen_at DESC 排序）
        val grouped = remember(photos) { groupByDate(photos) }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnCount),
            contentPadding = PaddingValues(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            grouped.forEach { (label, group) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "header-$label") {
                    DateHeader(label)
                }
                items(group, key = { it.handle }) { photo ->
                    PhotoThumbnail(
                        photo = photo,
                        selected = photo.handle in selectedHandles,
                        selectionMode = selectionMode,
                        onClick = { onPhotoClick(photo.handle) },
                        onLongClick = { onPhotoLongClick(photo.handle) }
                    )
                }
            }
        }
    }
}

/**
 * 按 (exifTimeMillis ?: firstSeenAt) 的日期归组，返回 LinkedHashMap 保持原顺序。
 * 今天/昨天用文字，其它日期同 SnapBridge 用 "MM/dd"，跨年用 "yyyy/MM/dd"。
 */
private fun groupByDate(photos: List<PhotoItem>): Map<String, List<PhotoItem>> {
    if (photos.isEmpty()) return emptyMap()
    val now = Calendar.getInstance()
    val today = now.cloneAsDay()
    val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }.cloneAsDay()
    val mmdd = SimpleDateFormat("MM/dd", Locale.getDefault())
    val ymd = SimpleDateFormat("yyyy/MM/dd", Locale.getDefault())
    val cal = Calendar.getInstance()
    return photos.groupBy { p ->
        val ts = p.exifTimeMillis ?: p.firstSeenAt
        if (ts <= 0) {
            "未知日期"
        } else {
            cal.timeInMillis = ts
            val day = cal.cloneAsDay()
            when (day) {
                today -> "今天"
                yesterday -> "昨天"
                else -> if (cal.get(Calendar.YEAR) == now.get(Calendar.YEAR)) mmdd.format(Date(ts))
                else ymd.format(Date(ts))
            }
        }
    }
}

private fun Calendar.cloneAsDay(): Long = (clone() as Calendar).apply {
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

@Composable
private fun DateHeader(label: String) {
    Text(
        text = label,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoThumbnail(
    photo: PhotoItem,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        if (photo.thumbnail != null) {
            Image(
                bitmap = photo.thumbnail,
                contentDescription = photo.info.filename,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp
                )
                Text(
                    text = photo.info.filename,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }

        if (selectionMode && selected) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            )
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionTopBar(
    count: Int,
    onExit: () -> Unit,
    onSelectAll: () -> Unit,
    onDownload: () -> Unit
) {
    TopAppBar(
        title = { Text("已选 $count 张") },
        navigationIcon = {
            IconButton(onClick = onExit) {
                Icon(Icons.Filled.Close, contentDescription = "退出多选")
            }
        },
        actions = {
            IconButton(onClick = onSelectAll) {
                Icon(Icons.Filled.SelectAll, contentDescription = "全选")
            }
            IconButton(onClick = onDownload) {
                Icon(Icons.Filled.Download, contentDescription = "下载")
            }
        }
    )
}
