package com.ikunbridge.app.ui.connection

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ikunbridge.app.ptp.ConnectionState
import com.ikunbridge.app.ui.theme.Motion

/**
 * 连接相机页面。
 *
 * 提供：状态卡片 + 主操作按钮 + 提示信息
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionScreen(
    onConnected: () -> Unit = {},
    viewModel: ConnectionViewModel = viewModel()
) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(ui.connection) {
        if (ui.connection == ConnectionState.CONNECTED) {
            onConnected()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = {
                Text(
                    text = "IkunBridge",
                    fontWeight = FontWeight.SemiBold
                )
            })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(24.dp))

            StatusCard(ui = ui)

            Spacer(Modifier.height(8.dp))

            ActionButton(
                state = ui.connection,
                onConnect = viewModel::connect,
                onDisconnect = viewModel::disconnect
            )

            HintText(state = ui.connection)

            if (ui.logLines.isNotEmpty()) {
                LogCard(
                    lines = ui.logLines,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StatusCard(ui: ConnectionUiState) {
    val cs = MaterialTheme.colorScheme
    val (label, color) = when (ui.connection) {
        ConnectionState.DISCONNECTED -> "未连接" to cs.onSurfaceVariant
        ConnectionState.CONNECTING -> "正在连接..." to cs.primary
        ConnectionState.CONNECTED -> "已连接" to Color(0xFF2E7D32)
        ConnectionState.ERROR -> "连接失败" to cs.error
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 状态图标：spinner ↔ 圆点 的切换动画
            Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    targetState = ui.connection,
                    transitionSpec = {
                        (scaleIn(tween(Motion.Standard), initialScale = 0.6f) + fadeIn(tween(Motion.Standard))) togetherWith
                            (scaleOut(tween(Motion.Fast), targetScale = 0.6f) + fadeOut(tween(Motion.Fast)))
                    },
                    label = "statusIcon"
                ) { state ->
                    if (state == ConnectionState.CONNECTING) {
                        CircularProgressIndicator(strokeWidth = 4.dp)
                    } else {
                        StatusDot(color = color)
                    }
                }
            }

            // 状态标签：文字与颜色的切换动画
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    fadeIn(tween(Motion.Standard)) togetherWith fadeOut(tween(Motion.Fast))
                },
                label = "statusLabel"
            ) { current ->
                Text(
                    text = current,
                    style = MaterialTheme.typography.headlineSmall,
                    color = color,
                    fontWeight = FontWeight.SemiBold
                )
            }

            AnimatedVisibility(
                visible = ui.connection == ConnectionState.CONNECTED && ui.cameraName.isNotBlank(),
                enter = fadeIn(tween(Motion.Standard)),
                exit = fadeOut(tween(Motion.Fast))
            ) {
                Text(
                    text = "型号：${ui.cameraName}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = cs.onSurface
                )
            }

            AnimatedVisibility(
                visible = ui.connection == ConnectionState.CONNECTED,
                enter = fadeIn(tween(Motion.Standard)),
                exit = fadeOut(tween(Motion.Fast))
            ) {
                Text(
                    text = "电量：${ui.batteryLevel?.let { "$it%" } ?: "—"}",
                    style = MaterialTheme.typography.bodyLarge,
                    color = cs.onSurface
                )
            }

            AnimatedVisibility(
                visible = ui.errorMessage != null,
                enter = fadeIn(tween(Motion.Standard)),
                exit = fadeOut(tween(Motion.Fast))
            ) {
                Text(
                    text = ui.errorMessage ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.error
                )
            }
        }
    }
}

@Composable
private fun StatusDot(color: Color) {
    Box(
        modifier = Modifier
            .size(20.dp)
            .background(color = color, shape = CircleShape)
    )
}

@Composable
private fun ActionButton(
    state: ConnectionState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    when (state) {
        ConnectionState.DISCONNECTED, ConnectionState.ERROR -> {
            Button(
                onClick = onConnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(
                    text = if (state == ConnectionState.ERROR) "重新连接" else "连接相机",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        ConnectionState.CONNECTING -> {
            OutlinedButton(
                onClick = {},
                enabled = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("连接中...")
            }
        }

        ConnectionState.CONNECTED -> {
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(
                    text = "断开连接",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    }
}

@Composable
private fun HintText(state: ConnectionState) {
    val text = when (state) {
        ConnectionState.DISCONNECTED ->
            "请先在相机上启用 Wi-Fi，并把手机连接到相机的 Wi-Fi 热点（默认 192.168.1.1）"
        ConnectionState.CONNECTING ->
            "正在与相机进行 PTP/IP 握手..."
        ConnectionState.CONNECTED ->
            "已建立 PTP/IP 会话，保活线程已启动"
        ConnectionState.ERROR ->
            "请检查：1) 手机是否已连相机 Wi-Fi  2) 相机是否进入连接模式"
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun LogCard(lines: List<String>, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.size - 1)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
        )
    ) {
        Column(modifier = Modifier.padding(12.dp).fillMaxSize()) {
            Text(
                text = "连接日志",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                items(lines) { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(vertical = 1.dp)
                    )
                }
            }
        }
    }
}
