package com.glasssuite.xposed.core.glass.pill

import android.animation.ValueAnimator
import android.graphics.Rect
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
import kotlin.math.exp
import kotlin.math.min

internal interface PillControl {
    val index: Int
    val isDragging: Boolean
    val usesRenderThread: Boolean
    fun animateTo(next: Int)
    fun startDrag()
    fun dragTo(position: Float)
    fun release(next: Int)
}

/**
 * Spring-physics selection pill controller supporting `RenderThread` playback,
 * velocity stretch/squash, and smooth per-tab adaptive width interpolation.
 */
internal class PillMotion(
    private val view: View,
    initialIndex: Int,
    renderThread: Boolean,
) : PillControl {

    private val player = PropertyPlayer(view, renderThread)
    override val usesRenderThread = renderThread && PropertyPlayer.RenderThread.available

    override var index = initialIndex
        private set

    override var isDragging = false
        private set

    var geometry: PillGeometry? = null
        private set

    private val travel = Spring.ios(TRAVEL_RESPONSE, TRAVEL_DAMPING).apply { reset(initialIndex.toDouble()) }
    private val liftAlong = Spring.ios(LIFT_RESPONSE, LIFT_DAMPING_ALONG)
    private val liftAcross = Spring.ios(LIFT_RESPONSE, LIFT_DAMPING_ACROSS)
    private var stretch = 0.0
    private var fingerTarget = 0.0

    private var plan: Plan? = null
    private val restRect = Rect()

    override fun animateTo(next: Int) {
        if (next == index && !isDragging) return
        if (!animationsEnabled()) {
            snapTo(next)
            return
        }
        loadCurrent()
        index = next
        travel.target = next.toDouble()
        lift(true)
        GlassLog.trace("pill -> $next from ${"%.2f".format(travel.value)}")
        play()
    }

    override fun startDrag() {
        loadCurrent()
        cancelPlan()
        isDragging = true
        fingerTarget = travel.value
        travel.velocity = 0.0
        lift(animationsEnabled())
        startLive()
    }

    override fun dragTo(position: Float) {
        if (isDragging) fingerTarget = position.toDouble()
    }

    override fun release(next: Int) {
        if (!isDragging) return
        isDragging = false
        stopLive()
        index = next
        if (!animationsEnabled()) {
            snapTo(next)
            return
        }
        travel.target = next.toDouble()
        play()
    }

    fun snapTo(target: Int) {
        stopLive()
        cancelPlan()
        isDragging = false
        index = target
        rest()
        applyLive()
    }

    fun isMoving(now: Long = SystemClock.uptimeMillis()) = isDragging || plan?.isActive(now) == true

    fun stop() {
        stopLive()
        cancelPlan()
    }

    fun updateGeometry(next: PillGeometry) {
        if (next.sameAs(geometry)) return
        geometry = next
        if (next.restRect(restRect)) {
            view.layout(restRect.left, restRect.top, restRect.right, restRect.bottom)
            view.pivotX = restRect.width() / 2f
            view.pivotY = restRect.height() / 2f
        }
        index = index.coerceIn(0, (next.count - 1).coerceAtLeast(0))
        when {
            isDragging -> applyLive()
            plan?.isActive() == true -> {
                loadCurrent()
                travel.target = index.toDouble()
                play()
            }
            else -> {
                rest()
                applyLive()
            }
        }
    }

    private fun loadCurrent() {
        if (isDragging) return
        val p = plan
        val now = SystemClock.uptimeMillis()
        if (p == null || !p.isActive(now)) {
            rest()
            return
        }
        travel.value = p.at(S_POS, now)
        travel.velocity = p.at(S_POS_V, now)
        liftAlong.value = p.at(S_LIFT_A, now)
        liftAlong.velocity = p.at(S_LIFT_A_V, now)
        liftAcross.value = p.at(S_LIFT_C, now)
        liftAcross.velocity = p.at(S_LIFT_C_V, now)
        stretch = p.at(S_STRETCH, now)
        lift(p.at(S_LIFT_TARGET, now) > 0.5)
    }

    private fun rest() {
        travel.reset(index.toDouble())
        liftAlong.reset(0.0)
        liftAcross.reset(0.0)
        stretch = 0.0
    }

    private fun lift(up: Boolean) {
        val target = if (up) 1.0 else 0.0
        liftAlong.target = target
        liftAcross.target = target
    }

    private fun step(dt: Double): Boolean {
        if (isDragging) {
            val before = travel.value
            travel.value += (fingerTarget - travel.value) * (1 - exp(-dt / FINGER_LAG))
            travel.target = travel.value
            travel.velocity = if (dt > 0) (travel.value - before) / dt else 0.0
        } else {
            travel.step(dt)
            if (abs(travel.target - travel.value) < LAND_DISTANCE) lift(false)
        }
        liftAlong.step(dt)
        liftAcross.step(dt)

        val g = geometry
        val speedDp = if (g == null) 0.0 else abs(travel.velocity) * g.stepPx / g.density
        val wanted = min(speedDp * STRETCH_PER_DP_S, MAX_STRETCH)
        stretch += (wanted - stretch) * (1 - exp(-dt / STRETCH_SMOOTHING))

        val settled = !isDragging &&
            travel.isAtRest &&
            liftAlong.isAtRest &&
            liftAcross.isAtRest &&
            liftAlong.target == 0.0 &&
            stretch < 0.0005
        if (settled) {
            travel.reset(travel.target)
            stretch = 0.0
        }
        return !settled
    }

    private fun props(out: FloatArray, offset: Int) {
        val g = geometry
        if (g == null) {
            out[offset] = 0f
            out[offset + 1] = 1f
            out[offset + 2] = 1f
            return
        }
        val k = g.liftFactor - 1f
        val adaptiveRatio = g.scaleRatioAt(travel.value)
        val rawAlong = (adaptiveRatio * (1 + k * liftAlong.value) * (1 + stretch)).toFloat()
        val maxAllowedAlong = (g.maxAlongBound - g.minAlongBound).coerceAtLeast(1f)
        val maxScaleAlong = if (g.baseAlong > 0f) (maxAllowedAlong / g.baseAlong).coerceAtLeast(0.25f) else 4f
        val clampedAlong = rawAlong.coerceIn(0.25f, maxScaleAlong)

        val renderedHalfAlong = 0.5f * g.baseAlong * clampedAlong
        val clampedCenter = g.centerAt(travel.value, renderedHalfAlong)

        val rawAcross = ((1 + k * liftAcross.value) * (1 - GlassParams.PILL_SQUASH * stretch)).toFloat()
        out[offset] = clampedCenter - g.firstCenter
        out[offset + 1] = clampedAlong
        out[offset + 2] = rawAcross.coerceIn(0.5f, g.maxScaleAcross)
    }

    private fun alongProp() = if (geometry?.vertical == true) Prop.TRANSLATION_Y else Prop.TRANSLATION_X
    private fun scaleAlong() = if (geometry?.vertical == true) Prop.SCALE_Y else Prop.SCALE_X
    private fun scaleAcross() = if (geometry?.vertical == true) Prop.SCALE_X else Prop.SCALE_Y

    private fun play() {
        if (geometry == null) {
            rest()
            applyLive()
            return
        }
        val tracks = Track.bake(
            STATE_SIZE + 3,
            sample = { out ->
                out[S_POS] = travel.value.toFloat()
                out[S_POS_V] = travel.velocity.toFloat()
                out[S_LIFT_A] = liftAlong.value.toFloat()
                out[S_LIFT_A_V] = liftAlong.velocity.toFloat()
                out[S_LIFT_C] = liftAcross.value.toFloat()
                out[S_LIFT_C_V] = liftAcross.velocity.toFloat()
                out[S_STRETCH] = stretch.toFloat()
                out[S_LIFT_TARGET] = liftAlong.target.toFloat()
                props(out, STATE_SIZE)
            },
            step = ::step,
        )
        plan = Plan(tracks.copyOfRange(0, STATE_SIZE))
        player.play(alongProp(), tracks[STATE_SIZE])
        player.play(scaleAlong(), tracks[STATE_SIZE + 1])
        player.play(scaleAcross(), tracks[STATE_SIZE + 2])
        rest()
    }

    private fun cancelPlan() {
        plan = null
        player.cancelAll()
    }

    private val buffer = FloatArray(3)

    private fun applyLive() {
        props(buffer, 0)
        player.set(alongProp(), buffer[0])
        player.set(scaleAlong(), buffer[1])
        player.set(scaleAcross(), buffer[2])
        player.set(if (alongProp() == Prop.TRANSLATION_X) Prop.TRANSLATION_Y else Prop.TRANSLATION_X, 0f)
    }

    private var live = false
    private var lastFrameNanos = -1L
    private val frame = Choreographer.FrameCallback { now -> safe("pill frame") { onFrame(now) } }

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
        val dt = if (lastFrameNanos < 0) 0.0 else min((now - lastFrameNanos) / 1e9, MAX_FRAME)
        lastFrameNanos = now
        step(dt)
        applyLive()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun animationsEnabled() = ValueAnimator.areAnimatorsEnabled()

    private companion object {
        const val TRAVEL_RESPONSE = 0.4
        const val TRAVEL_DAMPING = 0.85
        const val LIFT_RESPONSE = 0.3
        const val LIFT_DAMPING_ALONG = 0.55
        const val LIFT_DAMPING_ACROSS = 0.7

        const val LAND_DISTANCE = 0.12
        const val FINGER_LAG = 0.04
        const val STRETCH_PER_DP_S = 0.00006
        const val MAX_STRETCH = 0.12
        const val STRETCH_SMOOTHING = 0.06
        const val MAX_FRAME = 0.1

        const val S_POS = 0
        const val S_POS_V = 1
        const val S_LIFT_A = 2
        const val S_LIFT_A_V = 3
        const val S_LIFT_C = 4
        const val S_LIFT_C_V = 5
        const val S_STRETCH = 6
        const val S_LIFT_TARGET = 7
        const val STATE_SIZE = 8
    }
}
