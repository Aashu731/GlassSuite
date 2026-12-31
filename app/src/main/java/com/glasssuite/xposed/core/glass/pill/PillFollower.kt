package com.glasssuite.xposed.core.glass.pill

import android.os.SystemClock
import android.view.View
import com.glasssuite.xposed.core.GlassLog

/**
 * Synchronizes the selection pill with whichever tab the host app marks active,
 * allowing time for deferred taps to settle without bounce-back.
 */
internal class PillFollower(
    private val view: View,
    private val motion: PillControl,
    private val selected: () -> Int?,
    private val nameOf: (Int) -> String,
) {
    private var lastSelected: Int? = null
    private var mismatchSince = 0L

    fun update(): Boolean {
        if (motion.isDragging) return false
        val index = selected() ?: return false
        if (index != lastSelected) {
            lastSelected = index
            mismatchSince = 0L
            if (index == motion.index) return false
            GlassLog.i("pill -> ${nameOf(index)}")
            motion.animateTo(index)
            return true
        }
        if (index == motion.index) {
            mismatchSince = 0L
            return false
        }
        val now = SystemClock.uptimeMillis()
        if (mismatchSince == 0L) {
            mismatchSince = now
            view.postDelayed({ view.invalidate() }, SETTLE_TIMEOUT_MS + 32)
            return false
        }
        if (now - mismatchSince < SETTLE_TIMEOUT_MS) return false
        mismatchSince = 0L
        GlassLog.i("host did not switch to ${nameOf(motion.index)}: returning pill to ${nameOf(index)}")
        motion.animateTo(index)
        return true
    }

    private companion object {
        const val SETTLE_TIMEOUT_MS = 1500L
    }
}
