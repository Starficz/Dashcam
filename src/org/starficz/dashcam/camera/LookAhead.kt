package org.starficz.dashcam.camera

import com.fs.starfarer.api.combat.CombatViewOffsetAPI
import org.lazywizard.lazylib.ext.rotate
import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.util.DampedSpring

/**
 * The camera's look-ahead towards the aim point while Dashcam owns the camera, in place of vanilla's aim lean.
 *
 * - **Aim-Locked mode (`inScreenSpace = false`):** state lives in unrotated world axes ([currentWorld], [targetWorld])
 *   so turning the ship and rotating the view does not disturb the spring or swing the camera.
 * - **Ship-Locked mode (`inScreenSpace = true`):** state lives in screen axes ([currentScreen]) so the ship stays bolted to
 *   the same spot on screen while turning, like a hull-mounted dashcam.
 *
 * Each frame the screen-axis lean is written to `CombatViewOffsetAPI.setCurr` (while vanilla's own `advance` is
 * skipped by [org.starficz.dashcam.patches.LookAheadPatch]) so vanilla's camera placement and culling stay in sync.
 */
class LookAhead {
    /** Current camera look-ahead in unrotated world axes (world units). */
    val currentWorld = Vector2f()

    /** Target camera look-ahead in unrotated world axes (world units). */
    val targetWorld = Vector2f()

    private val currentScreen = Vector2f()
    private val springX = DampedSpring()
    private val springY = DampedSpring()
    private var synced = false
    private var screenSpace = false

    /**
     * Advances look-ahead towards [goal] (in screen axes when [inScreenSpace], else world axes) by [amount] seconds
     * with smoothing time [smoothTime], and writes the screen-axis result to vanilla's [offset].
     */
    fun update(
        offset: CombatViewOffsetAPI,
        goal: Vector2f,
        rotationDegrees: Float,
        smoothTime: Float,
        amount: Float,
        inScreenSpace: Boolean,
    ) {
        if (!synced) {
            sync(offset, rotationDegrees, inScreenSpace)
        } else if (screenSpace != inScreenSpace) {
            // Seamless conversion on Aim-Locked <-> Ship-Locked toggle with zero camera jump.
            if (inScreenSpace) {
                currentScreen.set(Vector2f(currentWorld).rotate(rotationDegrees))
            } else {
                currentWorld.set(Vector2f(currentScreen).rotate(-rotationDegrees))
            }
            springX.reset(); springY.reset()
            screenSpace = inScreenSpace
        }

        if (screenSpace) {
            if (smoothTime <= 0f) {
                currentScreen.set(goal)
                springX.reset(); springY.reset()
            } else if (amount > 0f) {
                currentScreen.set(
                    goal.x + springX.step(currentScreen.x - goal.x, smoothTime, amount),
                    goal.y + springY.step(currentScreen.y - goal.y, smoothTime, amount)
                )
            }
            currentWorld.set(Vector2f(currentScreen).rotate(-rotationDegrees))
            targetWorld.set(Vector2f(goal).rotate(-rotationDegrees))
            offset.setCurr(currentScreen.x, currentScreen.y)
        } else {
            targetWorld.set(goal)
            if (smoothTime <= 0f) {
                currentWorld.set(targetWorld)
                springX.reset(); springY.reset()
            } else if (amount > 0f) {
                currentWorld.set(
                    targetWorld.x + springX.step(currentWorld.x - targetWorld.x, smoothTime, amount),
                    targetWorld.y + springY.step(currentWorld.y - targetWorld.y, smoothTime, amount)
                )
            }
            currentScreen.set(Vector2f(currentWorld).rotate(rotationDegrees))
            offset.setCurr(currentScreen.x, currentScreen.y)
        }
    }

    /** Someone else (vanilla, view-on-target, a teleport override) owns the lean now: re-sync next time. */
    fun release() {
        synced = false
    }

    private fun sync(offset: CombatViewOffsetAPI, rotationDegrees: Float, inScreenSpace: Boolean) {
        currentScreen.set(offset.x, offset.y)
        currentWorld.set(Vector2f(currentScreen).rotate(-rotationDegrees))
        targetWorld.set(currentWorld)
        springX.reset(); springY.reset()
        screenSpace = inScreenSpace
        synced = true
    }
}
