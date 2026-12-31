package com.glasssuite.xposed.core.glass

import android.graphics.Matrix
import android.graphics.RectF
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.glass.motion.Plan
import com.glasssuite.xposed.core.glass.motion.Prop
import com.glasssuite.xposed.core.glass.motion.PropertyPlayer
import com.glasssuite.xposed.core.glass.motion.Spring
import com.glasssuite.xposed.core.glass.motion.Track
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/**
 * Unified spring transform controller for a glass bar: merges touch press growth,
 * radial finger glow, iOS rubber-band pull, shrink-on-scroll compaction, and base
 * vertical offset into a single `RenderThread`-compatible transformation.
 */
internal class BarTransform(
    private val bar: View,
    private val vertical: Boolean,
    renderThread: Boolean,
) {
    private val density = bar.resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val player = PropertyPlayer(bar, renderThread)

    private val press = Spring(PRESS_STIFFNESS, PRESS_DAMPING)
    private val shift = Spring(SHIFT_STIFFNESS, SHIFT_DAMPING)
    private val shiftAcross = Spring(SHIFT_STIFFNESS, SHIFT_DAMPING)
    private val compact = Spring(COMPACT_STIFFNESS, COMPACT_DAMPING)

    private var plan: Plan? = null

    var touchX = 0f
        private set
    var touchY = 0f
        private set

    private var baseY = 0f
    private var capsuleHeight = 0f

    val isCompact: Boolean
        get() = compact.target == 1.0

    fun pressAmount(now: Long = SystemClock.uptimeMillis()): Float {
        if (live) return press.value.toFloat().coerceIn(0f, 1f)
        val p = plan ?: return 0f
        return if (p.isActive(now)) p.at(S_PRESS, now).toFloat().coerceIn(0f, 1f) else 0f
    }

    fun isAnimating(now: Long = SystemClock.uptimeMillis()) = live || player.isAnimating(now)

    fun setFrame(capsule: RectF, baseOffsetY: Float) {
        val px = capsule.centerX()
        val py = capsule.centerY()
        if (bar.pivotX != px) bar.pivotX = px
        if (bar.pivotY != py) bar.pivotY = py
        capsuleHeight = capsule.height()
        if (baseOffsetY != baseY) {
            baseY = baseOffsetY
            if (!live) {
                loadCurrent()
                play()
            }
        }
    }

    fun down(x: Float, y: Float) {
        loadCurrent()
        cancelPlan()
        compact.target = 0.0
        touchX = x
        touchY = y
        press.target = 1.0
        shift.target = 0.0
        shiftAcross.target = 0.0
        startLive()
    }

    fun move(x: Float, y: Float, dx: Float, dy: Float) {
        if (!live) return
        touchX = x
        touchY = y
        shift.target = rubberBand(if (vertical) dy else dx, dp(GlassParams.PRESS_MAX_SHIFT_DP)).toDouble()
        shiftAcross.target = rubberBand(if (vertical) dx else dy, dp(GlassParams.PRESS_MAX_SHIFT_ACROSS_DP)).toDouble()
    }

    fun up() {
        if (!live) return
        stopLive()
        press.target = 0.0
        shift.target = 0.0
        shiftAcross.target = 0.0
        play()
    }

    fun setCompact(value: Boolean) {
        val target = if (value) 1.0 else 0.0
        if (compact.target == target) return
        if (live) {
            compact.target = target
            return
        }
        loadCurrent()
        compact.target = target
        GlassLog.trace("bar ${if (value) "shrinks" else "expands"}")
        play()
    }

    fun reset() {
        stopLive()
        cancelPlan()
        for (s in listOf(press, shift, shiftAcross, compact)) s.reset(0.0)
        player.set(Prop.TRANSLATION_X, 0f)
        player.set(Prop.TRANSLATION_Y, 0f)
        player.set(Prop.SCALE_X, 1f)
        player.set(Prop.SCALE_Y, 1f)
    }

    fun matrix(out: Matrix, now: Long = SystemClock.uptimeMillis()) {
        out.setScale(player.value(Prop.SCALE_X, now), player.value(Prop.SCALE_Y, now), bar.pivotX, bar.pivotY)
        out.postTranslate(player.value(Prop.TRANSLATION_X, now), player.value(Prop.TRANSLATION_Y, now))
    }

    private fun loadCurrent() {
        if (live) return
        val p = plan
        val now = SystemClock.uptimeMillis()
        if (p == null || !p.isActive(now)) {
            for (s in listOf(press, shift, shiftAcross, compact)) {
                s.value = s.target
                s.velocity = 0.0
            }
            return
        }
        press.value = p.at(S_PRESS, now); press.velocity = p.at(S_PRESS_V, now)
        shift.value = p.at(S_SHIFT, now); shift.velocity = p.at(S_SHIFT_V, now)
        shiftAcross.value = p.at(S_ACROSS, now); shiftAcross.velocity = p.at(S_ACROSS_V, now)
        compact.value = p.at(S_COMPACT, now); compact.velocity = p.at(S_COMPACT_V, now)
    }

    private fun step(dt: Double): Boolean {
        press.step(dt)
        shift.step(dt)
        shiftAcross.step(dt)
        compact.step(dt)
        return !(press.isAtRest && shift.isAtRest && shiftAcross.isAtRest && compact.isAtRest)
    }

    private fun props(out: FloatArray, offset: Int) {
        val grow = GlassParams.PRESS_SCALE * press.value.toFloat()
        val moved = shift.value.toFloat()
        val movedAcross = shiftAcross.value.toFloat()
        val max = dp(GlassParams.PRESS_MAX_SHIFT_DP)
        val maxAcross = dp(GlassParams.PRESS_MAX_SHIFT_ACROSS_DP)
        val stretch = if (max <= 0f) 0f else GlassParams.PRESS_STRETCH * (abs(moved) / max)
        val stretchAcross = if (maxAcross <= 0f) 0f else GlassParams.PRESS_STRETCH_ACROSS * (abs(movedAcross) / maxAcross)
        val thin = GlassParams.PRESS_THINNING
        val c = compact.value.toFloat()
        val shrink = 1f - (1f - GlassParams.COMPACT_SCALE) * c
        val keepBottom = capsuleHeight * (1f - shrink) * 0.45f + dp(GlassParams.COMPACT_DROP_DP) * c
        val along = shrink * (1f + grow + stretch - stretchAcross * thin)
        val across = shrink * (1f + grow + stretchAcross - stretch * thin)
        out[offset] = if (vertical) across else along
        out[offset + 1] = if (vertical) along else across
        out[offset + 2] = if (vertical) movedAcross else moved
        out[offset + 3] = baseY + keepBottom + if (vertical) moved else movedAcross
    }

    private val buffer = FloatArray(4)

    private fun applyNow() {
        props(buffer, 0)
        player.set(Prop.SCALE_X, buffer[0])
        player.set(Prop.SCALE_Y, buffer[1])
        player.set(Prop.TRANSLATION_X, buffer[2])
        player.set(Prop.TRANSLATION_Y, buffer[3])
        bar.invalidate()
    }

    private fun play() {
        if (!step(0.0)) {
            plan = null
            applyNow()
            return
        }
        val tracks = Track.bake(
            STATE_SIZE + 4,
            sample = { out ->
                out[S_PRESS] = press.value.toFloat(); out[S_PRESS_V] = press.velocity.toFloat()
                out[S_SHIFT] = shift.value.toFloat(); out[S_SHIFT_V] = shift.velocity.toFloat()
                out[S_ACROSS] = shiftAcross.value.toFloat(); out[S_ACROSS_V] = shiftAcross.velocity.toFloat()
                out[S_COMPACT] = compact.value.toFloat(); out[S_COMPACT_V] = compact.velocity.toFloat()
                props(out, STATE_SIZE)
            },
            step = ::step,
        )
        plan = Plan(tracks.copyOfRange(0, STATE_SIZE))
        player.play(Prop.SCALE_X, tracks[STATE_SIZE])
        player.play(Prop.SCALE_Y, tracks[STATE_SIZE + 1])
        player.play(Prop.TRANSLATION_X, tracks[STATE_SIZE + 2])
        player.play(Prop.TRANSLATION_Y, tracks[STATE_SIZE + 3])
        startGlowFade()
    }

    private fun cancelPlan() {
        plan = null
        stopGlowFade()
        player.cancelAll()
    }

    private var live = false
    private var lastFrameNanos = -1L
    private val frame = Choreographer.FrameCallback { now -> safe("bar frame") { onFrame(now) } }

    private fun startLive() {
        if (live) return
        live = true
        lastFrameNanos = -1L
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun stopLive() {
        if (!live) return
        live = false
        Choreographer.getInstance().removeFrameCallback(frame)
    }

    private fun onFrame(now: Long) {
        if (!live) return
        val dt = if (lastFrameNanos < 0) 0.0 else min((now - lastFrameNanos) / 1e9, 0.1)
        lastFrameNanos = now
        step(dt)
        applyNow()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private var glowFading = false
    private val glowFrame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            safe("bar glow") {
                bar.invalidate()
                if (glowFading && pressAmount() > 0.002f) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    glowFading = false
                }
            }
        }
    }

    private fun startGlowFade() {
        if (glowFading) return
        glowFading = true
        Choreographer.getInstance().postFrameCallback(glowFrame)
    }

    private fun stopGlowFade() {
        if (!glowFading) return
        glowFading = false
        Choreographer.getInstance().removeFrameCallback(glowFrame)
    }

    private companion object {
        const val PRESS_STIFFNESS = 500.0
        const val PRESS_DAMPING = 36.0
        const val SHIFT_STIFFNESS = 260.0
        const val SHIFT_DAMPING = 18.0
        const val COMPACT_STIFFNESS = 220.0
        const val COMPACT_DAMPING = 28.0

        const val S_PRESS = 0
        const val S_PRESS_V = 1
        const val S_SHIFT = 2
        const val S_SHIFT_V = 3
        const val S_ACROSS = 4
        const val S_ACROSS_V = 5
        const val S_COMPACT = 6
        const val S_COMPACT_V = 7
        const val STATE_SIZE = 8

        fun rubberBand(distance: Float, max: Float): Float {
            if (max <= 0f) return 0f
            val x = abs(distance) / max
            return sign(distance) * max * (1f - 1f / (x * 0.55f + 1f))
        }
    }
}
