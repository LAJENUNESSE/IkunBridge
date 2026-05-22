package com.ikunbridge.app.ui.detail

import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ikunbridge.app.navigation.LocalNavAnimatedContentScope
import com.ikunbridge.app.navigation.LocalSharedTransitionScope
import com.ikunbridge.app.ui.theme.Motion

@OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)
@Composable
fun PhotoDetailScreen(
    handle: Int,
    onBack: () -> Unit,
    viewModel: PhotoDetailViewModel = viewModel()
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val sharedScope = LocalSharedTransitionScope.current
    val animScope = LocalNavAnimatedContentScope.current

    LaunchedEffect(handle) {
        viewModel.loadPhoto(handle)
    }

    // 入场动画状态:TopBar 从屏幕上方滑入、底部栏从屏幕下方滑入。
    // 共享元素动画期间(~Motion.Slow),它们用 translationY 同时弹入。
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

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLowest)) {
        // 预览区域:占满整个屏幕作为背景层。
        // 关键:共享元素 modifier 必须挂在"按 ContentScale.Fit 计算后的精确视觉尺寸"的容器上,
        // 而不是 fillMaxSize 的容器——否则退出时 morph 从全屏 bounds 起步,会"图覆盖全屏闪一下"。
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val displayBitmap = ui.preview ?: ui.thumbnail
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
                    val scale = minOf(
                        constraints.maxWidth.toFloat() / refW,
                        constraints.maxHeight.toFloat() / refH
                    )
                    val contentWDp = with(density) { (refW * scale).toDp() }
                    val contentHDp = with(density) { (refH * scale).toDp() }
                    val sharedMod = if (sharedScope != null && animScope != null) {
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
                        Crossfade(
                            targetState = displayBitmap,
                            animationSpec = tween(durationMillis = Motion.Standard),
                            modifier = Modifier.fillMaxSize(),
                            label = "previewCrossfade"
                        ) { bmp ->
                            Image(
                                bitmap = bmp,
                                contentDescription = ui.info?.filename,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        }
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

        // TopBar:graphicsLayer 把它整体向上推到屏幕外,visible 时滑回
        TopAppBar(
            title = { Text(ui.info?.filename ?: "照片详情") },
            navigationIcon = {
                IconButton(onClick = onBack) {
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

        // 底部信息和操作区:graphicsLayer 把它整体向下推到屏幕外,visible 时滑回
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
            if (ui.info != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${ui.info!!.filename}  •  ${formatSize(ui.info!!.size)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (ui.downloadProgress.isNotEmpty()) {
                Text(
                    text = ui.downloadProgress,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ui.downloadProgress.startsWith("✓"))
                        MaterialTheme.colorScheme.primary
                    else if (ui.downloadProgress.startsWith("✗"))
                        MaterialTheme.colorScheme.error
                    else
                        MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Button(
                onClick = { viewModel.downloadOriginal(handle) },
                enabled = !ui.isDownloading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (ui.isDownloading) {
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

private fun formatSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
