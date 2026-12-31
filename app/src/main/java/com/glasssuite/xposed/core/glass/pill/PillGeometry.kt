package com.glasssuite.xposed.core.glass.pill

import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import com.glasssuite.xposed.core.settings.GlassParams
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Immutable tab geometry for the selection pill, computed in [bar] coordinates
 * (even when tabs are nested inside a child `MenuView`) and bounded strictly
 * inside the floating glass capsule so swiping never clips or pokes outside.
 */
internal class PillGeometry(
    private val centers: FloatArray,
    private val pillLengths: FloatArray,
    private val acrossStart: Float,
    private val acrossEnd: Float,
    private val alongBoundMin: Float,
    private val alongBoundMax: Float,
    private val liftPx: Float,
    val maxScaleAcross: Float,
    val vertical: Boolean,
    val density: Float,
) {
    val count: Int get() = centers.size

    val baseAlong: Float =
        if (pillLengths.isEmpty()) 0f else pillLengths.average().toFloat().coerceAtLeast(1f)

    val firstCenter: Float get() = if (centers.isEmpty()) 0f else centers[0]

    val minAlongBound: Float get() = alongBoundMin
    val maxAlongBound: Float get() = alongBoundMax

    val stepPx: Float get() = if (count < 2) 0f else abs(centers[1] - centers[0])

    val liftFactor: Float
        get() {
            val across = acrossEnd - acrossStart
            return if (across <= 0f) 1f else (across + liftPx) / across
        }

    fun rawCenterAt(pos: Double): Float {
        if (count == 0) return 0f
        if (count == 1) return centers[0]
        val last = count - 1
        return when {
            pos < 0.0 -> centers[0] + (pos * (centers[1] - centers[0])).toFloat()
            pos > last.toDouble() -> centers[last] + ((pos - last) * (centers[last] - centers[last - 1])).toFloat()
            else -> {
                val a = floor(pos).toInt().coerceAtMost(count - 2)
                val f = (pos - a).toFloat()
                centers[a] + (centers[a + 1] - centers[a]) * f
            }
        }
    }

    fun centerAt(pos: Double, renderedHalfAlong: Float = lengthAt(pos) * 0.5f): Float {
        if (count == 0) return 0f
        val rawCenter = rawCenterAt(pos)
        // Keep the full rounded pill (including travel lift + velocity stretch) strictly inside the capsule.
        val minCenter = alongBoundMin + renderedHalfAlong
        val maxCenter = alongBoundMax - renderedHalfAlong
        return if (maxCenter >= minCenter) rawCenter.coerceIn(minCenter, maxCenter) else (alongBoundMin + alongBoundMax) * 0.5f
    }

    fun lengthAt(pos: Double): Float {
        if (count == 0) return baseAlong
        if (count == 1) return pillLengths[0]
        val p = pos.coerceIn(0.0, (count - 1).toDouble())
        val a = floor(p).toInt().coerceAtMost(count - 2)
        val f = (p - a).toFloat()
        return pillLengths[a] + (pillLengths[a + 1] - pillLengths[a]) * f
    }

    fun scaleRatioAt(pos: Double): Float =
        if (baseAlong <= 0f) 1f else (lengthAt(pos) / baseAlong).coerceAtLeast(0.25f)

    fun offsetAt(pos: Double): Float = if (count == 0) 0f else centerAt(pos) - centers[0]

    fun restRect(out: Rect): Boolean {
        if (count == 0 || baseAlong <= 0f || acrossEnd <= acrossStart) return false
        val a0 = (centers[0] - baseAlong / 2f).roundToInt()
        val a1 = (centers[0] + baseAlong / 2f).roundToInt()
        val c0 = acrossStart.roundToInt()
        val c1 = acrossEnd.roundToInt()
        if (vertical) out.set(c0, a0, c1, a1) else out.set(a0, c0, a1, c1)
        return true
    }

    fun sameAs(other: PillGeometry?): Boolean =
        other != null &&
            other.vertical == vertical &&
            other.acrossStart == acrossStart &&
            other.acrossEnd == acrossEnd &&
            other.alongBoundMin == alongBoundMin &&
            other.alongBoundMax == alongBoundMax &&
            other.liftPx == liftPx &&
            other.maxScaleAcross == maxScaleAcross &&
            other.centers.contentEquals(centers) &&
            other.pillLengths.contentEquals(pillLengths)

    companion object {
        private const val ADAPTIVE_PAD_H_DP = 13f
        private const val ADAPTIVE_MIN_WIDTH_DP = 68f
        private const val MIN_RIM_CLEARANCE_DP = 2.5f

        private fun offsetInAncestor(ancestor: View, child: View, vertical: Boolean): Float {
            var sum = 0f
            var cur: View? = child
            while (cur != null && cur !== ancestor) {
                sum += if (vertical) cur.top else cur.left
                cur = cur.parent as? View
            }
            return sum
        }

        fun of(
            bar: View,
            tabs: List<View>,
            vertical: Boolean,
            capsule: RectF,
            measuredContentWidths: FloatArray? = null,
        ): PillGeometry {
            val density = bar.resources.displayMetrics.density
            fun dp(v: Float) = v * density

            val minClearance = dp(MIN_RIM_CLEARANCE_DP)
            val insetAlong = if (vertical) dp(GlassParams.PILL_INSET_V_DP) else dp(GlassParams.PILL_INSET_H_DP)
            val centers = FloatArray(tabs.size) { i ->
                val t = tabs[i]
                val start = offsetInAncestor(bar, t, vertical)
                start + (if (vertical) t.height else t.width) / 2f
            }

            val pillLengths = FloatArray(tabs.size) { i ->
                val t = tabs[i]
                val slotSize = (if (vertical) t.height else t.width).toFloat()
                val defaultLength = (slotSize - 2f * insetAlong).coerceAtLeast(1f)
                val contentW = measuredContentWidths?.getOrNull(i)?.takeIf { !vertical && it > 0f }
                if (contentW == null) {
                    defaultLength
                } else {
                    val desired = (contentW + 2f * dp(ADAPTIVE_PAD_H_DP)).coerceAtLeast(dp(ADAPTIVE_MIN_WIDTH_DP))
                    val center = centers[i]
                    val leftRoom = (center - (capsule.left + insetAlong)).coerceAtLeast(dp(26f))
                    val rightRoom = ((capsule.right - insetAlong) - center).coerceAtLeast(dp(26f))
                    val maxShoulderSpan = 2f * minOf(leftRoom, rightRoom)
                    val maxNeighborSpan = (slotSize * 1.48f - insetAlong).coerceAtLeast(defaultLength)
                    desired.coerceAtMost(minOf(maxShoulderSpan, maxNeighborSpan)).coerceAtLeast(1f)
                }
            }

            return if (vertical) {
                val inset = dp(GlassParams.RAIL_PILL_INSET_H_DP)
                val acrossStart = inset
                val acrossEnd = bar.width - inset
                val across = (acrossEnd - acrossStart).coerceAtLeast(1f)
                val maxAcross = (bar.width - 2f * minClearance).coerceAtLeast(across)
                val maxScale = (maxAcross / across).coerceAtLeast(1f)
                val safeLift = dp(GlassParams.PILL_LIFT_DP).coerceAtMost((maxAcross - across) * 0.75f).coerceAtLeast(0f)
                val boundMin = if (capsule.height() > 0f) capsule.top + minClearance else minClearance
                val boundMax = if (capsule.height() > 0f) capsule.bottom - minClearance else bar.height - minClearance
                PillGeometry(
                    centers = centers,
                    pillLengths = pillLengths,
                    acrossStart = acrossStart,
                    acrossEnd = acrossEnd,
                    alongBoundMin = boundMin,
                    alongBoundMax = boundMax,
                    liftPx = safeLift,
                    maxScaleAcross = maxScale,
                    vertical = true,
                    density = density,
                )
            } else {
                val inset = dp(GlassParams.PILL_INSET_V_DP)
                val acrossStart = capsule.top + inset
                val acrossEnd = capsule.bottom - inset
                val across = (acrossEnd - acrossStart).coerceAtLeast(1f)
                val maxAcross = (capsule.height() - 2f * minClearance).coerceAtLeast(across)
                val maxScale = (maxAcross / across).coerceAtLeast(1f)
                // Account for underdamped spring overshoot (~1.2x) so the pill NEVER pokes out of the capsule
                val safeLift = dp(GlassParams.PILL_LIFT_DP).coerceAtMost((maxAcross - across) * 0.72f).coerceAtLeast(0f)
                PillGeometry(
                    centers = centers,
                    pillLengths = pillLengths,
                    acrossStart = acrossStart,
                    acrossEnd = acrossEnd,
                    alongBoundMin = capsule.left + minClearance,
                    alongBoundMax = capsule.right - minClearance,
                    liftPx = safeLift,
                    maxScaleAcross = maxScale,
                    vertical = false,
                    density = density,
                )
            }
        }
    }
}
