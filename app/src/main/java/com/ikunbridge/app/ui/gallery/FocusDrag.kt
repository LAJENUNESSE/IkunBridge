package com.ikunbridge.app.ui.gallery

// UI deltas are relative. Coalesce to one command per preview frame, never replay a queue.
internal class FocusDrag {
    private var pending = 0
    @Synchronized fun active() = pending != 0
    @Synchronized fun add(delta: Int) {
        pending = (pending + delta).coerceIn(-5000, 5000)
    }
    @Synchronized fun take(): Int = pending.also { pending = 0 }
    @Synchronized fun reset() { pending = 0 }
}
