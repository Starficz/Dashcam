package org.starficz.dashcam.camera

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import org.lazywizard.lazylib.MathUtils
import org.magiclib.kotlin.getAngleDiff
import org.magiclib.kotlin.normalizeAngle
import org.starficz.dashcam.DashcamSettings
import org.starficz.dashcam.DashcamSettings.Mode
import org.starficz.dashcam.util.DampedSpring

/**
 * The view's rotation in degrees (screen = R(degrees) * world) and how it follows the player ship's heading.
 *
 * Smoothed mode: the heading first passes a deadzone (the chased heading only moves once the ship's heading is more
 * than `deadzone` degrees from it, then is dragged along at the deadzone's edge), then the view chases it on a
 * critically damped spring that settles in about `smoothTime` seconds. Locked and off: exact, except that switching
 * into them (mode toggle, new ship, a teleport cut without cutRotation) uses the same spring.
 */
class ViewRotation {
    private val settings = DashcamSettings

    var degrees = 0f
        private set
    /** Swinging over to a new mode or ship on the spring, instead of following exactly. */
    var easing = true
        private set
    private val spring = DampedSpring()
    private var deadzoneHeading = Float.NaN
    private var lastShipHeading = Float.NaN
    /** While [easing]: the view's offset from the goal, shrinking to 0. NaN: taken from the view on the next update. */
    private var easeOffset = Float.NaN

    /** The mode or the followed ship changed: swing over on the spring instead of snapping. */
    fun startEasing() {
        easing = true
        deadzoneHeading = Float.NaN
        lastShipHeading = Float.NaN
        easeOffset = Float.NaN
    }

    /** Advances the rotation towards [goal] (90 - facing, or 0 without rotation). [snap]: jump straight there. */
    fun update(goal: Float, mode: Mode, wantRotation: Boolean, snap: Boolean, amount: Float, shipTurning: Boolean) {
        if (snap && wantRotation) {
            degrees = goal
            deadzoneHeading = goal
            lastShipHeading = goal
            spring.reset()
            easing = false
        } else if (mode == Mode.AIM_LOCKED && wantRotation) {
            lastShipHeading = Float.NaN
            followSmoothed(goal, amount, shipTurning)
            easing = false
            easeOffset = Float.NaN
        } else if (mode == Mode.SHIP_LOCKED && wantRotation) {
            if (easing) {
                deadzoneHeading = Float.NaN
                lastShipHeading = Float.NaN
                easeOut(goal, amount)
            }
            if (!easing) {
                followShipLocked(goal)
            }
        } else {
            deadzoneHeading = Float.NaN
            lastShipHeading = Float.NaN
            if (easing) easeOut(goal, amount)
            if (!easing) {
                degrees = goal
                spring.reset()
            }
        }
    }

    /**
     * Ship Locked mode: holds the view completely steady inside `(lockedDeadzone - 5°)` degrees, then smoothly ramps
     * outward turn-follow from 0% to 100% across the outer 5° smoothing zone (no jolt at the deadzone wall, no drift
     * when the ship stops turning, and capped at `lockedDeadzone`).
     */
    private fun followShipLocked(heading: Float) {
        val dz = settings.lockedDeadzone
        if (dz <= 0f) {
            degrees = heading
            deadzoneHeading = heading
            lastShipHeading = heading
            spring.reset()
            return
        }
        if (deadzoneHeading.isNaN()) deadzoneHeading = degrees
        val prevHeading = if (lastShipHeading.isNaN()) heading else lastShipHeading
        val shipDelta = MathUtils.getShortestRotation(prevHeading, heading)
        lastShipHeading = heading

        val feather = min(LOCKED_DEADZONE_FEATHER, dz)
        val inner = dz - feather
        val outsideBefore = MathUtils.getShortestRotation(deadzoneHeading, prevHeading)
        val outsideAfter = MathUtils.getShortestRotation(deadzoneHeading, heading)

        if (feather > 0f && shipDelta != 0f && abs(outsideAfter) > inner && outsideAfter.sign == shipDelta.sign) {
            val activeDelta = if (abs(outsideBefore) < inner || outsideBefore.sign != outsideAfter.sign) {
                outsideAfter - outsideAfter.sign * inner
            } else {
                shipDelta
            }
            val midDist = (abs(outsideAfter) - abs(activeDelta) * 0.5f).coerceIn(inner, dz)
            val t = ((midDist - inner) / feather).coerceIn(0f, 1f)
            val gain = t * t * (3f - 2f * t)
            deadzoneHeading = (deadzoneHeading + activeDelta * gain).normalizeAngle()
        }

        val remaining = MathUtils.getShortestRotation(deadzoneHeading, heading)
        if (abs(remaining) > dz) {
            deadzoneHeading = (heading - remaining.sign * dz).normalizeAngle()
        }
        degrees = deadzoneHeading
        spring.reset()
    }

    /**
     * Locked and off: the offset the view had from the goal when easing began shrinks to 0 on the spring while the
     * view stays attached to the goal, so it arrives in about smoothTime even while the ship keeps turning (chasing the
     * moving heading itself would lag behind it for as long as the turn lasts).
     */
    private fun easeOut(goal: Float, amount: Float) {
        if (easeOffset.isNaN()) {
            easeOffset = MathUtils.getShortestRotation(goal, degrees)
            spring.reset()
        }
        if (settings.smoothTime <= 0f) easeOffset = 0f
        else if (amount > 0f) easeOffset = spring.step(easeOffset, settings.smoothTime, amount)
        degrees = (goal + easeOffset).normalizeAngle()
        if (abs(easeOffset) < 0.05f && abs(spring.velocity) < 1f) {
            easing = false
            easeOffset = Float.NaN
        }
    }

    private fun followSmoothed(heading: Float, amount: Float, shipTurning: Boolean) {
        if (deadzoneHeading.isNaN()) deadzoneHeading = heading
        val outside = MathUtils.getShortestRotation(deadzoneHeading, heading)
        if (abs(outside) > settings.deadzone) {
            deadzoneHeading = (deadzoneHeading + outside - outside.sign * settings.deadzone).normalizeAngle()
            followingTurn = true
        }
        // A turn that dragged the deadzone along is finished once the ship stops turning: the view then settles on the
        // exact heading rather than the deadzone's edge, so the point the ship steers for ends straight up on screen
        // (and the cursor exactly on its rest point). Heading wobble that never left the deadzone still moves nothing.
        if (followingTurn && !shipTurning) {
            deadzoneHeading = heading
            followingTurn = false
        }
        springToward(deadzoneHeading, amount)
    }

    /** The deadzone was dragged by a turn that has not finished yet. */
    private var followingTurn = false

    /** Turns the view towards [heading] on the spring. */
    private fun springToward(heading: Float, amount: Float) {
        if (amount <= 0f) return
        if (settings.smoothTime <= 0f) {
            degrees = heading
            spring.reset()
            return
        }
        degrees = (heading + spring.step(MathUtils.getShortestRotation(heading, degrees), settings.smoothTime, amount))
            .normalizeAngle()
    }

    companion object {
        /** Outer degrees of Ship Locked's deadzone used to ramp turn-follow smoothly from 0% to 100%. */
        private const val LOCKED_DEADZONE_FEATHER = 5f
    }
}
