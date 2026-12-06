package org.starficz.dashcam

import com.fs.starfarer.api.GameState
import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin
import com.fs.starfarer.api.combat.CombatEngineAPI
import com.fs.starfarer.api.combat.ShipAPI
import com.fs.starfarer.api.combat.ShipSystemAPI
import com.fs.starfarer.api.combat.ViewportAPI
import com.fs.starfarer.api.input.InputEventAPI
import java.awt.Color
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import org.lazywizard.lazylib.MathUtils
import org.lazywizard.lazylib.ext.minus
import org.lazywizard.lazylib.ext.plus
import org.lazywizard.lazylib.ext.rotate
import org.lazywizard.lazylib.ext.rotateAroundPivot
import org.lwjgl.opengl.Display
import org.lwjgl.opengl.GL11
import org.lwjgl.util.vector.Vector2f
import org.magiclib.kotlin.getAngleDiff
import org.magiclib.kotlin.getUnitVectorAtDegreeAngle
import org.starficz.dashcam.DashcamSettings.Mode
import org.starficz.dashcam.camera.BackgroundCamera
import org.starficz.dashcam.camera.LookAhead
import org.starficz.dashcam.camera.TeleportGlide
import org.starficz.dashcam.camera.VanillaAimLean
import org.starficz.dashcam.camera.ViewRotation
import org.starficz.dashcam.camera.VirtualCursor
import org.starficz.dashcam.util.FrameTrace
import org.starficz.dashcam.util.ReflectionUtils.invoke

/**
 * The rotated combat camera. Registered under "plugins" in data/config/settings.json, so the game creates one per
 * combat engine; it stores itself in the engine's custom data, where the patches find it through [of] / [current].
 * It owns the per-combat parts ([ViewRotation], [TeleportGlide], [BackgroundCamera], [VirtualCursor], [LookAhead]),
 * the per-frame view, the render hooks the patches call, and the screen/world conversions under the rotated view.
 *
 * Vanilla sets an orthographic projection centred on its own camera point Cv. The world is drawn with
 * `screen = Cv + R(angle) * (world - C)`, where C is the camera point (`followed + lookAhead + glide.offset`).
 *
 * Frame order inside CombatState.traverse():
 *   setViewport(Cv) -> updateStarfield -> renderBG -> render -> world overlays -> UI pass (reticles)
 *   -> renderAboveWidgetsInUICoords (virtual reticle) -> renderAboveWidgetsInEngineCoords
 *   -> input / ship control / engine.advance
 * During render() the viewport is widened to the axis-aligned box around the rotated screen so culling keeps what is
 * visible in the corners. After render() it is the unrotated screen rectangle centred on C, which is what the
 * mouse and reticle conversions expect.
 */
class DashcamCombatPlugin : BaseEveryFrameCombatPlugin() {

    companion object {
        private const val CUSTOM_DATA_KEY = "dashcam_camera"
        /** Below this turn rate (degrees per second) the ship counts as having finished a turn. */
        private const val SHIP_TURNING_DEGREES_PER_SECOND = 2f

        /**
         * The thread that runs combat rendering. Fast Rendering records GL calls there and replays them later on its
         * own render thread, where its MatrixManager calls the real GL11.glOrtho; acting on that replay would inject
         * matrix calls into another frame at a random moment (seen as a few frames of flicker).
         */
        @Volatile private var gameThread: Thread? = null

        /** The camera of [engine] when it is the live engine of a real combat and the view is ours to drive, else null. */
        @JvmStatic
        fun of(engine: Any?): DashcamCombatPlugin? {
            if (engine !is CombatEngineAPI || engine !== Global.getCombatEngine()) return null
            if (Global.getCurrentState() != GameState.COMBAT) return null
            val camera = engine.customData[CUSTOM_DATA_KEY] as? DashcamCombatPlugin ?: return null
            return camera.takeUnless { engine.viewport.isExternalControl }
        }

        /** The camera of the current combat, see [of]. */
        @JvmStatic
        fun current(): DashcamCombatPlugin? = of(Global.getCombatEngine())

        /** Whether the caller runs on the thread that renders combat (not Fast Rendering's replay thread). */
        @JvmStatic
        fun onGameThread(): Boolean = Thread.currentThread() === gameThread
    }

    private val settings = DashcamSettings
    private lateinit var engine: CombatEngineAPI
    private val rotation = ViewRotation()
    private val background = BackgroundCamera()
    private lateinit var glide: TeleportGlide
    private lateinit var virtualCursor: VirtualCursor

    var mode = settings.startMode
        private set
    /** The player ship the camera last followed; a change eases to the new heading. */
    private var anchor: ShipAPI? = null
    private var lastFrameNanos = 0L

    /** Displayed rotation in degrees: screen = R(angle) * world. */
    val rotationDegrees: Float get() = rotation.degrees
    /** Whether the virtual world-target cursor is currently active and owns aiming. */
    val virtualCursorActive: Boolean get() = ::virtualCursor.isInitialized && virtualCursor.active
    /** Virtual reticle screen X in UI coordinates (rounded), read by VirtualMousePositionPatch. */
    val virtualCursorScreenX: Int get() = virtualCursor.screenPos.x.roundToInt()
    /** Virtual reticle screen Y in UI coordinates (rounded), read by VirtualMousePositionPatch. */
    val virtualCursorScreenY: Int get() = virtualCursor.screenPos.y.roundToInt()

    // ---- per frame ----
    private var frameBegun = false
    /** True while this frame's world is drawn rotated; read by the mouse and reticle patches. */
    var frameActive = false
        private set
    private val vanillaCentre = Vector2f()     // vanilla ortho centre
    private val cameraCentre = Vector2f()      // corrected camera centre
    private var cameraCentreReady = false
    /** Camera look-ahead in world axes (C minus the followed point and the glide). */
    private val lookAhead = Vector2f()
    /** During a world-fixed jump: the lean the camera uses instead of vanilla's (world axes), see [updateLeanOverride]. */
    private var leanOverride: Vector2f? = null
    /** The camera's look-ahead towards the aim point while Dashcam owns it (see [ownsLookAhead]). */
    private val lookAheadControl = LookAhead()
    /**
     * Whether Dashcam drives the look-ahead (vanilla's own update of it is then skipped, see LookAheadPatch): the
     * camera on, following the live player ship, not on its target, not under external control.
     */
    var ownsLookAhead = false
        private set
    /** This frame's world-axis lean from [lookAheadControl]; null when vanilla owns the lean. */
    private var leanNowWorld: Vector2f? = null
    /** The world point the cursor is held on through the current jump. */
    private var jumpCursorWorld: Vector2f? = null
    /** Your mouse target when the player ship's system was last used, until the jump that follows. */
    private var systemAim: Vector2f? = null
    private var systemWasIdle = true
    private var viewWidth = 0f; private var viewHeight = 0f; private var viewMult = 1f
    private var boundsWidth = 0f; private var boundsHeight = 0f
    /** True while CombatEngine.render is executing (viewport widened to [boundsWidth] x [boundsHeight]). */
    private var inWorldRender = false
    /** Between the end of CombatEngine.render and vanilla's next setViewport: other code's viewport orthos get rotated. */
    private var afterWorld = false
    /** The most recent glOrtho was already rotated by [afterOrtho]. */
    private var lastOrthoRotated = false

    // ------------------------------------------------------------------ plugin

    override fun init(engine: CombatEngineAPI) {
        this.engine = engine
        glide = TeleportGlide(engine)
        virtualCursor = VirtualCursor(engine)
        engine.customData[CUSTOM_DATA_KEY] = this
    }

    override fun processInputPreCoreControls(amount: Float, events: List<InputEventAPI>) {
        // The engine can call this before init() on the battle's first frame.
        if (!::engine.isInitialized) return
        val combatUI = engine.combatUI ?: return
        for (event in events) {
            if (event.isConsumed || !event.isKeyDownEvent || event.isRepeat) continue
            if (event.eventValue != settings.toggleKey) continue
            event.consume()
            cycleMode()
            combatUI.addMessage(0, Color.WHITE, "Dashcam: " + mode.label)
        }
        // Immediately restore OS cursor if mode toggled off, menu opened, paused, or focus lost.
        virtualCursor.syncAvailability(mode, validPlayerShip())
    }

    override fun advance(amount: Float, events: List<InputEventAPI>) {
        if (!::engine.isInitialized) return
        // EveryFrameCombatPlugin.advance runs even while paused, guaranteeing OS cursor release on pause/menus.
        virtualCursor.syncAvailability(mode, validPlayerShip())
    }

    override fun renderInUICoords(viewport: ViewportAPI) {
        if (!::virtualCursor.isInitialized) return
        virtualCursor.render()
    }

    /** Cycles World-Locked (vanilla) -> Aim-Locked -> Ship-Locked -> World-Locked. */
    fun cycleMode() {
        mode = Mode.values()[(mode.ordinal + 1) % Mode.values().size]
        rotation.startEasing()
    }

    // ------------------------------------------------------------------ frame update

    /** Advances the camera. Called once per rendered frame, from the first render hook of the frame. */
    private fun beginFrame() {
        if (frameBegun) return
        frameBegun = true
        gameThread = Thread.currentThread()

        // Snapshot vanilla's unwidened viewport set by CombatState at the top of this frame.
        val viewport = engine.viewport
        viewWidth = viewport.visibleWidth
        viewHeight = viewport.visibleHeight
        viewMult = viewport.viewMult
        vanillaCentre.set(viewport.llx + viewWidth / 2f, viewport.lly + viewHeight / 2f)
        if (!cameraCentreReady) {
            cameraCentre.set(vanillaCentre)
            cameraCentreReady = true
        }

        // Real time per rendered frame, not the engine's amount: vanilla scales that by the combat time multiplier
        // (player time dilation such as phase ships, the teleport-cut freeze at 0, speed-up settings and mods), but the
        // camera's smoothing should follow what the eye sees, at the same speed whatever the game speed (it keeps moving
        // through the teleport freeze frame). Paused by the player, the camera stands still with everything else.
        val now = System.nanoTime()
        val realAmount = if (lastFrameNanos == 0L) 0f else min(0.1f, (now - lastFrameNanos) / 1e9f)
        lastFrameNanos = now
        val amount = if (engine.isPaused) 0f else realAmount

        val ship = validPlayerShip()
        val shipValid = ship != null
        if (ship !== anchor) {
            anchor = ship
            rotation.startEasing() // switching ships eases to the new heading instead of snapping
            systemAim = null
            if (ship != null && virtualCursor.active) {
                virtualCursor.recenterAhead(ship, viewHeight)
                lookAheadControl.release()
                leanNowWorld = null
            }
        }
        trackSystemAim(ship)
        val wantRotation = mode != Mode.WORLD_LOCKED && shipValid
        // Jumps are only ours to show while the camera is on; in World-Locked (vanilla), vanilla handles them as usual.
        val jumpShip = if (shipValid && mode != Mode.WORLD_LOCKED) ship else null
        val goal = if (wantRotation) 90f - ship!!.facing else 0f

        glide.update(jumpShip, amount, now)
        if (glide.jumped) chooseCursorMode(ship!!, goal)
        if (!glide.active) virtualCursor.clearPin()
        // A teleport cut snaps the rotation to the new heading, or with cutRotation off turns it there on the spring.
        if (glide.cutStarted && !settings.cutRotation) rotation.startEasing()
        val shipTurning = ship != null && abs(ship.angularVelocity) > SHIP_TURNING_DEGREES_PER_SECOND
        rotation.update(goal, mode, wantRotation, glide.cutting && settings.cutRotation, amount, shipTurning)
        background.update(wantRotation, amount)
        updateLeanOverride(jumpShip)

        ownsLookAhead = jumpShip != null && followsPlayerShip()
        val shipLocked = mode == Mode.SHIP_LOCKED
        val lookAheadGain = when {
            !ownsLookAhead -> 0f
            shipLocked -> settings.lockedLookAhead
            else -> settings.lookAhead
        }
        val lookAheadSmoothTime = if (shipLocked) settings.lockedLookAheadSmoothing else settings.lookAheadSmoothing
        if (!virtualCursor.active) updateCameraCentre()
        val viewOffset = engine.combatUI?.viewMouseOffset
        val currentLeanForCursor = when {
            leanOverride != null -> leanOverride!!
            leanNowWorld != null -> leanNowWorld!!
            viewOffset != null -> Vector2f(viewOffset.x, viewOffset.y).rotate(-rotation.degrees)
            else -> Vector2f()
        }
        virtualCursor.update(
            mode = mode,
            ship = ship,
            rotationDegrees = rotation.degrees,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            lookAheadGain = lookAheadGain,
            currentLeanWorld = currentLeanForCursor,
            freezeInput = glide.frozen,
            screenToWorld = ::screenToWorld
        )
        // If the player broke the teleport pin with mouse movement after a freeze/jump, release leanOverride right away.
        if (leanOverride != null && virtualCursor.active && !virtualCursor.isPinned) {
            leanOverride = null
            jumpCursorWorld = null
        }

        val driveLean = ownsLookAhead && viewOffset != null && !glide.jumped && leanOverride == null
        if (driveLean) {
            val lookAheadAmount = if (glide.frozen) 0f else amount
            val goal = when {
                glide.frozen || engine.isPaused -> {
                    if (shipLocked) Vector2f(lookAheadControl.targetWorld).rotate(rotation.degrees)
                    else Vector2f(lookAheadControl.targetWorld)
                }
                shipLocked -> {
                    val cursorOffset = cursorOffsetInWorld()
                    Vector2f(cursorOffset.x * lookAheadGain, cursorOffset.y * lookAheadGain)
                }
                virtualCursor.active -> {
                    val share = lookAheadGain / (1f + lookAheadGain)
                    Vector2f(virtualCursor.aimOffset.x * share, virtualCursor.aimOffset.y * share)
                }
                else -> {
                    val cursorOffset = cursorOffsetInWorld()
                    Vector2f(cursorOffset.x * lookAheadGain, cursorOffset.y * lookAheadGain).rotate(-rotation.degrees)
                }
            }
            lookAheadControl.update(viewOffset!!, goal, rotation.degrees, lookAheadSmoothTime, lookAheadAmount, inScreenSpace = shipLocked)
            leanNowWorld = Vector2f(lookAheadControl.currentWorld)
        } else {
            lookAheadControl.release()
            leanNowWorld = null
        }

        frameActive = rotation.degrees.getAngleDiff(0f) > 0.001f || background.imageScaled || glide.offset.lengthSquared() > 0.25f
        if (frameActive || virtualCursor.active) {
            updateCameraCentre()
            virtualCursor.updateScreenPosition(::worldToScreen)
        }

        if (FrameTrace.ENABLED) trace(now, ship)
    }

    private fun validPlayerShip(): ShipAPI? {
        val ship = engine.playerShip ?: return null
        return if (ship.isAlive && !ship.isHulk && engine.isEntityInPlay(ship)) ship else null
    }

    /**
     * Whether the player ship landed where you aimed when you used its ship system: within its collision radius of
     * your mouse target at that moment. Then the system jumped onto the cursor, and keeping the cursor on its world
     * point would leave it on your own hull, so the ship-relative aim offset is kept instead. Otherwise (the
     * teleporter moved the destination out of a ship you aimed at, stopped short at its range, or it was not a system
     * jump at all) the cursor stays pinned on what it was over through the glide.
     */
    private fun landedOnSystemAim(ship: ShipAPI): Boolean {
        val aim = systemAim ?: return false
        systemAim = null
        return MathUtils.isWithinRange(ship.location, aim, ship.collisionRadius)
    }

    /** Whether [world] is on screen once the camera centre is at [arrivedCentre] (rotation [angle]). */
    private fun onScreenAfter(world: Vector2f, arrivedCentre: Vector2f, angle: Float): Boolean {
        val fromCentre = (world - arrivedCentre).rotate(angle)
        return abs(fromCentre.x) <= viewWidth / 2f && abs(fromCentre.y) <= viewHeight / 2f
    }

    /** Records your mouse target on the frame the player ship's system starts (leaves idle). */
    private fun trackSystemAim(ship: ShipAPI?) {
        val system = ship?.system
        val idle = system == null || system.state == ShipSystemAPI.SystemState.IDLE
        if (!idle && systemWasIdle) systemAim = Vector2f(ship!!.mouseTarget)
        systemWasIdle = idle
    }

    /** On a jump: whether the cursor stays pinned to its world point or keeps its ship-relative offset. */
    private fun chooseCursorMode(ship: ShipAPI, goal: Float) {
        if (viewWidth <= 0f || landedOnSystemAim(ship)) {
            glide.cursorWorldFixed = false
            jumpCursorWorld = null
            virtualCursor.clearPin()
            return
        }
        val cursorWorld = if (virtualCursor.active) Vector2f(virtualCursor.worldTarget)
        else screenToWorld(Global.getSettings().mouseX.toFloat(), Global.getSettings().mouseY.toFloat())
        val arrivedCentre = ship.location + Vector2f(settledLean(cursorWorld, ship.location, goal)).rotate(-goal)
        glide.cursorWorldFixed = onScreenAfter(cursorWorld, arrivedCentre, goal)
        jumpCursorWorld = if (glide.cursorWorldFixed) cursorWorld else null
        if (glide.cursorWorldFixed && virtualCursor.active) {
            virtualCursor.pinToWorld(cursorWorld)
        } else {
            virtualCursor.clearPin()
        }
    }

    /**
     * The lean (screen axes) at rest with the cursor on world point [point]: its target is k times the cursor's offset
     * from the screen centre (k = the look-ahead's gain), m = R(angle)(point - ship) - lean, so lean = k / (1 + k) of
     * R(angle)(point - ship).
     */
    private fun settledLean(point: Vector2f, shipLocation: Vector2f, angle: Float): Vector2f {
        val gain = when {
            !ownsLookAhead -> VanillaAimLean.SCALE
            mode == Mode.SHIP_LOCKED -> settings.lockedLookAhead
            else -> settings.lookAhead
        }
        return (point - shipLocation).rotate(angle).scale(gain / (1f + gain)) as Vector2f
    }

    /** The camera follows the live player ship the normal way (vanilla's own lean modes otherwise keep the lean). */
    private fun followsPlayerShip(): Boolean {
        val combatUI = engine.combatUI ?: return false
        if (combatUI.entityToFollowV2 != null || engine.viewport.isExternalControl) return false
        if (viewOnTargetFailed) return true
        return try {
            combatUI.invoke("isViewOnTarget") != true
        } catch (error: Throwable) {
            viewOnTargetFailed = true
            Global.getLogger(DashcamCombatPlugin::class.java).warn("Dashcam: cannot read view-on-target, assuming off", error)
            true
        }
    }
    private var viewOnTargetFailed = false

    /** The cursor's offset from the screen centre in world units, screen axes (fallback when virtual cursor is off). */
    private fun cursorOffsetInWorld(): Vector2f {
        val settings = Global.getSettings()
        val viewport = engine.viewport
        return Vector2f(
            (settings.mouseX - settings.screenWidth / 2f) / viewport.worldXtoScreenX * viewport.viewMult,
            (settings.mouseY - settings.screenHeight / 2f) / viewport.worldYtoScreenY * viewport.viewMult
        )
    }

    /**
     * While the cursor is world-fixed through a jump, the camera's lean is held at rest for the cursor's world point,
     * and vanilla's lean is set to the same value, so nothing eases during or after the jump and vanilla carries on
     * from there. The change to it at the start is shown by the glide (or at once in a cut).
     */
    private fun updateLeanOverride(ship: ShipAPI?) {
        val point = jumpCursorWorld
        if (ship == null || point == null || !glide.cursorWorldFixed || !glide.active) {
            leanOverride = null
            if (!glide.active) jumpCursorWorld = null
            return
        }
        val lean = settledLean(point, ship.location, rotation.degrees)
        if (!VanillaAimLean.settle(engine, lean)) {
            leanOverride = null
            return
        }
        val worldLean = Vector2f(lean).rotate(-rotation.degrees)
        if (leanOverride == null && !(glide.cutting && settings.cutPosition)) {
            val change = worldLean - lookAhead
            glide.absorb(change)
        }
        leanOverride = worldLean
    }

    private var traceFrame = 0
    /** Debug trace: where the last rendered frame drew the player ship (window pixels, y up) and its camera centre. */
    private val drawnShip = Vector2f(Float.NaN, Float.NaN)
    private val drawnCamera = Vector2f(Float.NaN, Float.NaN)

    private fun recordDrawnFrame() {
        drawnCamera.set(cameraCentre)
        val ship = engine.playerShip ?: return
        val onScreen = worldToScreen(ship.location)
        val pixelsPerUiUnit = Display.getWidth() / Global.getSettings().screenWidth
        drawnShip.set(onScreen.x * pixelsPerUiUnit, onScreen.y * pixelsPerUiUnit)
    }

    /** One debug trace line for this frame (see [FrameTrace]). */
    private fun trace(now: Long, ship: ShipAPI?) {
        val shipScreen = ship?.let { worldToScreen(it.location).scale(Display.getWidth() / Global.getSettings().screenWidth) as Vector2f }
        val aim = ship?.mouseTarget
        FrameTrace.line(now, listOf(
            FrameTrace.time(now), traceFrame++, mode, virtualCursor.active, rotation.degrees, ship?.facing, ship?.angularVelocity,
            shipScreen?.x, shipScreen?.y, virtualCursor.traceDx, virtualCursor.traceDy,
            virtualCursor.screenPos.x, virtualCursor.screenPos.y,
            virtualCursor.aimOffset.x, virtualCursor.aimOffset.y,
            virtualCursor.worldTarget.x, virtualCursor.worldTarget.y,
            lookAhead.x, lookAhead.y, aim?.x, aim?.y, ship?.location?.x, ship?.location?.y,
            drawnShip.x, drawnShip.y, drawnCamera.x, drawnCamera.y,
            lookAheadControl.currentWorld.x, lookAheadControl.currentWorld.y,
            lookAheadControl.targetWorld.x, lookAheadControl.targetWorld.y
        ))
    }

    /** Computes the corrected camera centre C from vanilla's followed entity, our world-axis look-ahead, and glide. */
    private fun updateCameraCentre() {
        val followed = engine.combatUI?.entityToFollowV2?.location ?: engine.playerShip?.location ?: vanillaCentre
        val worldLean = leanOverride ?: leanNowWorld ?: (vanillaCentre - followed).rotate(-rotation.degrees)
        lookAhead.set(worldLean)
        cameraCentre.set(lookAhead + followed + glide.offset)
        cameraCentreReady = true
    }

    // ------------------------------------------------------------------ background hooks

    /** The background corner for this frame, or null to keep vanilla's; see [BackgroundCamera]. */
    private fun backgroundCorner(vanillaLeft: Float, vanillaBottom: Float): Vector2f? {
        beginFrame()
        return background.prepare(vanillaLeft, vanillaBottom, frameActive, cameraCentre, rotation.degrees)
    }

    /** Before CombatEngine.updateStarfield(x, y, width, height): the region to spawn starfield particles in, or null. */
    fun beforeUpdateStarfield(x: Float, y: Float, width: Float, height: Float): FloatArray? {
        backgroundCorner(x, y) ?: return null
        return background.starfieldRegion(width, height)
    }

    /** Before CombatEngine.renderBG(left, bottom): the corner renderBG should use instead, or null. */
    fun beforeBackground(backgroundLeft: Float, backgroundBottom: Float): Vector2f? {
        val corner = backgroundCorner(backgroundLeft, backgroundBottom) ?: return null
        background.applyProjection(backgroundLeft, backgroundBottom)
        return corner
    }

    /** Around the background image draw inside renderBG. */
    fun drawBackgroundImage(x: Float, y: Float, imageWidth: Float?, imageHeight: Float?, draw: (Float, Float) -> Unit) =
        background.drawImage(x, y, imageWidth, imageHeight, draw)

    // ------------------------------------------------------------------ world hooks

    /** Before CombatEngine.render: move the camera point, widen the viewport for culling, apply the transform. */
    fun beforeWorldRender() {
        gameThread = Thread.currentThread()
        beginFrame()
        if (!frameActive) return

        if (FrameTrace.ENABLED) recordDrawnFrame()
        val viewport = engine.viewport
        // Axis-aligned box around the rotated screen, so isNearViewport and other culling keep the corners.
        val axis = rotation.degrees.getUnitVectorAtDegreeAngle()
        boundsWidth = viewWidth * abs(axis.x) + viewHeight * abs(axis.y)
        boundsHeight = viewWidth * abs(axis.y) + viewHeight * abs(axis.x)
        viewport.set(cameraCentre.x - boundsWidth / 2f, cameraCentre.y - boundsHeight / 2f, boundsWidth, boundsHeight)
        viewport.viewMult = viewMult
        inWorldRender = true

        applyWorldTransform()
    }

    /** After CombatEngine.render: the unrotated screen rectangle centred on the corrected camera point. */
    fun afterWorldRender() {
        inWorldRender = false
        frameBegun = false
        background.endFrame()
        if (!frameActive) return
        val viewport = engine.viewport
        viewport.set(cameraCentre.x - viewWidth / 2f, cameraCentre.y - viewHeight / 2f, viewWidth, viewHeight)
        viewport.viewMult = viewMult
        afterWorld = true
    }

    /** Before CombatEngine.setViewport, which vanilla calls at the start of each combat frame. */
    fun onVanillaViewportSet() {
        inWorldRender = false
        afterWorld = false
        lastOrthoRotated = false
    }

    /** Before CombatEngine.renderAboveWidgetsInEngineCoords: vanilla re-opens the same world ortho centred on Cv. */
    fun beforeWorldOverlay() {
        if (frameActive && !lastOrthoRotated) {
            applyWorldTransform()
        }
    }

    /**
     * After any GL11.glOrtho on the game thread. Many mods draw world-space overlays from a plugin's advance() or
     * renderInUICoords() by resetting the matrices and calling glOrtho(viewport.getLLX(), ...), which bypasses the
     * rotation applied during CombatEngine.render. When such an ortho matches the world view exactly (size and centre
     * on C or Cv), multiply the current (projection) matrix by T(orthoCentre) R(angle) T(-C), the same mapping the
     * world was drawn with.
     */
    fun afterOrtho(left: Double, right: Double, bottom: Double, top: Double) {
        lastOrthoRotated = false
        if (!frameActive) return
        val orthoWidth = (right - left).toFloat()
        val orthoHeight = (top - bottom).toFloat()
        val centre = Vector2f(((left + right) / 2.0).toFloat(), ((bottom + top) / 2.0).toFloat())
        if (inWorldRender) {
            // World-space offscreen FBO passes inside CombatEngine.render (e.g. GraphicsLib's foreground, normal,
            // surface, and distortion buffers) build glOrtho from the widened culling viewport. Scale back from
            // (boundsWidth, boundsHeight) to (viewWidth, viewHeight) and apply the view rotation so the offscreen
            // buffer aligns pixel-for-pixel with the rotated screen.
            if (viewWidth <= 0f || viewHeight <= 0f) return
            if (abs(orthoWidth - boundsWidth) > 0.5f || abs(orthoHeight - boundsHeight) > 0.5f) return
            if (!MathUtils.isWithinRange(centre, cameraCentre, 0.5f)) return
            GL11.glTranslatef(centre.x, centre.y, 0f)
            GL11.glScalef(boundsWidth / viewWidth, boundsHeight / viewHeight, 1f)
            GL11.glRotatef(rotation.degrees, 0f, 0f, 1f)
            GL11.glTranslatef(-cameraCentre.x, -cameraCentre.y, 0f)
            lastOrthoRotated = true
            return
        }
        if (!afterWorld) return
        if (abs(orthoWidth - viewWidth) > 0.5f || abs(orthoHeight - viewHeight) > 0.5f) return
        val centredOnCamera = MathUtils.isWithinRange(centre, cameraCentre, 0.5f)
        if (!centredOnCamera && !MathUtils.isWithinRange(centre, vanillaCentre, 0.5f)) return
        rotateWorldInto(centre)
        lastOrthoRotated = true
    }

    /**
     * Multiplies the projection matrix (just set by vanilla's world ortho) by T(Cv) R(angle) T(-C); vanilla's matrix
     * pop at the end of the pass undoes it. It goes on the projection, not the modelview, because renderers reset the
     * modelview: Fast Rendering's particle renderer (explosions, smoke, contrails) does glLoadIdentity before drawing
     * vertices it computed in world coordinates, which would drop a modelview rotation.
     */
    private fun applyWorldTransform() {
        GL11.glMatrixMode(GL11.GL_PROJECTION)
        rotateWorldInto(vanillaCentre)
        GL11.glMatrixMode(GL11.GL_MODELVIEW)
    }

    /** Multiplies the current matrix by T(orthoCentre) R(angle) T(-C). */
    private fun rotateWorldInto(orthoCentre: Vector2f) {
        GL11.glTranslatef(orthoCentre.x, orthoCentre.y, 0f)
        GL11.glRotatef(rotation.degrees, 0f, 0f, 1f)
        GL11.glTranslatef(-cameraCentre.x, -cameraCentre.y, 0f)
    }

    // ------------------------------------------------------------------ screen-space conversions

    /**
     * The world point that an unrotated camera centred on C would show where [world] appears under the rotated view:
     * C + R(angle)(world - C). For screen-space code that projects and clamps against the viewport rectangle itself.
     */
    fun apparentPosition(world: Vector2f): Vector2f = (world - cameraCentre).rotate(rotation.degrees) + cameraCentre

    /** Where a world point actually appears on screen under the rotated view (UI coordinates, origin bottom left). */
    fun worldToScreen(world: Vector2f): Vector2f {
        val viewport = engine.viewport
        val fromCamera = (world - cameraCentre).rotate(rotation.degrees)
        return Vector2f(
            Global.getSettings().screenWidth / 2f + fromCamera.x * viewport.worldXtoScreenX / viewMult,
            Global.getSettings().screenHeight / 2f + fromCamera.y * viewport.worldYtoScreenY / viewMult
        )
    }

    /**
     * The lower-left corner an unrotated viewport (same size and zoom) must have so that vanilla's per-axis
     * world-to-screen math puts [world] exactly where it appears on screen. Used to place screen-space overlays
     * (reticles, ship info) at the right spot while keeping them upright.
     */
    fun viewportCornerShowingAt(world: Vector2f): Vector2f {
        val viewport = engine.viewport
        val onScreen = worldToScreen(world)
        return Vector2f(
            world.x - onScreen.x / viewport.worldXtoScreenX * viewMult,
            world.y - onScreen.y / viewport.worldYtoScreenY * viewMult
        )
    }

    /**
     * Screen point to world under the rotated view: vanilla's per-axis formula on the unrotated screen rectangle
     * centred on C (whether or not the viewport is widened right now), then rotated back about C.
     */
    fun screenToWorld(screenX: Float, screenY: Float): Vector2f {
        val viewport = engine.viewport
        val unrotated = Vector2f(
            screenX / viewport.worldXtoScreenX * viewMult + cameraCentre.x - viewWidth / 2f,
            screenY / viewport.worldYtoScreenY * viewMult + cameraCentre.y - viewHeight / 2f
        )
        return unrotated.rotateAroundPivot(cameraCentre, -rotation.degrees)
    }

    /**
     * Where the mouse aims. While the virtual world-target cursor is active, returns its exact world point directly
     * (zero round-trip quantization and zero look-ahead coupling). Otherwise (paused, menus, or virtual cursor
     * disabled) converts the real OS screen coordinate through the rotated camera.
     */
    fun mouseToWorld(screenX: Float, screenY: Float): Vector2f {
        if (virtualCursor.active) return Vector2f(virtualCursor.worldTarget)
        if (engine.isPaused || glide.cursorWorldFixed) return screenToWorld(screenX, screenY)
        return screenToWorld(screenX, screenY) - glide.offset
    }
}
