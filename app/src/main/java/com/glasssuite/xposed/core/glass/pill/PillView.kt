package com.glasssuite.xposed.core.glass.pill

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/**
 * Rounded selection pill rendered inside the navigation bar's `ViewOverlay`
 * and animated on Android's `RenderThread` via [PillMotion].
 *
 * The pill is resized with scaleX/scaleY (so it can animate off the main thread),
 * including the adaptive per-tab widths used for WhatsApp. To keep the ends
 * circular instead of elliptical, the corner radii are compensated for the
 * current scale and the drawing is refreshed whenever the scale changes.
 */
@SuppressLint("ViewConstructor")
internal class PillView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var color: Int = 0
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun setScaleX(scaleX: Float) {
        val changed = scaleX != this.scaleX
        super.setScaleX(scaleX)
        if (changed) invalidate()
    }

    override fun setScaleY(scaleY: Float) {
        val changed = scaleY != this.scaleY
        super.setScaleY(scaleY)
        if (changed) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || color ushr 24 == 0) return
        val sx = abs(scaleX).coerceAtLeast(0.01f)
        val sy = abs(scaleY).coerceAtLeast(0.01f)
        // Radius as it should look on screen, mapped back into unscaled view space.
        val screenRadius = min(w * sx, h * sy) / 2f
        paint.color = color
        canvas.drawRoundRect(0f, 0f, w, h, screenRadius / sx, screenRadius / sy, paint)
    }
}
