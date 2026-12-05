package org.starficz.dashcam.util

/**
 * Critically damped spring towards zero (Game Programming Gems 4 "smooth damp", as in Unity's SmoothDamp):
 * continuous velocity, no overshoot, settles in about `smoothTime` seconds.
 */
class DampedSpring {
    var velocity = 0f

    /** Moves [offset] (distance from the target) one step of [amount] seconds towards 0 and returns the new offset. */
    fun step(offset: Float, smoothTime: Float, amount: Float): Float {
        val omega = 2f / smoothTime
        val scaledTime = omega * amount
        val decay = 1f / (1f + scaledTime + 0.48f * scaledTime * scaledTime + 0.235f * scaledTime * scaledTime * scaledTime)
        val drift = (velocity + omega * offset) * amount
        velocity = (velocity - omega * drift) * decay
        return (offset + drift) * decay
    }

    fun reset() {
        velocity = 0f
    }
}
