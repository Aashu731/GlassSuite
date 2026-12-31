package com.glasssuite.xposed.core.glass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.glass.pill.PillControl
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Transparent touch overlay enabling pill scrubbing, haptic ticks, and smooth
 * `RenderThread` deferred tab taps while forwarding taps, long presses, and
 * double taps natively to the underlying navigation bar.
 *
 * Supports both direct sibling placement (`parent === bar.parent`) and ancestor
 * container placement (e.g. WhatsApp's `bottom_nav_container`).
 */
@SuppressLint("ViewConstructor")
internal class DragLayer(
    context: Context,
    private val bar: ViewGroup,
    private val tabs: List<View>,
    private val motion: PillControl,
    private val press: BarTransform?,
    private val vertical: Boolean = false,
    private val capsule: ((RectF) -> Boolean)? = null,
    private val isNoPillTab: (View) -> Boolean = { false },
) : View(context) {

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val hitRect = Rect()
    private val capsuleRect = RectF()
    private val inverse = Matrix()
    private val point = FloatArray(2)
    private val barOffset = FloatArray(2)

    private var tracking = false
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private var startIndex = 0
    private var lastHapticTab = 0

    private var pendingTap: Runnable? = null
    private var downAlongBar = 0f
    private var grabbed = false
    private var anchor = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(exactOrZero(widthMeasureSpec), exactOrZero(heightMeasureSpec))
    }

    private fun exactOrZero(spec: Int): Int =
        if (MeasureSpec.getMode(spec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(spec) else 0

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = try {
        handle(event)
    } catch (t: Throwable) {
        GlassLog.w("pill drag failed", t)
        tracking = false
        dragging = false
        false
    }

    private fun handle(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!bar.isShown || !overBar(event)) return false
                flushPendingTap()
                tracking = true
                dragging = false
                downX = event.x
                downY = event.y
                toBar(event.x, event.y)
                downAlongBar = if (vertical) point[1] else point[0]
                press?.down(point[0], point[1])
                forward(event)
            }

            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                toBar(event.x, event.y)
                press?.move(point[0], point[1], event.x - downX, event.y - downY)
                if (!dragging) {
                    val along = along(event)
                    val across = if (vertical) event.x - downX else event.y - downY
                    if (abs(along) > slop && abs(along) > abs(across) && tabs.size > 1) {
                        beginDrag(event)
                    } else {
                        forward(event)
                    }
                }
                if (dragging) dragTo(along(event))
            }

            MotionEvent.ACTION_UP -> {
                if (!tracking) return false
                tracking = false
                press?.up()
                when {
                    dragging -> endDrag(along(event))
                    !deferTap(event) -> forward(event)
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return false
                tracking = false
                press?.up()
                if (dragging) {
                    dragging = false
                    motion.release(startIndex)
                } else {
                    forward(event)
                }
            }

            else -> if (tracking && !dragging) forward(event)
        }
        return true
    }

    private fun beginDrag(event: MotionEvent) {
        dragging = true
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        forward(cancel)
        cancel.recycle()
        parent?.requestDisallowInterceptTouchEvent(true)
        startIndex = motion.index
        val finger = tabPosition(downAlongBar).coerceIn(0f, tabs.lastIndex.toFloat())
        grabbed = abs(finger - startIndex) > GRAB_DISTANCE
        anchor = if (grabbed) finger else startIndex.toFloat()
        lastHapticTab = anchor.roundToInt()
        motion.startDrag()
        if (grabbed) motion.dragTo(anchor)
    }

    private fun dragPosition(rawDx: Float): Float {
        val step = tabStep()
        if (step <= 0f) return anchor
        val raw = anchor + rawDx * direction() / step
        val last = tabs.lastIndex.toFloat()
        return when {
            raw < 0f -> raw * EDGE_RESISTANCE
            raw > last -> last + (raw - last) * EDGE_RESISTANCE
            else -> raw
        }
    }

    private fun dragTo(rawDx: Float) {
        val position = dragPosition(rawDx)
        motion.dragTo(position)

        val approximateTab = position.coerceIn(0f, tabs.lastIndex.toFloat()).roundToInt()
        if (approximateTab != lastHapticTab) {
            bar.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            lastHapticTab = approximateTab
        }
    }

    private fun endDrag(rawDx: Float) {
        dragging = false
        val newIndex = if (grabbed) {
            dragPosition(rawDx).roundToInt()
        } else {
            val step = tabStep()
            val ratio = if (step > 0f) rawDx * direction() / step else 0f
            val shift = when {
                ratio > SWITCH_THRESHOLD -> maxOf(1, ratio.roundToInt())
                ratio < -SWITCH_THRESHOLD -> minOf(-1, ratio.roundToInt())
                else -> 0
            }
            startIndex + shift
        }.coerceIn(0, tabs.lastIndex)
        if (isNoPillTab(tabs[newIndex])) {
            motion.release(startIndex)
            scheduleTap(tabs[newIndex], 0L)
            return
        }
        motion.release(newIndex)
        if (newIndex == startIndex) return
        scheduleTap(tabs[newIndex], 0L)
    }

    private fun tabLeftInBar(tab: View): Float {
        var ox = 0f
        var cur: View? = tab
        while (cur != null && cur !== bar) {
            ox += cur.left
            cur = cur.parent as? View
        }
        return ox
    }

    private fun tabTopInBar(tab: View): Float {
        var oy = 0f
        var cur: View? = tab
        while (cur != null && cur !== bar) {
            oy += cur.top
            cur = cur.parent as? View
        }
        return oy
    }

    private fun tabPosition(along: Float): Float {
        val step = tabStep()
        if (step <= 0f || tabs.isEmpty()) return 0f
        val first = tabs[0]
        val center = if (vertical) tabTopInBar(first) + first.height / 2f else tabLeftInBar(first) + first.width / 2f
        return (along - center) / step * direction()
    }

    private fun deferTap(event: MotionEvent): Boolean {
        val delay = GlassParams.TAB_SWITCH_DELAY_MS
        val offThread = motion.usesRenderThread
        if (!offThread && delay <= 0L) return false
        if (event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) return false
        toBar(event.x, event.y)
        val index = tabAt(point[0], point[1]) ?: return false
        if (index == motion.index) return false
        if (isNoPillTab(tabs[index])) return false

        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        forward(cancel)
        cancel.recycle()
        motion.animateTo(index)
        scheduleTap(tabs[index], if (offThread) 0L else delay)
        return true
    }

    private fun scheduleTap(tab: View, delay: Long) {
        flushPendingTap()
        val tap = object : Runnable {
            override fun run() {
                if (pendingTap !== this) return
                pendingTap = null
                safe("deferred tap") { if (bar.isShown) tapTab(tab) }
            }
        }
        pendingTap = tap
        if (delay <= 0L && motion.usesRenderThread) {
            bar.viewTreeObserver.registerFrameCommitCallback { post(tap) }
            bar.invalidate()
        } else {
            postDelayed(tap, delay)
        }
    }

    private fun flushPendingTap() {
        val tap = pendingTap ?: return
        removeCallbacks(tap)
        tap.run()
    }

    override fun onDetachedFromWindow() {
        pendingTap?.let(::removeCallbacks)
        pendingTap = null
        super.onDetachedFromWindow()
    }

    private fun tabAt(x: Float, y: Float): Int? {
        val index = tabs.indexOfFirst { tab ->
            if (tab.visibility != VISIBLE) {
                false
            } else {
                val tx = tabLeftInBar(tab)
                val ty = tabTopInBar(tab)
                x >= tx && x < tx + tab.width && y >= ty && y < ty + tab.height
            }
        }
        return index.takeIf { it >= 0 }
    }

    private fun tapTab(tab: View) {
        val x = tabLeftInBar(tab) + tab.width / 2f
        val y = tabTopInBar(tab) + tab.height / 2f
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, x, y, 0)
        bar.dispatchTouchEvent(down)
        bar.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    /** Computes `bar`'s untransformed offset inside `this.parent`. */
    private fun resolveBarOffsetInMyParent() {
        val myParent = parent as? View
        var ox = 0f
        var oy = 0f
        var cur: View? = bar
        while (cur != null && cur !== myParent) {
            ox += cur.left
            oy += cur.top
            if (cur !== bar) {
                ox += cur.translationX
                oy += cur.translationY
            }
            cur = cur.parent as? View
        }
        barOffset[0] = ox
        barOffset[1] = oy
    }

    private fun forward(event: MotionEvent) {
        resolveBarOffsetInMyParent()
        val copy = MotionEvent.obtain(event)
        copy.offsetLocation(left - barOffset[0], top - barOffset[1])
        if (!bar.matrix.isIdentity) {
            bar.matrix.invert(inverse)
            copy.transform(inverse)
        }
        bar.dispatchTouchEvent(copy)
        copy.recycle()
    }

    private fun toBar(x: Float, y: Float) {
        resolveBarOffsetInMyParent()
        point[0] = x + left - barOffset[0]
        point[1] = y + top - barOffset[1]
        if (!bar.matrix.isIdentity) {
            bar.matrix.invert(inverse)
            inverse.mapPoints(point)
        }
    }

    private fun overBar(event: MotionEvent): Boolean {
        toBar(event.x, event.y)
        val bx = point[0]
        val by = point[1]
        if (bx < 0f || bx >= bar.width || by < 0f || by >= bar.height) {
            // Also check transformed hit rect when bar is shifted/scaled
            if (parent === bar.parent) {
                bar.getHitRect(hitRect)
                if (!hitRect.contains((event.x + left).toInt(), (event.y + top).toInt())) return false
            } else {
                return false
            }
        }
        if (!vertical) {
            val shape = capsule ?: return true
            if (!shape(capsuleRect)) return true
            return capsuleRect.contains(bx, by)
        }
        if (tabs.isEmpty()) return true
        return by >= tabs.first().top - slop && by <= tabs.last().bottom + slop
    }

    private fun along(event: MotionEvent): Float =
        if (vertical) event.y - downY else event.x - downX

    private fun tabStep(): Float = when {
        tabs.size < 2 -> 0f
        vertical -> abs((tabs[1].top + tabs[1].height / 2f) - (tabs[0].top + tabs[0].height / 2f))
        else -> abs((tabs[1].left + tabs[1].width / 2f) - (tabs[0].left + tabs[0].width / 2f))
    }

    private fun direction() = if (!vertical && bar.layoutDirection == LAYOUT_DIRECTION_RTL) -1f else 1f

    private companion object {
        const val SWITCH_THRESHOLD = 0.3f
        const val EDGE_RESISTANCE = 0.33f
        const val GRAB_DISTANCE = 0.5f
    }
}
