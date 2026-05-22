package com.ikunbridge.app.ui.detail

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.ikunbridge.app.IkunBridgeApp
import com.ikunbridge.app.navigation.LocalNavAnimatedContentScope
import com.ikunbridge.app.navigation.LocalSharedTransitionScope
import com.ikunbridge.app.navigation.Routes
import com.ikunbridge.app.ptp.PtpIp
import com.ikunbridge.app.ui.gallery.GalleryViewModel
import com.ikunbridge.app.ui.theme.Motion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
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

    // 各页缩放值汇总,决定 Pager 翻页是否禁用、当前页是否挂 sharedMod
    val zoomScales = remember { mutableStateMapOf<Int, Float>() }
    val curHandle = handles.getOrElse(pagerState.currentPage) { handle }
    val curScale = zoomScales[curHandle] ?: 1f

    // scale > 1 时按返回:先动画还原 scale 再 onBack,让退出转场能走共享元素回缩略图。
    // 用 resetSignal 触发当前页 ZoomablePhoto 内部 animateTo(1f),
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

    // chrome 入场:TopBar 上滑入、底部栏下滑入(沿用原逻辑)
    var chromeVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { chromeVisible = true }
    val topOffset by animateFloatAsState(
        targetValue = if (chromeVisible) 0f else -300f,
        animationSpec = tween(durationMillis = Motion.Slow, easing = Motion.EmphasizedDecelerate),
        label = "topBarOffset"
    )
    val bottomOffset by animateFloatAsState(
        targetValue = if (chromeVisible) 0f else 300f,
        animationSpec = tween(durationMillis = Motion.Slow, easing = Motion.EmphasizedDecelerate),
        label = "bottomBarOffset"
    )
    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeVisible) 1f else 0f,
        animationSpec = tween(durationMillis = Motion.Standard),
        label = "chromeAlpha"
    )

    // 预取 ±1 张:通过 snapshotFlow 监听当前页变化,后台拉 LssImage 写入全局 PreviewByteCache。
    // cmdMutex 已串行化 Z30Client 命令,这里 launch 出的预取协程会自然排队。
    LaunchedEffect(handles) {
        snapshotFlow { pagerState.currentPage }.collect { cur ->
            listOf(cur - 1, cur + 1).filter { it in handles.indices }.forEach { idx ->
                val h = handles[idx]
                if (PreviewByteCache.get(h) == null) {
                    launch(Dispatchers.IO) {
                        try {
                            val bytes = app.cameraClient.getLssImage(h, PtpIp.LSS_FULL_HD)
                                ?: app.cameraClient.getLargeThumb(h)
                                ?: app.cameraClient.getThumb(h)
                            bytes?.let { PreviewByteCache.put(h, it) }
                        } catch (_: Exception) {
                            // 预取失败静默:用户翻到那张时 loadPhoto 会再试一次
                        }
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
        if (handles.isNotEmpty()) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = curScale <= 1.01f,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val pageHandle = handles[page]
                val isCurrent = page == pagerState.currentPage
                PhotoPage(
                    handle = pageHandle,
                    isCurrentPage = isCurrent,
                    resetSignal = if (isCurrent) resetSignal else 0,
                    onScaleChange = { zoomScales[pageHandle] = it }
                )
            }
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
                .graphicsLayer {
                    translationY = topOffset
                    alpha = chromeAlpha
                }
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .graphicsLayer {
                    translationY = bottomOffset
                    alpha = chromeAlpha
                }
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
                enabled = !curUi.isDownloading,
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

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun PhotoPage(
    handle: Int,
    isCurrentPage: Boolean,
    resetSignal: Int,
    onScaleChange: (Float) -> Unit
) {
    val vm: PhotoDetailViewModel = viewModel(key = "detail-$handle")
    LaunchedEffect(handle) { vm.loadPhoto(handle) }
    val ui by vm.uiState.collectAsStateWithLifecycle()

    // 当前页的实时缩放值:决定本页是否挂 sharedMod(变换中的 graphicsLayer 与共享元素图层会冲突)
    var localScale by remember { mutableStateOf(1f) }
    val attachShared = isCurrentPage && localScale <= 1.01f

    val displayBitmap = ui.preview ?: ui.thumbnail
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (displayBitmap != null) {
            // 用首张有效 bitmap 锁定参考宽高,避免 thumbnail→preview 切换时容器 size 跳变。
            // 只用 handle 作 key:换照片才重算;同一张照片内 thumbnail→preview 不重算,引用尺寸保持不变。
            val refDimensions = remember(handle) {
                displayBitmap.width to displayBitmap.height
            }
            val refW = refDimensions.first
            val refH = refDimensions.second
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val density = LocalDensity.current
                val s = minOf(
                    constraints.maxWidth.toFloat() / refW,
                    constraints.maxHeight.toFloat() / refH
                )
                val contentWDp = with(density) { (refW * s).toDp() }
                val contentHDp = with(density) { (refH * s).toDp() }

                val sharedScope = LocalSharedTransitionScope.current
                val animScope = LocalNavAnimatedContentScope.current
                val sharedMod = if (attachShared && sharedScope != null && animScope != null) {
                    with(sharedScope) {
                        Modifier.sharedElement(
                            sharedContentState = rememberSharedContentState(key = "photo-$handle"),
                            animatedVisibilityScope = animScope
                        )
                    }
                } else Modifier

                Box(
                    modifier = sharedMod
                        .align(Alignment.Center)
                        .size(contentWDp, contentHDp)
                ) {
                    ZoomablePhoto(
                        thumbnail = ui.thumbnail,
                        preview = ui.preview,
                        isCurrentPage = isCurrentPage,
                        resetSignal = resetSignal,
                        onScaleChange = { s2 ->
                            localScale = s2
                            onScaleChange(s2)
                        },
                        contentDescription = ui.info?.filename,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else if (ui.isLoadingPreview) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text("加载预览...", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Text("无法加载预览", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ZoomablePhoto(
    thumbnail: ImageBitmap?,
    preview: ImageBitmap?,
    isCurrentPage: Boolean,
    resetSignal: Int,
    onScaleChange: (Float) -> Unit,
    contentDescription: String?,
    modifier: Modifier = Modifier
) {
    val scaleAnim = remember { Animatable(1f) }
    var tx by remember { mutableStateOf(0f) }
    var ty by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()

    // 持续上报 scale 给外层:外层据此决定 Pager userScrollEnabled / sharedMod 挂载
    LaunchedEffect(Unit) {
        snapshotFlow { scaleAnim.value }.collect { onScaleChange(it) }
    }

    // 离屏页主动重置:beyondViewportPageCount=1 之外的页会脱离 composition,
    // 但 1 范围内的离屏页仍存活,这里把它们 scale 归零避免下次划回时残留变换。
    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage && (scaleAnim.value != 1f || tx != 0f || ty != 0f)) {
            scaleAnim.snapTo(1f)
            tx = 0f
            ty = 0f
        }
    }

    // 缩放>1 按返回时,外层 resetSignal++ 触发本页 animateTo(1f)。
    // 平移没有用 Animatable,简化处理:动画启动同帧归零,视觉上由 scale 的 220ms 缩回覆盖。
    LaunchedEffect(resetSignal) {
        if (resetSignal > 0 && scaleAnim.value > 1f) {
            tx = 0f
            ty = 0f
            scaleAnim.animateTo(1f, tween(durationMillis = 220))
        }
    }

    val displayBitmap = preview ?: thumbnail ?: return

    Crossfade(
        targetState = displayBitmap,
        animationSpec = tween(durationMillis = Motion.Standard),
        modifier = modifier
            .graphicsLayer {
                scaleX = scaleAnim.value
                scaleY = scaleAnim.value
                translationX = tx
                translationY = ty
            }
            .pointerInput(Unit) {
                // 自写手势检测：单指 + scale=1 时不消费事件，让 HorizontalPager 接管翻页；
                // 双指（缩放/平移）、或单指放大状态下的拖动才消费事件。
                // detectTransformGestures 会在过 touchSlop 后无脑消费 positionChanged，
                // 屏蔽 Pager 的水平滑动，必须自己写。
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pointers = event.changes.count { it.pressed }
                        when {
                            pointers >= 2 -> {
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                if (zoomChange != 1f || panChange != Offset.Zero) {
                                    val newScale = (scaleAnim.value * zoomChange).coerceIn(1f, 4f)
                                    scope.launch { scaleAnim.snapTo(newScale) }
                                    val maxTx = (size.width.toFloat() * (newScale - 1f)) / 2f
                                    val maxTy = (size.height.toFloat() * (newScale - 1f)) / 2f
                                    tx = (tx + panChange.x).coerceIn(-maxTx, maxTx)
                                    ty = (ty + panChange.y).coerceIn(-maxTy, maxTy)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                            pointers == 1 && scaleAnim.value > 1.01f -> {
                                val change = event.changes.first { it.pressed }
                                val delta = change.positionChange()
                                if (delta != Offset.Zero) {
                                    val maxTx = (size.width.toFloat() * (scaleAnim.value - 1f)) / 2f
                                    val maxTy = (size.height.toFloat() * (scaleAnim.value - 1f)) / 2f
                                    tx = (tx + delta.x).coerceIn(-maxTx, maxTx)
                                    ty = (ty + delta.y).coerceIn(-maxTy, maxTy)
                                    if (change.positionChanged()) change.consume()
                                }
                            }
                            // 单指 + scale<=1：不消费，事件冒泡给 HorizontalPager，翻页正常
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    val target = if (scaleAnim.value > 1.01f) 1f else 2f
                    scope.launch { scaleAnim.animateTo(target, tween(durationMillis = 220)) }
                    if (target == 1f) {
                        tx = 0f
                        ty = 0f
                    }
                })
            },
        label = "previewCrossfade"
    ) { bmp ->
        Image(
            bitmap = bmp,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit
        )
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
