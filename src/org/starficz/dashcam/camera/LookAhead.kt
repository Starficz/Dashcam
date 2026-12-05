package org.starficz.dashcam.camera

import com.fs.starfarer.api.combat.CombatViewOffsetAPI
import org.lazywizard.lazylib.ext.rotate
import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.DashcamSettings
import org.starficz.dashcam.util.DampedSpring

/**
 * The camera's look-ahead towards the aim point while Dashcam owns the camera, in place of vanilla's aim lean.
 *
 * All internal state lives in unrotated world axes ([currentWorld], [targetWorld]): turning the ship and rotating
 * the view does not disturb the spring or require counter-rotation transforms. Each frame the world-axis lean is
 * rotated into screen axes and written to `CombatViewOffsetAPI.setCurr` (while vanilla's own `advance` is skipped by
 * [org.starficz.dashcam.patches.LookAheadPatch]) so vanilla's camera placement and culling stay in sync.
 */
class LookAhead {
    /** Current camera look-ahead in unrotated world axes (world units). */
    val currentWorld = Vector2f()

    /** Target camera look-ahead in unrotated world axes (world units). */
    val targetWorld = Vector2f()

    private val springX = DampedSpring()
    private val springY = DampedSpring()
    private var synced = false

    /**
     * Advances [currentWorld] towards [goalWorld] by [amount] seconds and writes the screen-axis equivalent to
     * vanilla's [offset].
     */
    fun update(offset: CombatViewOffsetAPI, goalWorld: Vector2f, rotationDegrees: Float, amount: Float) {
        if (!synced) sync(offset, rotationDegrees)
        targetWorld.set(goalWorld)
        val smoothTime = DashcamSettings.lookAheadSmoothing
        if (smoothTime <= 0f) {
            currentWorld.set(targetWorld)
            springX.reset(); springY.reset()
        } else if (amount > 0f) {
            currentWorld.set(
                targetWorld.x + springX.step(currentWorld.x - targetWorld.x, smoothTime, amount),
                targetWorld.y + springY.step(currentWorld.y - targetWorld.y, smoothTime, amount)
            )
        }
        val screenLean = Vector2f(currentWorld).rotate(rotationDegrees)
        offset.setCurr(screenLean.x, screenLean.y)
    }

    /** Someone else (vanilla, view-on-target, a teleport override) owns the lean now: re-sync next time. */
    fun release() {
        synced = false
    }

    private fun sync(offset: CombatViewOffsetAPI, rotationDegrees: Float) {
        val fromVanilla = Vector2f(offset.x, offset.y).rotate(-rotationDegrees)
        currentWorld.set(fromVanilla)
        targetWorld.set(fromVanilla)
        springX.reset(); springY.reset()
        synced = true
    }
}
