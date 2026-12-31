package com.glasssuite.xposed.core.glass.motion

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min

/**
 * Semi-implicit Euler damped harmonic oscillator integrated at 960 Hz substeps.
 */
internal class Spring(
    private val stiffness: Double,
    private val damping: Double,
    private val restDelta: Double = 1e-3,
    private val restVelocity: Double = 1e-2,
) {
    var value = 0.0
    var velocity = 0.0
    var target = 0.0

    val isAtRest: Boolean
        get() = abs(value - target) < restDelta && abs(velocity) < restVelocity

    fun reset(to: Double) {
        value = to
        target = to
        velocity = 0.0
    }

    fun step(dt: Double) {
        var left = dt
        while (left > 1e-9) {
            val h = min(left, SUBSTEP)
            velocity += (-stiffness * (value - target) - damping * velocity) * h
            value += velocity * h
            left -= h
        }
        if (isAtRest) {
            value = target
            velocity = 0.0
        }
    }

    companion object {
        private const val SUBSTEP = 1 / 960.0

        fun ios(
            response: Double,
            dampingRatio: Double,
            restDelta: Double = 1e-3,
            restVelocity: Double = 5e-3,
        ): Spring {
            val omega = 2 * PI / response
            return Spring(omega * omega, 2 * dampingRatio * omega, restDelta, restVelocity)
        }
    }
}
