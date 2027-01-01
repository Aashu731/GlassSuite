package com.glasssuite.xposed.core.glass

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.os.Trace
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.settings.GlassParams
import com.glasssuite.xposed.core.settings.Settings
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Shared liquid-glass capsule drawable used by Instagram, WhatsApp, and the live preview.
 *
 * Captures the `RenderNode`s of views behind the bar at reduced resolution and runs them
 * through a `RenderEffect` chain: Gaussian blur → color saturation → AGSL refraction/dispersion.
 */
internal class CapsuleDrawable(
    private val bar: View,
    private val sources: () -> List<View>,
    private val themeColor: () -> Int,
    private val transform: BarTransform?,
    private val shape: (RectF) -> Boolean,
    /**
     * Optional coordinate anchor when [bar] is nested deeper inside a wrapper container
     * than the sibling [sources] (e.g. WhatsApp's `bottom_nav_container`).
     * Defaults to [bar] itself when [bar] and [sources] share the same parent.
     */
    private val anchorView: () -> View = { bar },
) : Drawable() {

    private val density = bar.resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val backdrop = RenderNode("glasssuite-capsule")
    private val lensShader = RuntimeShader(Shaders.REFRACTION_DISPERSION)
    private val rim = GlassRim(density)
    private val tintPaint = Paint()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barMatrix = Matrix()
    private val barInverse = Matrix()

    private val capsule = RectF()
    private val localPath = Path()
    private val barLoc = IntArray(2)
    private val parentLoc = IntArray(2)

    private var effectW = -1
    private var effectH = -1
    private var effectVersion = -1
    private var scale = GlassParams.CAPSULE_RESOLUTION_SCALE

    private var failed = false

    private val recordedRect = RectF()
    private val recordedMatrix = Matrix()
    private val recordedSources = ArrayList<View>()
    private var recordedColor = 0
    private var recordedVersion = -1
    private var recordedOffsetX = Float.NaN
    private var recordedOffsetY = Float.NaN
    private var lastFallbackRecordMs = 0L
    private var fallbackTexturesDrawn = 0
    private val sourceClipRect = RectF()

    fun capsuleRect(out: RectF): Boolean = shape(out) && out.width() > 0f && out.height() > 0f

    fun updateBackdrop() {
        if (failed) return
        val views = sources()
        if (views.isEmpty()) return
        try {
            Trace.beginSection("GlassSuite:backdrop")
            record(views)
        } catch (t: Throwable) {
            failed = true
            GlassLog.w("capsule failed to capture backdrop; falling back to translucent tint", t)
            invalidateSelf()
        } finally {
            Trace.endSection()
        }
    }

    private fun computeOffsetInSourceParent(views: List<View>): Pair<Float, Float> {
        val anchor = anchorView()
        val firstParent = views.firstOrNull()?.parent as? View
        if (anchor === bar && bar.parent === firstParent) {
            return bar.left.toFloat() to bar.top.toFloat()
        }
        if (firstParent != null) {
            // Compute untransformed offset of `bar` relative to `firstParent`
            var ox = 0f
            var oy = 0f
            var cur: View? = bar
            while (cur != null && cur !== firstParent) {
                ox += cur.left
                oy += cur.top
                if (cur !== bar) {
                    ox += cur.translationX
                    oy += cur.translationY
                }
                cur = cur.parent as? View
            }
            if (cur === firstParent) return ox to oy
            bar.getLocationInWindow(barLoc)
            firstParent.getLocationInWindow(parentLoc)
            return (barLoc[0] - parentLoc[0]).toFloat() to (barLoc[1] - parentLoc[1]).toFloat()
        }
        return bar.left.toFloat() to bar.top.toFloat()
    }

    private fun record(views: List<View>) {
        if (!capsuleRect(capsule)) return
        if (transform != null) transform.matrix(barMatrix) else barMatrix.set(bar.matrix)
        val color = themeColor()
        val version = Settings.version
        val (offsetX, offsetY) = computeOffsetInSourceParent(views)

        val sameParams = backdrop.hasDisplayList() &&
            capsule == recordedRect &&
            barMatrix == recordedMatrix &&
            color == recordedColor &&
            version == recordedVersion &&
            offsetX == recordedOffsetX &&
            offsetY == recordedOffsetY &&
            views == recordedSources

        if (effectVersion != version) scale = GlassParams.CAPSULE_RESOLUTION_SCALE
        val w = ceil(capsule.width() * scale).toInt().coerceAtLeast(1)
        val h = ceil(capsule.height() * scale).toInt().coerceAtLeast(1)

        if (ViewNodes.available && sameParams) {
            return
        }
        val now = SystemClock.uptimeMillis()
        // When View.mRenderNode is hidden-API restricted (Android 13-16), cap CPU/fallback subtree
        // recording unconditionally to ~30 Hz (even during spring press/compact animations!) so
        // scrolling heavy timelines or multi-video grids always runs at 120 FPS.
        if (!ViewNodes.available &&
            backdrop.hasDisplayList() &&
            w == effectW &&
            h == effectH &&
            version == recordedVersion &&
            color == recordedColor &&
            (sameParams || (now - lastFallbackRecordMs) < FALLBACK_MIN_INTERVAL_MS)
        ) {
            if (!sameParams || (now - lastFallbackRecordMs) < FALLBACK_IDLE_INTERVAL_MS) {
                return
            }
        }

        // Compute capsule bounds mapped into `firstParent` coordinates so fallback drawing
        // clips and skips 95%+ of off-capsule views (such as top 2x2 ad cards and headers)!
        sourceClipRect.set(capsule)
        barMatrix.mapRect(sourceClipRect)
        sourceClipRect.offset(offsetX, offsetY)
        sourceClipRect.inset(-dp(12f), -dp(12f))

        backdrop.setPosition(0, 0, w, h)
        val rec = backdrop.beginRecording(w, h)
        try {
            rec.drawColor(color)
            rec.scale(scale, scale)
            rec.translate(-capsule.left, -capsule.top)
            barMatrix.invert(barInverse)
            rec.concat(barInverse)
            rec.translate(-offsetX, -offsetY)
            rec.clipRect(sourceClipRect)
            fallbackTexturesDrawn = 0
            for (view in views) {
                val node = ViewNodes.of(view)
                if (node != null) {
                    rec.drawRenderNode(node)
                } else {
                    drawIntersectingSubtree(rec, view, 0f, 0f, 0)
                    lastFallbackRecordMs = now
                }
            }
        } finally {
            backdrop.endRecording()
        }
        recordedRect.set(capsule)
        recordedMatrix.set(barMatrix)
        recordedColor = color
        recordedVersion = version
        recordedOffsetX = offsetX
        recordedOffsetY = offsetY
        recordedSources.clear()
        recordedSources.addAll(views)
        if (w != effectW || h != effectH || effectVersion != version) {
            backdrop.setRenderEffect(effectFor(w, h))
            effectW = w
            effectH = h
            effectVersion = version
        }
    }

    private fun effectFor(w: Int, h: Int): RenderEffect {
        val blurPx = dp(GlassParams.CAPSULE_BLUR_DP) * scale
        var effect = if (blurPx > 0f) {
            RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
        } else {
            RenderEffect.createOffsetEffect(0f, 0f)
        }
        val saturation = ColorMatrix().apply { setSaturation(GlassParams.CAPSULE_SATURATION) }
        effect = RenderEffect.createChainEffect(
            RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(saturation)),
            effect,
        )
        val radius = minOf(w, h) / 2f
        lensShader.apply {
            setFloatUniform("size", w.toFloat(), h.toFloat())
            setFloatUniform("offset", 0f, 0f)
            setFloatUniform("cornerRadii", floatArrayOf(radius, radius, radius, radius))
            setFloatUniform("refractionHeight", dp(GlassParams.CAPSULE_LENS_HEIGHT_DP) * scale)
            setFloatUniform("refractionAmount", -dp(GlassParams.CAPSULE_LENS_AMOUNT_DP) * scale)
            setFloatUniform("depthEffect", 1f)
            setFloatUniform("chromaticAberration", if (GlassParams.CHROMATIC_ABERRATION) 1f else 0f)
        }
        return RenderEffect.createChainEffect(
            RenderEffect.createRuntimeShaderEffect(lensShader, "content"),
            effect,
        )
    }

    override fun draw(canvas: Canvas) {
        if (!capsuleRect(capsule)) return
        val w = capsule.width()
        val h = capsule.height()
        val radius = minOf(w, h) / 2f
        localPath.rewind()
        localPath.addRoundRect(0f, 0f, w, h, radius, radius, Path.Direction.CW)

        val color = themeColor()
        val dark = Theme.isDark(color)
        canvas.save()
        canvas.translate(capsule.left, capsule.top)
        canvas.clipPath(localPath)
        if (failed || !canvas.isHardwareAccelerated) {
            canvas.drawColor(color)
        } else {
            if (sources().isNotEmpty() && effectW > 0) {
                canvas.save()
                canvas.scale(1f / scale, 1f / scale)
                canvas.drawRenderNode(backdrop)
                canvas.restore()
            } else {
                canvas.drawColor(color)
            }
            tintPaint.color = if (dark) 0xFF121212.toInt() else 0xFFFAFAFA.toInt()
            val tintAlpha = if (dark) GlassParams.CAPSULE_TINT_ALPHA else GlassParams.CAPSULE_TINT_ALPHA_LIGHT
            tintPaint.alpha = (tintAlpha * 255).roundToInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w, h, tintPaint)
            drawGlow(canvas)
            // Specular highlight first, then crisp outer hairline on top so light mode stays sharp.
            rim.draw(canvas, localPath, w, h, radius, GlassParams.RIM_ALPHA)
            rim.drawEdge(canvas, localPath, GlassParams.CAPSULE_EDGE_ALPHA, dark)
        }
        canvas.restore()
    }

    private fun drawGlow(canvas: Canvas) {
        val t = transform ?: return
        val alpha = GlassParams.PRESS_GLOW_ALPHA * t.pressAmount()
        if (alpha <= 0.001f) return
        glowPaint.shader = RadialGradient(
            t.touchX - capsule.left,
            t.touchY - capsule.top,
            dp(GlassParams.PRESS_GLOW_RADIUS_DP),
            Color.argb((alpha * 255).roundToInt().coerceIn(0, 255), 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawPaint(glowPaint)
    }

    /**
     * Culls off-capsule branches all the way down to depth 24 before calling `View.draw` when
     * `View.mRenderNode` is unavailable, preventing full-screen 12-level hierarchies (like
     * Instagram's `ClipsViewerFragment` / 4-ad grids) from ever dumping off-capsule views or
     * multiple hardware video `TextureView` decoders onto the UI thread.
     */
    private fun drawIntersectingSubtree(
        rec: Canvas,
        view: View,
        parentX: Float,
        parentY: Float,
        depth: Int,
    ) {
        if (view.visibility != View.VISIBLE || view.alpha <= 0.005f || view.width <= 0 || view.height <= 0) return
        // SurfaceView.draw only punches a PorterDuff.CLEAR hole (compositor VideoBlur handles SurfaceViews).
        if (view is SurfaceView) return

        val vx = parentX + view.left + view.translationX
        val vy = parentY + view.top + view.translationY
        val vw = view.width * view.scaleX
        val vh = view.height * view.scaleY
        val intersects = vx + vw > sourceClipRect.left &&
            vx < sourceClipRect.right &&
            vy + vh > sourceClipRect.top &&
            vy < sourceClipRect.bottom

        if (view is ViewGroup && depth < 24 && view.scaleX == 1f && view.scaleY == 1f) {
            if (!intersects && view.clipChildren) return
            val sx = view.scrollX
            val sy = view.scrollY
            rec.save()
            rec.translate(view.left + view.translationX, view.top + view.translationY)
            view.background?.let { bg ->
                if (intersects) bg.draw(rec)
            }
            if (sx != 0 || sy != 0) {
                rec.translate(-sx.toFloat(), -sy.toFloat())
            }
            val childParentX = vx - sx
            val childParentY = vy - sy
            for (i in 0 until view.childCount) {
                view.getChildAt(i)?.let { child ->
                    drawIntersectingSubtree(rec, child, childParentX, childParentY, depth + 1)
                }
            }
            rec.restore()
            return
        }

        if (!intersects) return
        if (view is TextureView) {
            // Never sample > 1 hardware video TextureView per pass (prevents multi-video ad grid GPU stalls).
            if (fallbackTexturesDrawn >= 1) return
            fallbackTexturesDrawn++
        }
        rec.save()
        rec.translate(view.left + view.translationX, view.top + view.translationY)
        view.draw(rec)
        rec.restore()
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val FALLBACK_MIN_INTERVAL_MS = 34L
        const val FALLBACK_IDLE_INTERVAL_MS = 48L
    }
}

internal object ViewNodes {
    private val nodeField = runCatching {
        View::class.java.getDeclaredField("mRenderNode").apply { isAccessible = true }
    }.onFailure { t ->
        GlassLog.wOnce("ViewNodes.mRenderNode", "View.mRenderNode inaccessible; falling back to View.draw", t)
    }.getOrNull()

    val available: Boolean get() = nodeField != null

    fun of(view: View): RenderNode? = runCatching {
        nodeField?.get(view) as? RenderNode
    }.getOrNull()
}
