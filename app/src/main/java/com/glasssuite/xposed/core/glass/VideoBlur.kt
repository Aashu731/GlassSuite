package com.glasssuite.xposed.core.glass

import android.graphics.Rect
import android.graphics.RectF
import android.view.AttachedSurfaceControl
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.View
import com.glasssuite.xposed.core.GlassLog
import com.glasssuite.xposed.core.safe
import com.glasssuite.xposed.core.settings.GlassParams
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Applies compositor-level background blur over `SurfaceView` video layers
 * passing underneath the glass capsule.
 */
internal class VideoBlur(
    private val bar: View,
    private val capsuleInWindow: (RectF) -> Boolean,
) {

    private class Layer(val parent: SurfaceControl, val child: SurfaceControl) {
        val crop = Rect()
        var visible = false
        var blurRadius = -1
    }

    private val layers = WeakHashMap<SurfaceView, Layer>()
    private val density = bar.resources.displayMetrics.density

    private val capsuleWindow = RectF()
    private val crop = Rect()
    private val loc = IntArray(2)

    private var failed = false

    fun update() {
        if (failed || !Hidden.available) return
        try {
            updateLayers()
        } catch (t: Throwable) {
            failed = true
            GlassLog.w("video blur failed; disabling compositor blur", t)
            release()
        }
    }

    /**
     * Immediately hides active compositor blur layers in O(1) without scanning SurfaceViews
     * (used when a multi-video 2x2 ad grid page is on screen).
     */
    fun suspend() {
        if (failed || !Hidden.available || layers.isEmpty()) return
        val root = bar.rootSurfaceControl ?: return
        runCatching { hideAll(root) }
    }

    /**
     * Scales compositor video blur directly with [GlassParams.CAPSULE_BLUR_DP] so
     * low/zero backdrop blur stays clear and see-through over videos too.
     */
    private fun effectiveVideoBlurPx(): Int {
        val backdropDp = GlassParams.CAPSULE_BLUR_DP
        val videoCapDp = GlassParams.VIDEO_BLUR_RADIUS_DP
        if (backdropDp <= 0.4f || videoCapDp <= 0f) return 0
        val scaledDp = backdropDp * (videoCapDp / 8f)
        return (scaledDp * density).roundToInt()
    }

    private fun updateLayers() {
        val alive = Registry.surfaces()
        if (alive.isEmpty() && layers.isEmpty()) return
        layers.keys.filter { it !in alive }.forEach { sv -> layers.remove(sv)?.let(::release) }

        val root = bar.rootSurfaceControl ?: return
        val blur = effectiveVideoBlurPx()
        if (blur <= 0 || !locateCapsule()) {
            hideAll(root)
            return
        }
        val radius = capsuleWindow.height() / 2f

        // Pre-filter active SurfaceViews overlapping the capsule. When 2+ video tiles overlap the dock
        // simultaneously (e.g. Instagram's 2x2 4-ad grid!), skip multi-surface compositor blur layers so
        // SurfaceFlinger never falls back from HWComposer overlays to slow multi-pass GPU composition.
        var activeTarget: SurfaceView? = null
        var activeParent: SurfaceControl? = null
        var overlapCount = 0
        for (sv in alive) {
            val parent = sv.surfaceControl?.takeIf {
                it.isValid && sv.isShown && sv.width > 0 && sv.height > 0 && sv.rootSurfaceControl === root
            } ?: continue
            sv.getLocationInWindow(loc)
            val (sx, sy) = scaleOf(sv)
            val l = ((capsuleWindow.left - loc[0]) / sx).roundToInt() and -2
            val t = ((capsuleWindow.top - loc[1]) / sy).roundToInt() and -2
            val r = ((capsuleWindow.right - loc[0]) / sx).roundToInt() and -2
            val b = ((capsuleWindow.bottom - loc[1]) / sy).roundToInt() and -2
            if (r > 0 && l < sv.width && b > 0 && t < sv.height) {
                overlapCount++
                if (overlapCount > 1) break
                activeTarget = sv
                activeParent = parent
                crop.set(l, t, r, b)
            }
        }

        if (overlapCount != 1 || activeTarget == null || activeParent == null) {
            hideAll(root)
            return
        }

        var pending: SurfaceControl.Transaction? = null
        fun t() = pending ?: SurfaceControl.Transaction().also { pending = it }
        for ((sv, existing) in layers) {
            if (sv !== activeTarget && existing.visible) {
                t().setVisibility(existing.child, false)
                existing.visible = false
            }
        }

        var layer = layers[activeTarget]
        if (layer == null || layer.parent !== activeParent) {
            layer?.let { release(it) }
            layer = Layer(activeParent, Hidden.createEffectLayer(activeParent))
            layers[activeTarget] = layer
        }
        if (!layer.visible || crop != layer.crop || layer.blurRadius != blur) {
            val (_, sy) = scaleOf(activeTarget)
            t().setCrop(layer.child, crop)
            t().setLayer(layer.child, 1)
            Hidden.setCornerRadius(t(), layer.child, radius / sy)
            Hidden.setBackgroundBlurRadius(t(), layer.child, blur)
            t().setVisibility(layer.child, true)
            layer.crop.set(crop)
            layer.blurRadius = blur
            layer.visible = true
        }
        pending?.let(root::applyTransactionOnDraw)
    }

    private fun scaleOf(view: View): Pair<Float, Float> {
        var sx = 1f
        var sy = 1f
        var v: Any? = view
        while (v is View) {
            sx *= v.scaleX
            sy *= v.scaleY
            v = v.parent
        }
        return sx to sy
    }

    fun release() {
        layers.values.forEach(::release)
        layers.clear()
    }

    private fun release(layer: Layer) {
        safe("releasing blur layer") {
            SurfaceControl.Transaction().reparent(layer.child, null).apply()
            layer.child.release()
        }
    }

    private fun hideAll(root: AttachedSurfaceControl) {
        val visible = layers.values.filter { it.visible }
        if (visible.isEmpty()) return
        val t = SurfaceControl.Transaction()
        visible.forEach {
            t.setVisibility(it.child, false)
            it.visible = false
        }
        root.applyTransactionOnDraw(t)
    }

    private fun locateCapsule(): Boolean = bar.isShown && capsuleInWindow(capsuleWindow) && !capsuleWindow.isEmpty

    object Registry {
        private val attached = WeakHashMap<SurfaceView, Unit>()

        fun attached(sv: SurfaceView) {
            attached[sv] = Unit
        }

        fun detached(sv: SurfaceView) {
            attached.remove(sv)
        }

        fun surfaces(): List<SurfaceView> = attached.keys.toList()
    }

    private object Hidden {
        private val setEffectLayer: Method? = find(SurfaceControl.Builder::class.java, "setEffectLayer")
        private val setBlur: Method? = find(
            SurfaceControl.Transaction::class.java,
            "setBackgroundBlurRadius",
            SurfaceControl::class.java,
            Int::class.javaPrimitiveType!!,
        )
        private val setCorner: Method? = find(
            SurfaceControl.Transaction::class.java,
            "setCornerRadius",
            SurfaceControl::class.java,
            Float::class.javaPrimitiveType!!,
        )

        val available = (setEffectLayer != null && setBlur != null && setCorner != null).also {
            GlassLog.i("video blur: ${if (it) "available" else "NOT available"}")
        }

        fun createEffectLayer(parent: SurfaceControl): SurfaceControl {
            val builder = SurfaceControl.Builder().setName("glasssuite-video-blur").setParent(parent)
            setEffectLayer!!.invoke(builder)
            return builder.build()
        }

        fun setBackgroundBlurRadius(t: SurfaceControl.Transaction, sc: SurfaceControl, radius: Int) {
            setBlur!!.invoke(t, sc, radius)
        }

        fun setCornerRadius(t: SurfaceControl.Transaction, sc: SurfaceControl, radius: Float) {
            setCorner!!.invoke(t, sc, radius)
        }

        private fun find(cls: Class<*>, name: String, vararg params: Class<*>): Method? = runCatching {
            cls.getDeclaredMethod(name, *params).apply { isAccessible = true }
        }.getOrNull()
    }
}
