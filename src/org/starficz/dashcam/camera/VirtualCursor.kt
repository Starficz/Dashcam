package org.starficz.dashcam.camera

import com.fs.starfarer.api.GameState
import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.CombatEngineAPI
import com.fs.starfarer.api.combat.CombatUIAPI
import com.fs.starfarer.api.combat.ShipAPI
import java.awt.Color
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import org.lazywizard.lazylib.MathUtils
import org.lazywizard.lazylib.ext.minus
import org.lazywizard.lazylib.ext.plus
import org.lazywizard.lazylib.ext.rotate
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.Display
import org.lwjgl.opengl.GL11
import org.lwjgl.util.vector.Vector2f
import org.magiclib.kotlin.getUnitVectorAtDegreeAngle
import org.starficz.dashcam.DashcamSettings
import org.starficz.dashcam.DashcamSettings.Mode
import org.starficz.dashcam.util.ReflectionUtils.get
import org.starficz.dashcam.util.ReflectionUtils.invoke

/**
 * Ship-anchored, world-aligned virtual target cursor driven by raw LWJGL mouse deltas.
 *
 * Instead of fighting the OS pointer with Robot.mouseMove while the view rotates, active combat grabs the OS mouse
 * ([Mouse.setGrabbed]) and maintains an aim offset in unrotated world axes ([aimOffset]):
 *   `worldTarget = ship.location + aimOffset`
 *
 * Because [aimOffset] lives in world compass orientation, turning the ship and rotating the camera never rotates the
 * target (no turn-to-cursor feedback loop), while linear flight translates the target with the ship just like vanilla
 * so the ship never overruns its own aim point. Raw mouse deltas `(dx, dy)` are rotated by `-cameraAngle` into world
 * axes and added to [aimOffset], then radially clamped so the target stays on screen without bending its bearing.
 *
 * Whenever combat pauses, any menu/dialog/command UI/codex opens, the window loses focus, Dashcam turns off, or
 * combat ends, the grab is immediately released and the visible OS mouse is placed right where the reticle was.
 */
class VirtualCursor(private val engine: CombatEngineAPI) {

    /** True while the virtual cursor owns mouse aiming and renders its reticle. */
    var active = false
        private set

    /** Aim offset from the player ship in unrotated world axes (world units). */
    val aimOffset = Vector2f()

    /** Current world-space aim point (`ship.location + aimOffset`, or [pinnedWorld] during a world-fixed jump). */
    val worldTarget = Vector2f()

    /** Projected UI-space position of [worldTarget] (origin bottom-left, matches SettingsAPI.getMouseX/Y). */
    val screenPos = Vector2f()

    /** Last frame's raw mouse deltas, for [org.starficz.dashcam.util.FrameTrace]. */
    var traceDx = 0; private set
    var traceDy = 0; private set

    /** World point the reticle is pinned to during a world-fixed teleport glide; null in normal flight. */
    private var pinnedWorld: Vector2f? = null

    /** Whether this instance currently holds LWJGL's mouse grab. */
    private var grabbed = false

    /** Frames left to discard Mouse.getDX()/getDY() right after grabbing (filters LWJGL's initial recenter warp). */
    private var discardDeltaFrames = 0

    private var codexCheckFailed = false
    private var fadeCheckFailed = false

    /**
     * Checks whether the virtual cursor should own the mouse right now; if not, immediately releases the OS cursor.
     * Safe to call from both `beginFrame()` and `advance()` / input hooks so menus and pause restore the OS cursor
     * on the very first frame.
     */
    fun syncAvailability(mode: Mode, ship: ShipAPI?): Boolean {
        val want = shouldBeActive(mode, ship)
        if (!want) {
            release()
            return false
        }
        return true
    }

    /** True while the virtual cursor is pinned to a fixed world point (during a teleport glide/freeze). */
    val isPinned: Boolean get() = pinnedWorld != null

    /**
     * Advances the virtual cursor for the current frame. Call after [ViewRotation] and [TeleportGlide] have updated,
     * before [LookAhead] and `updateCameraCentre()`. Raw mouse deltas move [aimOffset] 1:1 with screen pixels so the
     * reticle lands directly on the world target you point at and never drifts past it while the camera pans.
     */
    fun update(
        mode: Mode,
        ship: ShipAPI?,
        rotationDegrees: Float,
        viewWidth: Float,
        viewHeight: Float,
        lookAheadGain: Float,
        currentLeanWorld: Vector2f,
        freezeInput: Boolean,
        screenToWorld: (Float, Float) -> Vector2f,
    ) {
        traceDx = 0; traceDy = 0
        if (!shouldBeActive(mode, ship) || viewWidth <= 0f || viewHeight <= 0f) {
            release()
            return
        }
        val playerShip = ship!!

        if (!active) {
            acquire(playerShip, viewWidth, viewHeight, screenToWorld)
        }

        val dx = Mouse.getDX()
        val dy = Mouse.getDY()
        traceDx = dx; traceDy = dy

        if (freezeInput) {
            // Drain deltas during cut-freeze without moving aimOffset or breaking a teleport pin.
        } else if (discardDeltaFrames > 0) {
            discardDeltaFrames--
        } else if (dx != 0 || dy != 0) {
            // Deliberate mouse movement immediately hands control back from any teleport world-pin.
            pinnedWorld = null
            val displayWidth = Display.getWidth().coerceAtLeast(1)
            val displayHeight = Display.getHeight().coerceAtLeast(1)
            val deltaScreen = Vector2f(
                dx * (viewWidth / displayWidth),
                dy * (viewHeight / displayHeight)
            )
            deltaScreen.rotate(-rotationDegrees)
            aimOffset.set(aimOffset.x + deltaScreen.x, aimOffset.y + deltaScreen.y)
        }

        val pinned = pinnedWorld
        if (pinned != null) {
            worldTarget.set(pinned)
            aimOffset.set(pinned - playerShip.location)
        } else {
            clampAimOffset(rotationDegrees, viewWidth, viewHeight, lookAheadGain, currentLeanWorld)
            worldTarget.set(playerShip.location + aimOffset)
        }
    }

    /** Updates [screenPos] once the frame's camera centre is finalized. */
    fun updateScreenPosition(worldToScreen: (Vector2f) -> Vector2f) {
        if (!active) return
        val settings = Global.getSettings()
        val projected = worldToScreen(worldTarget)
        screenPos.set(
            projected.x.coerceIn(0f, settings.screenWidth),
            projected.y.coerceIn(0f, settings.screenHeight)
        )
    }

    /** Pins the reticle to its current world point (e.g. through a world-fixed teleport glide). */
    fun pinToWorld(point: Vector2f) {
        pinnedWorld = Vector2f(point)
        worldTarget.set(point)
    }

    /** Clears any teleport world-pin, keeping the current [aimOffset]. */
    fun clearPin() {
        pinnedWorld = null
    }

    /** Resets [aimOffset] ahead of [ship] when switching to a different player ship mid-flight. */
    fun recenterAhead(ship: ShipAPI, viewHeight: Float) {
        pinnedWorld = null
        val distance = (viewHeight * DEFAULT_FORWARD_FRACTION).coerceAtLeast(ship.collisionRadius + 150f)
        val forward = ship.facing.getUnitVectorAtDegreeAngle()
        aimOffset.set(forward.x * distance, forward.y * distance)
        worldTarget.set(ship.location + aimOffset)
    }

    /** Releases the OS mouse grab and parks the visible OS cursor at the reticle's last screen position. */
    fun release() {
        val wasActive = active
        active = false
        pinnedWorld = null
        discardDeltaFrames = 0
        if (!grabbed && !Mouse.isGrabbed()) return
        grabbed = false
        try {
            if (Mouse.isCreated()) {
                Mouse.setGrabbed(false)
                if (wasActive && Display.isActive()) {
                    val settings = Global.getSettings()
                    val displayWidth = Display.getWidth()
                    val displayHeight = Display.getHeight()
                    if (displayWidth > 0 && displayHeight > 0 && settings.screenWidth > 0f && settings.screenHeight > 0f) {
                        val winX = (screenPos.x * displayWidth / settings.screenWidth)
                            .roundToInt().coerceIn(0, displayWidth - 1)
                        val winY = (screenPos.y * displayHeight / settings.screenHeight)
                            .roundToInt().coerceIn(0, displayHeight - 1)
                        Mouse.setCursorPosition(winX, winY)
                    }
                }
                // Drain any pending delta from the ungrab transition.
                Mouse.getDX(); Mouse.getDY()
            }
        } catch (error: Throwable) {
            Global.getLogger(VirtualCursor::class.java).warn("Dashcam: failed to release mouse grab", error)
        }
    }

    /** Draws the virtual world-target reticle in UI coordinates (called from `renderInUICoords`). */
    fun render() {
        if (!active) return
        val x = screenPos.x
        val y = screenPos.y
        val color = if (isOverFriendlyShip()) FRIENDLY_COLOR else NORMAL_COLOR

        GL11.glPushAttrib(GL11.GL_ENABLE_BIT or GL11.GL_LINE_BIT or GL11.GL_COLOR_BUFFER_BIT)
        GL11.glDisable(GL11.GL_TEXTURE_2D)
        GL11.glEnable(GL11.GL_BLEND)
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA)
        GL11.glEnable(GL11.GL_LINE_SMOOTH)

        // Subtle dark shadow pass so the reticle stays crisp over bright explosions, suns, and shields.
        drawReticleGeometry(x, y, Color.BLACK, alpha = 0.65f, lineWidth = 3.2f, dotRadius = 2.6f)
        drawReticleGeometry(x, y, color, alpha = 0.95f, lineWidth = 1.6f, dotRadius = 1.6f)

        GL11.glPopAttrib()
    }

    private fun acquire(
        ship: ShipAPI,
        viewWidth: Float,
        viewHeight: Float,
        screenToWorld: (Float, Float) -> Vector2f,
    ) {
        val settings = Global.getSettings()
        val displayWidth = Display.getWidth()
        val displayHeight = Display.getHeight()
        if (Mouse.isInsideWindow() && displayWidth > 0 && displayHeight > 0) {
            val rawUiX = Mouse.getX() * settings.screenWidth / displayWidth
            val rawUiY = Mouse.getY() * settings.screenHeight / displayHeight
            val world = screenToWorld(rawUiX, rawUiY)
            aimOffset.set(world - ship.location)
            // Vanilla recentres the OS mouse onto the ship at battle start and ship transfer; place the reticle ahead
            // instead of dead-on the hull centre where 1 px of movement flips the bearing 180 degrees.
            if (aimOffset.lengthSquared() < DEAD_CENTRE_RADIUS_SQ) {
                recenterAhead(ship, viewHeight)
                screenPos.set(settings.screenWidth / 2f, settings.screenHeight * (0.5f + DEFAULT_FORWARD_FRACTION))
            } else {
                worldTarget.set(world)
                screenPos.set(rawUiX, rawUiY)
            }
        } else {
            recenterAhead(ship, viewHeight)
            screenPos.set(settings.screenWidth / 2f, settings.screenHeight * (0.5f + DEFAULT_FORWARD_FRACTION))
        }
        try {
            Mouse.setGrabbed(true)
            Mouse.getDX(); Mouse.getDY()
            grabbed = true
            discardDeltaFrames = 1
            active = true
        } catch (error: Throwable) {
            grabbed = false
            active = false
            Global.getLogger(VirtualCursor::class.java).warn("Dashcam: failed to grab mouse for virtual cursor", error)
        }
    }

    /**
     * Clamps [aimOffset] radially so the reticle stays inside both the current viewport and its settled max reach
     * `(1 + lookAheadGain) * halfScreen` (matching vanilla's maximum look-ahead pan).
     */
    private fun clampAimOffset(
        rotationDegrees: Float,
        viewWidth: Float,
        viewHeight: Float,
        lookAheadGain: Float,
        currentLeanWorld: Vector2f,
    ) {
        val maxX = (viewWidth / 2f) * SCREEN_MARGIN_FRACTION
        val maxY = (viewHeight / 2f) * SCREEN_MARGIN_FRACTION
        if (maxX <= 1f || maxY <= 1f) return

        // 1. Keep reticle inside the currently visible screen rectangle.
        val screenOffset = Vector2f(
            aimOffset.x - currentLeanWorld.x,
            aimOffset.y - currentLeanWorld.y
        ).rotate(rotationDegrees)
        val currentExcess = max(abs(screenOffset.x) / maxX, abs(screenOffset.y) / maxY)
        if (currentExcess > 1f) {
            screenOffset.scale(1f / currentExcess)
            screenOffset.rotate(-rotationDegrees)
            aimOffset.set(currentLeanWorld.x + screenOffset.x, currentLeanWorld.y + screenOffset.y)
        }

        // 2. Cap total reach at the settled screen edge (vanilla max reach: (1 + k) * halfScreen).
        val invGain = 1f / (1f + lookAheadGain)
        val settledScreen = Vector2f(aimOffset.x * invGain, aimOffset.y * invGain).rotate(rotationDegrees)
        val settledExcess = max(abs(settledScreen.x) / maxX, abs(settledScreen.y) / maxY)
        if (settledExcess > 1f) {
            aimOffset.scale(1f / settledExcess)
        }
    }

    private fun shouldBeActive(mode: Mode, ship: ShipAPI?): Boolean {
        // Only active in Aim-Locked mode; Ship-Locked uses the normal screen-space OS cursor with no world correction.
        if (!DashcamSettings.lockCursorToWorld || mode != Mode.AIM_LOCKED) return false
        if (Global.getCurrentState() != GameState.COMBAT || engine !== Global.getCombatEngine()) return false
        if (ship == null || !ship.isAlive || ship.isHulk || ship.isShuttlePod || !engine.isEntityInPlay(ship)) return false
        if (engine.isPaused || engine.isUIShowingDialog) return false
        if (engine.viewport.isExternalControl) return false
        val combatUI = engine.combatUI ?: return false
        if (combatUI.isShowingCommandUI || combatUI.isShowingDeploymentDialog || combatUI.commandUIOpacity > 0.01f) return false
        if (combatUI.entityToFollowV2 != null) return false
        if (isShowingCodex(combatUI) || isLeavingCombat(combatUI)) return false
        if (!Display.isActive() || !Mouse.isCreated()) return false
        return true
    }

    private fun isShowingCodex(combatUI: CombatUIAPI): Boolean {
        if (codexCheckFailed) return false
        return try {
            combatUI.invoke("isShowingCodex") == true
        } catch (error: Throwable) {
            codexCheckFailed = true
            Global.getLogger(VirtualCursor::class.java).warn("Dashcam: cannot check combat codex state", error)
            false
        }
    }

    private fun isLeavingCombat(combatUI: CombatUIAPI): Boolean {
        if (fadeCheckFailed) return false
        return try {
            if (combatUI.get("nextState") != null) return true
            val fader = combatUI.get("fader") ?: return false
            fader.invoke("isFadingOut") == true
        } catch (error: Throwable) {
            fadeCheckFailed = true
            Global.getLogger(VirtualCursor::class.java).warn("Dashcam: cannot check combat fade state", error)
            false
        }
    }

    /** Mirrors vanilla CombatState's red cursor warning when aiming directly over a friendly ship. */
    private fun isOverFriendlyShip(): Boolean {
        val player = engine.playerShip ?: return false
        val owner = player.owner
        for (ship in engine.ships) {
            if (ship === player || ship.owner != owner || !ship.isAlive || ship.isHulk) continue
            if (MathUtils.isWithinRange(worldTarget, ship.location, ship.collisionRadius)) return true
        }
        return false
    }

    private fun drawReticleGeometry(x: Float, y: Float, color: Color, alpha: Float, lineWidth: Float, dotRadius: Float) {
        val r = color.red / 255f
        val g = color.green / 255f
        val b = color.blue / 255f

        // Subtle outer ring
        GL11.glLineWidth(lineWidth * 0.75f)
        GL11.glColor4f(r, g, b, alpha * 0.45f)
        GL11.glBegin(GL11.GL_LINE_LOOP)
        for (i in 0 until RING_SEGMENTS) {
            val angle = (2.0 * Math.PI * i / RING_SEGMENTS)
            GL11.glVertex2f(x + (cos(angle) * RING_RADIUS).toFloat(), y + (sin(angle) * RING_RADIUS).toFloat())
        }
        GL11.glEnd()

        // 4 crosshair ticks
        GL11.glLineWidth(lineWidth)
        GL11.glColor4f(r, g, b, alpha)
        GL11.glBegin(GL11.GL_LINES)
        GL11.glVertex2f(x - TICK_OUTER, y); GL11.glVertex2f(x - TICK_INNER, y)
        GL11.glVertex2f(x + TICK_INNER, y); GL11.glVertex2f(x + TICK_OUTER, y)
        GL11.glVertex2f(x, y - TICK_OUTER); GL11.glVertex2f(x, y - TICK_INNER)
        GL11.glVertex2f(x, y + TICK_INNER); GL11.glVertex2f(x, y + TICK_OUTER)
        GL11.glEnd()

        // Center pinpoint diamond
        GL11.glBegin(GL11.GL_QUADS)
        GL11.glVertex2f(x, y + dotRadius)
        GL11.glVertex2f(x + dotRadius, y)
        GL11.glVertex2f(x, y - dotRadius)
        GL11.glVertex2f(x - dotRadius, y)
        GL11.glEnd()
    }

    companion object {
        private const val SCREEN_MARGIN_FRACTION = 0.98f
        private const val DEFAULT_FORWARD_FRACTION = 0.22f
        private const val DEAD_CENTRE_RADIUS_SQ = 400f
        private const val RING_RADIUS = 9f
        private const val RING_SEGMENTS = 24
        private const val TICK_INNER = 5.5f
        private const val TICK_OUTER = 13.5f
        private val NORMAL_COLOR = Color(115, 225, 255)
        private val FRIENDLY_COLOR = Color(255, 85, 85)

        /** Unconditionally releases LWJGL's mouse grab (safety net on combat exit / exception). */
        @JvmStatic
        fun forceRelease() {
            try {
                if (Mouse.isCreated() && Mouse.isGrabbed()) {
                    Mouse.setGrabbed(false)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
