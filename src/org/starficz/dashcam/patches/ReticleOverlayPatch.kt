package org.starficz.dashcam.patches

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.CombatEntityAPI
import com.fs.starfarer.api.combat.ShipAPI
import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.context.BeforeContext
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Before
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall
import patchlib.api.query.FieldQuery

/**
 * Target reticles and their info panels (name, weapons, flux / hull, CR, officer portrait, armor schematic) are drawn
 * in screen space at the target's position, projected one axis at a time from the viewport. Under the rotated view
 * that position is wrong, but the panels themselves are text to be read, so they must stay upright.
 *
 * Before each reticle draws, the viewport is shifted (not rotated) so vanilla's own projection lands on the target's
 * real on-screen position; vanilla's screen-edge clamping then also works against the real screen. The viewport is
 * restored right after. The armor schematic is the one element that shows the ship's shape, so its rotation gets the
 * view angle added to match the ship as it appears on screen.
 *
 * Target class: the per-target reticle renderer, the only class in com.fs.starfarer.renderers with a method of shape
 * (float, float, Vector2f, boolean, Vector2f) -> void. 0.98.5a-RC6 Windows: com.fs.starfarer.renderers.oOOO.I. Inferred by shape; re-check after game
 * updates.
 */
@Patch(
    target = ClassMatch(
        packageName = "com.fs.starfarer.renderers",
        packageRecursive = true,
        methodMatches = [MethodMatch(
            parameterTypes = [Float::class, Float::class, Vector2f::class, Boolean::class, Vector2f::class],
            returnTypeName = "void"
        )]
    )
)
object ReticleOverlayPatch {
    private val SHIP_FIELD = FieldQuery.create().subtype(ShipAPI::class.java).build()
    private const val SAVED_VIEWPORT = "dashcam_reticleViewport"

    @JvmStatic
    @Before(target = MethodMatch(
        parameterTypes = [Float::class, Float::class, Vector2f::class, Boolean::class, Vector2f::class],
        returnTypeName = "void"
    ))
    fun beforeRenderReticle(context: BeforeContext) {
        val engine = Global.getCombatEngine() ?: return
        val camera = DashcamCombatPlugin.of(engine)?.takeIf { it.frameActive } ?: return
        // Snapped onto a UI icon: vanilla draws at that screen position, nothing to move.
        if (context.getArg(3) as Boolean && context.getArg(4) != null) return
        if (!context.hasField(SHIP_FIELD)) return
        val ship = context.getField<Any?>(SHIP_FIELD).get() as? ShipAPI ?: return

        val viewport = engine.viewport
        val savedViewport = floatArrayOf(viewport.llx, viewport.lly, viewport.visibleWidth, viewport.visibleHeight, viewport.viewMult)
        val corner = camera.viewportCornerShowingAt(ship.location)
        viewport.set(corner.x, corner.y, savedViewport[2], savedViewport[3])
        viewport.viewMult = savedViewport[4]
        context.setLocal(SAVED_VIEWPORT, savedViewport)
    }

    @JvmStatic
    @After(target = MethodMatch(
        parameterTypes = [Float::class, Float::class, Vector2f::class, Boolean::class, Vector2f::class],
        returnTypeName = "void"
    ))
    fun afterRenderReticle(context: AfterContext) {
        val savedViewport = context.getLocal<FloatArray?>(SAVED_VIEWPORT) ?: return
        val viewport = Global.getCombatEngine()?.viewport ?: return
        viewport.set(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3])
        viewport.viewMult = savedViewport[4]
    }

    /** The armor schematic is rotated by its ship's facing; add the view angle so it matches the ship on screen. */
    @JvmStatic
    @RedirectMethodCall(
        call = MethodMatch(methodName = "getFacing", parameterCount = 0),
        owner = ClassMatch(subtype = CombatEntityAPI::class)
    )
    fun redirectSchematicFacing(context: MethodCallContext) {
        val facing = context.call() as Float
        val camera = DashcamCombatPlugin.current()?.takeIf { it.frameActive }
        context.setResult(if (camera != null) facing + camera.rotationDegrees else facing)
    }
}
