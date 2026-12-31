package com.glasssuite.xposed.core.glass.motion

import kotlin.math.floor

/**
 * Pre-baked 240 Hz trajectory handed to Android's `RenderThread` (`RenderNodeAnimator`)
 * or main-thread `ValueAnimator`.
 */
internal class Track(private val samples: FloatArray) {

    val durationMs: Long = ((samples.size - 1) * 1000L + HZ - 1) / HZ

    val start: Float get() = samples[0]
    val end: Float get() = samples[samples.size - 1]

    fun at(ms: Double): Float {
        if (samples.size == 1) return samples[0]
        val pos = (ms * HZ / 1000.0).coerceIn(0.0, (samples.size - 1).toDouble())
        val i = floor(pos).toInt().coerceAtMost(samples.size - 2)
        val f = (pos - i).toFloat()
        return samples[i] + (samples[i + 1] - samples[i]) * f
    }

    fun velocityAt(ms: Double): Float {
        if (samples.size == 1 || ms >= durationMs) return 0f
        val h = 1000.0 / HZ
        return ((at(ms + h / 2) - at(ms - h / 2)) * HZ)
    }

    companion object {
        const val HZ = 240
        private const val MAX_SECONDS = 3.0

        fun bake(count: Int, sample: (FloatArray) -> Unit, step: (Double) -> Boolean): Array<Track> {
            val rows = ArrayList<FloatArray>(256)
            fun record() = rows.add(FloatArray(count).also(sample))
            record()
            val dt = 1.0 / HZ
            var t = 0.0
            while (t < MAX_SECONDS) {
                val more = step(dt)
                t += dt
                record()
                if (!more) break
            }
            return Array(count) { k -> Track(FloatArray(rows.size) { rows[it][k] }) }
        }
    }
}
