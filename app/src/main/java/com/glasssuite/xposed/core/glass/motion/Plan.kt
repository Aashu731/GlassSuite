package com.glasssuite.xposed.core.glass.motion

import android.animation.ValueAnimator
import android.os.SystemClock

internal class Plan(private val state: Array<Track>) {

    private val startMs = SystemClock.uptimeMillis()
    private val durationScale = ValueAnimator.getDurationScale().takeIf { it > 0f } ?: 1f
    private val durationMs = state.maxOf { it.durationMs }

    private fun elapsed(now: Long) = (now - startMs) / durationScale.toDouble()

    fun isActive(now: Long = SystemClock.uptimeMillis()) = elapsed(now) < durationMs

    fun at(index: Int, now: Long = SystemClock.uptimeMillis()): Double =
        state[index].at(elapsed(now)).toDouble()
}
