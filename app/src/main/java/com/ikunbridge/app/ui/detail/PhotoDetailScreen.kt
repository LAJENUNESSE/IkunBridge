package com.ikunbridge.app.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Job
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.navigation.Routes
import com.ikunbridge.app.ptp.PtpIp
import com.ikunbridge.app.ui.gallery.GalleryViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoDetailScreen(
    handle: Int,
    navController: NavHostController,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as IkunBridgeApp

    // 共享 GalleryViewModel:通过 navGraph backStackEntry 复用 Gallery 已加载的 photos 列表,
    // 路由 detail/{handle} 不变;深链/进程重建时拿不到 entry,退化为单页模式。
    val galleryEntry = remember(navController) {
        runCatching { navController.getBackStackEntry(Routes.GALLERY) }.getOrNull()
    }
    val galleryVm: GalleryViewModel? = galleryEntry?.let { entry ->
        viewModel(viewModelStoreOwner = entry)
    }
    val galleryUiState = galleryVm?.uiState?.collectAsStateWithLifecycle()
    val galleryUi = galleryUiState?.value

    val handles: List<Int> = remember(galleryUi?.photos) {
        val photos = galleryUi?.photos
        if (photos.isNullOrEmpty()) listOf(handle)
        else photos.filter { it.inCameraNow }.map { it.handle }.ifEmpty { listOf(handle) }
    }

    val initialPage = remember(handles, handle) {
        handles.indexOf(handle).coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { handles.size }

    // 放大时单指拖动图片，原始倍率时翻页。
    val zoomScales = remember { mutableStateMapOf<Int, Float>() }
    val curHandle = handles.getOrElse(pagerState.currentPage) { handle }
    val curScale = zoomScales[curHandle] ?: 1f

    // 返回前平滑还原图片。
    // 用 snapshotFlow 等 curScale 真正还原到 ~1 后才 popBackStack(避免还在变换中就退出导致 fade)。
    var resetSignal by remember { mutableStateOf(0) }
    var backPending by remember { mutableStateOf(false) }
    BackHandler(enabled = curScale > 1.01f) {
        backPending = true
        resetSignal++
    }
    LaunchedEffect(backPending) {
        if (backPending) {
            snapshotFlow { zoomScales[curHandle] ?: 1f }
                .filter { it <= 1.005f }
                .first()
            onBack()
        }
    }
    val handleBack: () -> Unit = {
        if (curScale > 1.01f) {
            backPending = true
            resetSignal++
        } else onBack()
    }

    // chrome 显示的 info / 下载状态:跟随 curHandle 切换 VM 实例
    val curVm: PhotoDetailViewModel = viewModel(key = "detail-$curHandle")
    val curUi by curVm.uiState.collectAsStateWithLifecycle()

    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var chromeVisible by remember { mutableStateOf(true) }

    // 预取 ±1 张:通过 snapshotFlow 监听当前页变化,后台拉 LssImage 写入全局 PreviewByteCache。
    // cmdMutex 已串行化 Z30Client 命令,这里 launch 出的预取协程会自然排队。
    val active by app.activeClient.collectAsStateWithLifecycle()
    val usb = active === app.usbClient
    LaunchedEffect(handles, usb) {
        if (usb) return@LaunchedEffect
        snapshotFlow { pagerState.currentPage }.collect { cur ->
            listOf(cur - 1, cur + 1).filter { it in handles.indices }.forEach { idx ->
                val h = handles[idx]
                if (PreviewByteCache.get(h) == null) {
                    launch(Dispatchers.IO) {
                        try {
                            val bytes = app.activeClient.value.getLssImage(h, PtpIp.LSS_FULL_HD)
                                ?: app.activeClient.value.getLargeThumb(h)
                                ?: app.activeClient.value.getThumb(h)
                            bytes?.let { PreviewByteCache.put(h, it) }
                        } catch (_: Exception) {
                            // 预取失败静默:用户翻到那张时 loadPhoto 会再试一次
                        }
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (handles.isNotEmpty()) {
            HorizontalPager(
                state = pagerState,
                key = { handles[it] },
                beyondViewportPageCount = if (usb) 0 else 1,
                userScrollEnabled = !backPending && curScale <= 1.01f,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val pageHandle = handles[page]
                val isCurrent = page == pagerState.currentPage
                PhotoPage(
                    handle = pageHandle,
                    fallback = galleryUi?.photos?.firstOrNull { it.handle == pageHandle }?.thumbnail,
                    toggle = { chromeVisible = !chromeVisible },
                    isCurrentPage = isCurrent,
                    resetSignal = if (isCurrent) resetSignal else 0,
                    onScaleChange = { zoomScales[pageHandle] = it }
                )
            }
        }

        if (!chromeVisible) return@Box
        if (landscape) {
            Row(Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(6.dp)
                .background(Color.Black.copy(alpha = .56f), RoundedCornerShape(12.dp)),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = handleBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Text(curUi.info?.filename ?: "照片详情", Modifier.padding(end = 12.dp),
                    color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
            Column(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(8.dp)
                .background(Color.Black.copy(alpha = .65f), RoundedCornerShape(12.dp)).padding(8.dp)
                .width(124.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val status = curUi.errorMessage ?: curUi.downloadProgress.ifEmpty {
                    curUi.info?.let { formatSize(it.size) }.orEmpty()
                }
                Text(status, color = Color.White, style = MaterialTheme.typography.labelMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                Button(onClick = { curVm.downloadOriginal(curHandle) },
                    enabled = !curUi.isDownloading && curUi.info != null) {
                    Text(if (curUi.isDownloading) "下载中…" else "下载原图")
                }
            }
            return@Box
        }
        TopAppBar(
            title = { Text(curUi.info?.filename ?: "照片详情") },
            navigationIcon = {
                IconButton(onClick = handleBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)
            ),
            modifier = Modifier
                .align(Alignment.TopCenter)

        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()

                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (curUi.info != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${curUi.info!!.filename}  •  ${formatSize(curUi.info!!.size)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            curUi.errorMessage?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (curUi.downloadProgress.isNotEmpty()) {
                Text(
                    text = curUi.downloadProgress,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (curUi.downloadProgress.startsWith("✓"))
                        MaterialTheme.colorScheme.primary
                    else if (curUi.downloadProgress.startsWith("✗"))
                        MaterialTheme.colorScheme.error
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Button(
                onClick = { curVm.downloadOriginal(curHandle) },
                enabled = !curUi.isDownloading && curUi.info != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (curUi.isDownloading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(12.dp))
                    Text("下载中...")
                } else {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("下载原图到相册")
                }
            }
        }
    }
}

@Composable
private fun PhotoPage(
    handle: Int,
    fallback: ImageBitmap?,
    toggle: () -> Unit,
    isCurrentPage: Boolean,
    resetSignal: Int,
    onScaleChange: (Float) -> Unit
) {
    val vm: PhotoDetailViewModel = viewModel(key = "detail-$handle")
    LaunchedEffect(handle, isCurrentPage) { if (isCurrentPage) vm.loadPhoto(handle) }
    val ui by vm.uiState.collectAsStateWithLifecycle()
    val bitmap = ui.preview ?: ui.thumbnail ?: fallback
    Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        if (bitmap == null) {
            if (ui.isLoadingPreview) CircularProgressIndicator()
            else Text("无法加载预览", color = Color.White)
            return@Box
        }
        val dimensions = androidx.compose.runtime.rememberUpdatedState(IntSize(bitmap.width, bitmap.height))
        val scope = rememberCoroutineScope()
        var motion by remember { mutableStateOf<Job?>(null) }
        var transform by remember { mutableStateOf(PhotoTransform()) }
        fun smooth(target: PhotoTransform) {
            motion?.cancel()
            val from = transform
            motion = scope.launch {
                animate(0f, 1f, animationSpec = tween(210)) { t, _ ->
                    transform = PhotoTransform(from.scale + (target.scale - from.scale) * t,
                        from.shift + (target.shift - from.shift) * t)
                }
                transform = target
            }
        }
        LaunchedEffect(Unit) { snapshotFlow { transform.scale }.collect { onScaleChange(it) } }
        LaunchedEffect(isCurrentPage, resetSignal) {
            if (!isCurrentPage) {
                motion?.cancel()
                transform = PhotoTransform()
            } else if (resetSignal > 0) smooth(PhotoTransform())
        }
        Box(Modifier.fillMaxSize().pointerInput(resetSignal) {
            if (resetSignal > 0) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var pinch = false
                do {
                    val event = awaitPointerEvent()
                    val count = event.changes.count { it.pressed }
                    if (count >= 2) pinch = true
                    if (count > 0 && (pinch || transform.scale > 1f)) {
                        val pan = event.calculatePan()
                        val factor = event.calculateZoom()
                        val center = event.calculateCentroid(useCurrent = false)
                        if (center != Offset.Unspecified && (factor != 1f || pan != Offset.Zero)) {
                            motion?.cancel()
                            transform = transform.change(size, dimensions.value, center, pan, factor)
                        }
                        if (pinch || pan != Offset.Zero) event.changes.forEach { it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }.pointerInput(resetSignal) {
            if (resetSignal > 0) return@pointerInput
            detectTapGestures(onTap = { toggle() }, onDoubleTap = { point ->
                smooth(if (transform.scale > 1f) PhotoTransform()
                    else transform.change(size, dimensions.value, point, Offset.Zero, 2.5f))
            })
        }) {
            Crossfade(bitmap, Modifier.fillMaxSize().graphicsLayer {
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.shift.x
                translationY = transform.shift.y
            }, animationSpec = tween(125), label = "previewResolution") { photo ->
                Image(photo, ui.info?.filename, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
