package com.ikunbridge.app.ui.gallery

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ikunbridge.app.navigation.LocalNavAnimatedContentScope
import com.ikunbridge.app.navigation.LocalSharedTransitionScope
import com.ikunbridge.app.ui.theme.Motion
import kotlinx.coroutines.delay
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
    // 首次加载 staggered 动画状态:rememberSaveable 保住进程重建后不重做
    var hasAnimatedFirstLoad by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(ui.photos.isNotEmpty()) {
        if (ui.photos.isNotEmpty() && !hasAnimatedFirstLoad) {
            // 前 16 张 × 60ms = 960ms 触发期 + standard(300ms) 收尾,留点冗余
            delay(1500L)
            hasAnimatedFirstLoad = true
        }
    }

    LaunchedEffect(ui.transientMessage) {
        val msg = ui.transientMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeTransientMessage()
    }

    BackHandler(enabled = ui.selectionMode) { viewModel.exitSelection() }

    // 多选下载二次确认 Dialog,避免误点
    var showDownloadConfirm by remember { mutableStateOf(false) }
    if (showDownloadConfirm) {
        AlertDialog(
            onDismissRequest = { showDownloadConfirm = false },
            title = { Text("确认下载") },
            text = { Text("将下载已选 ${ui.selectedHandles.size} 张照片到相册,大文件可能耗时较长。") },
            confirmButton = {
                TextButton(onClick = {
                    showDownloadConfirm = false
                    viewModel.downloadSelected()
                }) { Text("下载") }
            },
            dismissButton = {
                TextButton(onClick = { showDownloadConfirm = false }) { Text("取消") }
            }
        )
    }

    Scaffold(
        topBar = {
            // 多选模式 ↔ 普通模式：滑入/滑出 + 淡入/淡出
            AnimatedContent(
                targetState = ui.selectionMode,
                transitionSpec = {
                    (slideInVertically(tween(Motion.Standard, easing = Motion.EmphasizedDecelerate)) { -it } +
                        fadeIn(tween(Motion.Standard))) togetherWith
                        (slideOutVertically(tween(Motion.Fast, easing = Motion.EmphasizedAccelerate)) { -it } +
                            fadeOut(tween(Motion.Fast)))
                },
                label = "topBarSwap"
            ) { selectionMode ->
                if (selectionMode) {
                    SelectionTopBar(
                        count = ui.selectedHandles.size,
                        onExit = { viewModel.exitSelection() },
                        onSelectAll = { viewModel.selectAll() },
                        onDownload = { showDownloadConfirm = true }
                    )
                } else {
                    TopAppBar(
                        title = {
                            Column {
                                Text("相册", style = MaterialTheme.typography.titleLarge)
                                if (ui.storageText.isNotEmpty() || ui.batteryLevel != null) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (ui.storageText.isNotEmpty()) {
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
                                        ui.batteryLevel?.let { lvl ->
                                            if (ui.storageText.isNotEmpty()) {
                                                Text(
                                                    text = "  ",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                            Icon(
                                                Icons.Filled.BatteryFull,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Text(
                                                text = " $lvl%",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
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
                            hasAnimatedFirstLoad = hasAnimatedFirstLoad,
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
            // 对账期间 text 高频变化（sample 300ms），不挂动画避免持续 invalidate 主线程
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
    hasAnimatedFirstLoad: Boolean,
    onPhotoClick: (Int) -> Unit,
    onPhotoLongClick: (Int) -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 参考小米相册:onScale 期间只累计 scaleFactor,onScaleEnd(两指松开)才执行列数变化。
            // 一次完整缩放手势 = 0 或 1 次列数变化,避免持续手指移动触发多次重排。
            // Initial pass 父节点先收到事件;2 指出现时 consume,阻断 LazyGrid 同时滚动。
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    var baseDistance = 0f
                    var lastRatio = 1f
                    var inGesture = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            event.changes.forEach { it.consume() }
                            val a = pressed[0].position
                            val b = pressed[1].position
                            val dx = a.x - b.x
                            val dy = a.y - b.y
                            val dist = sqrt(dx * dx + dy * dy)
                            if (!inGesture) {
                                inGesture = true
                                baseDistance = dist
                                lastRatio = 1f
                            } else if (baseDistance > 0f && dist > 0f) {
                                lastRatio = dist / baseDistance
                            }
                        } else if (inGesture) {
                            // 手势结束:用最终 ratio 决定方向。阈值 ±25%(类似双击+一次档位)
                            when {
                                lastRatio > 1.25f -> onZoomIn()
                                lastRatio < 0.8f -> onZoomOut()
                            }
                            inGesture = false
                            baseDistance = 0f
                            lastRatio = 1f
                        }
                    }
                }
            }
    ) {
        // 按日期分组（photos 已由 DAO 按 exif_time DESC, first_seen_at DESC 排序）
        val grouped = remember(photos) { groupByDate(photos) }
        // 全局 index：用于首次加载 staggered 动画的延迟计算
        val handleToIndex = remember(photos) {
            val map = HashMap<Int, Int>(photos.size)
            photos.forEachIndexed { idx, p -> map[p.handle] = idx }
            map
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columnCount),
            contentPadding = PaddingValues(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            grouped.forEach { (label, group) ->
                item(span = { GridItemSpan(maxLineSpan) }, key = "header-$label") {
                    DateHeader(
                        label = label,
                        modifier = Modifier.animateItem(
                            placementSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
                        )
                    )
                }
                items(group, key = { it.handle }) { photo ->
                    val idx = handleToIndex[photo.handle] ?: 0
                    val needsStagger = !hasAnimatedFirstLoad && idx < 16
                    PhotoThumbnail(
                        photo = photo,
                        selected = photo.handle in selectedHandles,
                        selectionMode = selectionMode,
                        onClick = { onPhotoClick(photo.handle) },
                        onLongClick = { onPhotoLongClick(photo.handle) },
                        modifier = Modifier.animateItem(
                            placementSpec = tween(durationMillis = Motion.Standard, easing = Motion.Emphasized)
                        ),
                        initialVisible = !needsStagger,
                        staggeredDelayMs = if (needsStagger) idx * 60L else 0L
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
private fun DateHeader(label: String, modifier: Modifier = Modifier) {
    Text(
        text = label,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)
@Composable
private fun PhotoThumbnail(
    photo: PhotoItem,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    initialVisible: Boolean = true,
    staggeredDelayMs: Long = 0L
) {
    // 共享元素 modifier:从 CompositionLocal 拿 scope,构建 sharedElement modifier 应用到 Image
    val sharedScope = LocalSharedTransitionScope.current
    val animScope = LocalNavAnimatedContentScope.current
    val sharedImageMod = if (sharedScope != null && animScope != null) {
        with(sharedScope) {
            Modifier.sharedElement(
                sharedContentState = rememberSharedContentState(key = "photo-${photo.handle}"),
                animatedVisibilityScope = animScope
            )
        }
    } else Modifier

    // 常态(已过首次加载)直接渲染,跳过 graphicsLayer/animator 开销。
    // 仅首次加载的前 N 张需要 staggered 淡入,这部分单独走 StaggeredEnterWrapper。
    if (initialVisible) {
        ThumbnailContent(
            photo = photo,
            selected = selected,
            selectionMode = selectionMode,
            onClick = onClick,
            onLongClick = onLongClick,
            sharedImageMod = sharedImageMod,
            modifier = modifier
        )
    } else {
        StaggeredEnterWrapper(
            staggeredDelayMs = staggeredDelayMs,
            modifier = modifier
        ) {
            ThumbnailContent(
                photo = photo,
                selected = selected,
                selectionMode = selectionMode,
                onClick = onClick,
                onLongClick = onLongClick,
                sharedImageMod = sharedImageMod,
                modifier = Modifier
            )
        }
    }
}

/**
 * 首次加载用:延迟 staggeredDelayMs 后淡入 + 上移到位。
 * 一旦 visible=true 后 alpha/translationY 不再变化,Compose 的 animator 自然停摆。
 */
@Composable
private fun StaggeredEnterWrapper(
    staggeredDelayMs: Long,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (staggeredDelayMs > 0L) delay(staggeredDelayMs)
        visible = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.EmphasizedDecelerate),
        label = "thumbAlpha"
    )
    val translationY by animateFloatAsState(
        targetValue = if (visible) 0f else 40f,
        animationSpec = tween(durationMillis = Motion.Standard, easing = Motion.EmphasizedDecelerate),
        label = "thumbTranslateY"
    )
    Box(
        modifier = modifier.graphicsLayer {
            this.alpha = alpha
            this.translationY = translationY
        }
    ) {
        content()
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)
@Composable
private fun ThumbnailContent(
    photo: PhotoItem,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    sharedImageMod: Modifier,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        // 缩略图占位 → 实际位图的淡入过渡。
        // sharedImageMod 挂在 Crossfade 外层,与 Detail 端层级对称(都是 Crossfade 接 sharedMod),
        // 避免 morph 时两端 bounds 计算不对齐导致退出"闪一下"。
        Crossfade(
            targetState = photo.thumbnail,
            animationSpec = tween(durationMillis = Motion.Standard),
            modifier = sharedImageMod.fillMaxSize(),
            label = "thumbCrossfade"
        ) { bitmap ->
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = photo.info.filename,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center
                ) {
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
        }

        // 选中态遮罩与圆圈:进入/退出动画
        AnimatedVisibility(
            visible = selectionMode && selected,
            enter = fadeIn(tween(Motion.Fast)),
            exit = fadeOut(tween(Motion.Fast)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            )
        }
        AnimatedVisibility(
            visible = selectionMode && selected,
            enter = scaleIn(tween(Motion.Standard, easing = Motion.EmphasizedDecelerate), initialScale = 0f)
                + fadeIn(tween(Motion.Fast)),
            exit = scaleOut(tween(Motion.Fast), targetScale = 0f) + fadeOut(tween(Motion.Fast)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "已选中",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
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
