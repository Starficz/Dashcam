package org.starficz.dashcam.camera

import com.fs.starfarer.api.combat.CombatEngineAPI
import com.fs.starfarer.api.combat.ShipAPI
import org.lazywizard.lazylib.MathUtils
import org.lazywizard.lazylib.ext.minus
import org.lazywizard.lazylib.ext.minusAssign
import org.lwjgl.util.vector.Vector2f
import org.magiclib.kotlin.getAngleDiff
import org.starficz.dashcam.DashcamSettings
import org.starficz.dashcam.util.DampedSpring

/**
 * What the camera does when the player ship jumps (teleport, ship switch): a jump further than the ship could fly
 * this frame adds old - new position to [offset], so the view does not cut, and a critically damped spring brings
 * the offset back to zero over about [GLIDE_TIME] seconds. Normal flight is not smoothed.
 *
 * Jumps that also turn the ship by [CUT_ANGLE] or more are cut instead ([cutting]): the camera moves to the new
 * position at once (setting cutPosition, else it still glides), the rotation snaps (cutRotation, see the camera), and
 * the whole battle freezes for `cutFreeze` seconds of real time (global time multiplier 0) so the eye can take in the
 * new orientation before anything moves.
 */
class TeleportGlide(private val engine: CombatEngineAPI) {
    private val settings = DashcamSettings

    /** World offset added to the camera centre while gliding. */
    val offset = Vector2f()
    /** A cut is in progress (until [CUT_WINDOW] after the jump). */
    var cutting = false
        private set
    /** A cut started this frame. */
    var cutStarted = false
        private set
    /** The player ship jumped this frame. */
    var jumped = false
        private set
    /** The battle is currently in the post-cut freeze frame (`cutFreeze` > 0). */
    val frozen: Boolean
        get() = freezeUntil != 0L
    /** A jump is being shown: gliding, in the post-cut freeze frame, or awaiting a delayed cut. */
    val active: Boolean
        get() = offset.x != 0f || offset.y != 0f || frozen || (!cutting && cutWindow > 0f)
    /**
     * Set by the camera on each jump: the cursor stays on its world point through this jump (moved with the camera),
     * instead of keeping its screen position with the aim shifted by the remaining glide.
     */
    var cursorWorldFixed = false
    private val springX = DampedSpring()
    private val springY = DampedSpring()
    /** The player ship's position and facing last frame; null / NaN when there was no valid ship. */
    private var lastShipLocation: Vector2f? = null
    private var lastFacing = Float.NaN
    /**
     * Seconds left after a jump in which a big heading change turns the glide into a cut (the teleporter sets the new
     * facing a frame or more after moving the ship).
     */
    private var cutWindow = 0f
    private var headingAtJump = Float.NaN
    /** System.nanoTime() when the freeze frame ends, 0 when not frozen. */
    private var freezeUntil = 0L

    /** Called once per rendered frame with real time; [ship] is the player ship, or null when it is not valid. */
    fun update(ship: ShipAPI?, amount: Float, now: Long) {
        if (freezeUntil != 0L && now >= freezeUntil) {
            engine.timeMult.unmodify(FREEZE_ID)
            freezeUntil = 0L
        }
        jumped = false
        cutStarted = false
        if (ship == null) {
            // No valid ship (battle start shuttle, death): forget the position so the next ship does not glide in.
            lastShipLocation = null
            lastFacing = Float.NaN
            cutWindow = 0f
            cutting = false
        } else {
            detectJump(ship, amount)
            lastShipLocation = Vector2f(ship.location)
            lastFacing = ship.facing
        }
        settle(amount)
    }

    private fun detectJump(ship: ShipAPI, amount: Float) {
        val last = lastShipLocation
        val allowed = ship.velocity.length() * amount * 2f + 150f
        if (last != null && !MathUtils.isWithinRange(ship.location, last, allowed)) {
            val jump = ship.location - last
            offset -= jump
            jumped = true
            cutWindow = CUT_WINDOW
            headingAtJump = lastFacing
            cutting = false
        }
        if (cutWindow > 0f) {
            cutWindow -= amount
            if (!cutting && !headingAtJump.isNaN() && ship.facing.getAngleDiff(headingAtJump) >= CUT_ANGLE) cut()
            if (cutWindow <= 0f) cutting = false
        }
    }

    /** A sudden camera move of [worldMove] that the glide takes over (shown smoothly), like a jump of the ship. */
    fun absorb(worldMove: Vector2f) {
        offset -= worldMove
    }

    private fun settle(amount: Float) {
        if (amount <= 0f || (offset.x == 0f && offset.y == 0f)) return
        offset.set(springX.step(offset.x, GLIDE_TIME, amount), springY.step(offset.y, GLIDE_TIME, amount))
        if (offset.lengthSquared() < 0.25f) clearGlide()
    }

    private fun clearGlide() {
        offset.set(0f, 0f)
        springX.reset()
        springY.reset()
    }

    private fun cut() {
        if (settings.cutPosition) clearGlide()
        cutting = true
        cutStarted = true
        val freeze = settings.cutFreeze
        if (freeze <= 0f) return
        engine.timeMult.modifyMult(FREEZE_ID, 0f)
        freezeUntil = System.nanoTime() + (freeze * 1e9f).toLong()
    }

    companion object {
        private const val FREEZE_ID = "dashcam_teleportFreeze"
        /** Seconds a glide takes to settle (critically damped spring time). */
        private const val GLIDE_TIME = 0.5f
        /** A jump that also turns the ship by this many degrees or more is cut instead of glided. */
        private const val CUT_ANGLE = 90f
        /** Seconds after a jump in which its heading change is watched for. */
        private const val CUT_WINDOW = 0.3f
    }
}
