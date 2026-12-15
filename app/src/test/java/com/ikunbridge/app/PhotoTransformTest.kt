package com.ikunbridge.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.ikunbridge.app.ui.detail.PhotoTransform
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoTransformTest {
    private val view = IntSize(2400, 1000)
    private val photo = IntSize(1500, 1000)

    @Test fun pinchKeepsAnchorAndAddsPan() {
        val result = PhotoTransform().change(view, photo, Offset(1400f, 400f), Offset(50f, 20f), 2f)
        assertEquals(Offset(-150f, 120f), result.shift)
    }

    @Test fun blackMarginsCannotBeDraggedAtLowZoom() {
        val result = PhotoTransform().change(view, photo, Offset.Zero, Offset(800f, 900f), 1.5f)
        assertEquals(Offset(0f, 250f), result.shift)
    }

    @Test fun panStopsAtFittedEdges() {
        val result = PhotoTransform(2f).change(view, photo, Offset.Zero, Offset(-900f, 900f), 1f)
        assertEquals(Offset(-300f, 500f), result.shift)
    }

    @Test fun zoomOutResetsBothAxes() {
        val result = PhotoTransform(3f, Offset(200f, 300f)).change(view, photo, Offset.Zero, Offset.Zero, .2f)
        assertEquals(PhotoTransform(), result)
    }

    @Test fun portraitZoomRespectsMaximum() {
        val result = PhotoTransform().change(IntSize(1000, 2400), photo, Offset.Zero, Offset.Zero, 7f)
        assertEquals(4f, result.scale)
        assertEquals(1500f, result.shift.x, .01f)
        assertEquals(133.333f, result.shift.y, .01f)
    }
}
