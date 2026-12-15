package com.ikunbridge.app.ui.gallery

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Amber = Color(0xFFFFD356)
internal val Muted = Color(0xFFABB3BE)
internal val Panel = Color(0xFF101215)

@Composable
internal fun RailButton(label: String, active: Boolean = false, enabled: Boolean = true,
                        modifier: Modifier = Modifier, click: () -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    Box(modifier.fillMaxWidth().heightIn(min = 44.dp)
        .background(if (active) Color(0xFF382F18) else Color(0xFF1C2025), RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            click()
        })
        .padding(horizontal = 3.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center, color = if (!enabled) Color.Gray else if (active) Amber else Color.White)
    }
}

@Composable
internal fun Rail(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxHeight().background(Panel).padding(horizontal = 6.dp)
        .verticalScroll(rememberScrollState()).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

@Composable
internal fun Histogram(data: IntArray, modifier: Modifier) {
    Canvas(modifier.background(Color.Black.copy(alpha = .75f)).padding(4.dp)) {
        val max = (data.maxOrNull() ?: 1).coerceAtLeast(1)
        val dx = size.width / data.size
        for (i in 1..3) {
            val x = size.width * i / 4
            drawLine(Color.DarkGray, Offset(x,0f), Offset(x,size.height))
        }
        for (i in data.indices) {
            val x = (i + .5f) * dx
            val y = size.height * (1f - data[i].toFloat() / max)
            drawLine(Color.White, Offset(x, size.height), Offset(x, y), dx)
        }
    }
}

@Composable
internal fun RailText(label: String, strong: Boolean = false) {
    Text(label, color = if (strong) Color.White else Muted, fontSize = if (strong) 14.sp else 11.sp,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
        lineHeight = 16.sp, textAlign = TextAlign.Center)
}
