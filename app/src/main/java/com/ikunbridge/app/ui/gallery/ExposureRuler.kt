package com.ikunbridge.app.ui.gallery

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.*
import com.ikunbridge.app.ptp.*
import kotlin.math.*

internal fun Exposure.shortLabel(value: Int) =
    label(value).removeSuffix(" EV").removeSuffix(" s").replace("约 ", "≈")

@Composable
internal fun ExposureRuler(s: Setting, target: Int, enabled: Boolean,
                          preview: (Int) -> Unit, commit: (Int) -> Unit) {
    val view = LocalView.current
    val index = s.choices.indexOf(target)
    val paint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) }
    val pitch = 16.dp
    val input = Modifier.pointerInput(s, enabled) {
        if (!enabled) return@pointerInput
        val step = pitch.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            val start = s.choices.indexOf(s.current)
            var last = start
            var dragged = false
            fun move(delta: Float) {
                val next = (start + (delta / step).roundToInt()).coerceIn(s.choices.indices)
                if (next != last) {
                    last = next
                    preview(s.choices[next])
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            }
            val complete = drag(down.id) { change ->
                val delta = down.position.y - change.position.y
                if (dragged || abs(delta) > viewConfiguration.touchSlop) {
                    dragged = true
                    change.consume()
                    move(delta)
                }
            }
            if (complete) {
                if (!dragged) move(down.position.y - size.height / 2f)
                commit(s.choices[last])
            } else preview(s.current)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxWidth().weight(1f).then(input)) {
            val x = size.width - 6.dp.toPx()
            paint.textAlign = android.graphics.Paint.Align.RIGHT
            for (i in s.choices.indices) {
                val y = center.y + (i - index) * pitch.toPx()
                if (y < 8.dp.toPx() || y > size.height - 8.dp.toPx()) continue
                val active = i == index
                val major = active || (i % 3 == 0 && abs(i - index) > 1)
                val color = if (active) Amber else if (major) Color.White else Muted
                drawLine(color, Offset(x - (if (major) 14.dp else 7.dp).toPx(), y),
                    Offset(x, y), (if (active) 3.dp else 1.dp).toPx(), StrokeCap.Round)
                if (major) {
                    paint.color = color.toArgb()
                    paint.isFakeBoldText = active
                    paint.textSize = (if (active) 14.sp else 11.sp).toPx()
                    val label = s.prop.shortLabel(s.choices[i])
                    val end = x - 18.dp.toPx()
                    paint.textSize *= min(1f, end / paint.measureText(label))
                    drawContext.canvas.nativeCanvas.drawText(label, end, y - (paint.ascent()+paint.descent())/2, paint)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            RailButton("−", enabled = enabled && index > 0, modifier = Modifier.weight(1f)) { commit(s.choices[index-1]) }
            RailButton("+", enabled = enabled && index in 0 until s.choices.lastIndex, modifier = Modifier.weight(1f)) { commit(s.choices[index+1]) }
        }
    }
}

@Composable
internal fun FocusRuler(pro: ProMonitor, enabled: Boolean) {
    var range by remember { mutableIntStateOf(1000) }
    var offset by remember { mutableFloatStateOf(0f) }
    val view = LocalView.current
    DisposableEffect(pro) {
        pro.manual = true
        onDispose {
            pro.manual = false
            pro.dragging = false
            pro.drag.reset()
        }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
        RailText("远  +")
        Canvas(Modifier.weight(1f).fillMaxWidth().pointerInput(pro, range, enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                var last = 0
                var tick = 0
                val span = (size.height / 2f).coerceAtLeast(1f)
                try {
                    val finished = drag(down.id) { change ->
                        val dy = down.position.y - change.position.y
                        if (pro.dragging || abs(dy) > viewConfiguration.touchSlop) {
                            change.consume()
                            pro.dragging = true
                            offset = (dy / span).coerceIn(-1f, 1f)
                            val step = (offset * range).roundToInt()
                            pro.drag.add(step - last)
                            last = step
                            val next = (offset * 5).toInt()
                            if (tick != next) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                tick = next
                            }
                        }
                    }
                    if (!finished) pro.drag.reset()
                } finally {
                    pro.dragging = false
                    offset = 0f
                }
            }
        }) {
            val x = center.x
            val span = (center.y - 4.dp.toPx()).coerceAtLeast(0f)
            for (i in -10..10) {
                val y = center.y + i * span / 10
                val r = (if (i % 5 == 0) 16.dp else 8.dp).toPx()
                drawLine(if (enabled) Muted else Color.DarkGray, Offset(x-r,y), Offset(x+r,y), 1.dp.toPx())
            }
            val y = center.y - offset * span
            drawLine(if (enabled) Amber else Color.Gray, Offset(x*.3f,y), Offset(x*1.7f,y), 3.dp.toPx(), StrokeCap.Round)
        }
        RailText("近  −")
        RailButton(when (range) { 100 -> "精细"; 1000 -> "常规"; else -> "粗调" },
            enabled = enabled && !pro.dragging && !pro.moving) {
            range = when (range) { 100 -> 1000; 1000 -> 5000; else -> 100 }
        }
    }
}
