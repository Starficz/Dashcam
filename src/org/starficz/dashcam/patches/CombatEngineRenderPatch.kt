package org.starficz.dashcam.patches

import org.starficz.dashcam.DashcamCombatPlugin
import org.starficz.dashcam.util.ReflectionUtils.invoke
import patchlib.api.context.AfterContext
import patchlib.api.context.BeforeContext
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Before
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * Rotates the combat world while it renders. CombatState wraps each of these calls in its own push / ortho / pop, so
 * the transform multiplied onto the projection here is undone by vanilla's matrix pop right after.
 *
 * Targets (inferred, re-check after game updates): com.fs.starfarer.combat.CombatEngine and its methods
 * updateStarfield(float x4), renderBG(float, float), render(boolean), setViewport(float x4) and
 * renderAboveWidgetsInEngineCoords(), unobfuscated on 0.98.5a-RC6; inside renderBG, the background image's
 * renderNoBlendOrRotate call (Sprite / WarpingSpriteRendererUtil, readable names).
 */
@Patch(target = ClassMatch(typeName = "com.fs.starfarer.combat.CombatEngine"))
object CombatEngineRenderPatch {

    @JvmStatic
    @Before(target = MethodMatch(methodName = "renderBG", parameterTypes = [Float::class, Float::class]))
    fun beforeRenderBG(context: BeforeContext) {
        val camera = DashcamCombatPlugin.of(context.self) ?: return
        val corner = camera.beforeBackground(context.getArg(0) as Float, context.getArg(1) as Float) ?: return
        context.setArg(0, corner.x)
        context.setArg(1, corner.y)
    }

    /**
     * The background image draw inside renderBG (Sprite or WarpingSpriteRendererUtil renderNoBlendOrRotate): scaled
     * on its own to cover the rotated screen corners, so the planets and starfield drawn after it keep their size.
     */
    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "renderBG", parameterTypes = [Float::class, Float::class]),
        call = MethodMatch(methodName = "renderNoBlendOrRotate")
    )
    fun redirectBackgroundImage(context: MethodCallContext) {
        val camera = DashcamCombatPlugin.of(context.self)
        if (camera == null) {
            context.call()
            return
        }
        // Sprite.renderNoBlendOrRotate(x, y), or WarpingSpriteRendererUtil.renderNoBlendOrRotate(sprite, x, y).
        val args = context.callArgs
        val xIndex = args.size - 2
        val sprite = if (args.size == 3) args[0] else context.callReceiver
        val width = runCatching { sprite?.invoke("getWidth") as? Float }.getOrNull()
        val height = runCatching { sprite?.invoke("getHeight") as? Float }.getOrNull()
        camera.drawBackgroundImage(args[xIndex] as Float, args[xIndex + 1] as Float, width, height) { x, y ->
            context.setCallArg(xIndex, x)
            context.setCallArg(xIndex + 1, y)
            context.call()
        }
    }

    /**
     * CombatState calls this right before renderBG, with the same background corner: the starfield layers spawn and
     * keep their particles in this region. It gets our corner, widened to the rotated screen when rotating.
     */
    @JvmStatic
    @Before(target = MethodMatch(methodName = "updateStarfield", parameterTypes = [Float::class, Float::class, Float::class, Float::class]))
    fun beforeUpdateStarfield(context: BeforeContext) {
        val camera = DashcamCombatPlugin.of(context.self) ?: return
        val region = camera.beforeUpdateStarfield(
            context.getArg(0) as Float, context.getArg(1) as Float, context.getArg(2) as Float, context.getArg(3) as Float
        ) ?: return
        for (index in 0..3) context.setArg(index, region[index])
    }

    @JvmStatic
    @Before(target = MethodMatch(methodName = "render", parameterTypes = [Boolean::class]))
    fun beforeRender(context: BeforeContext) {
        DashcamCombatPlugin.of(context.self)?.beforeWorldRender()
    }

    @JvmStatic
    @After(target = MethodMatch(methodName = "render", parameterTypes = [Boolean::class]))
    fun afterRender(context: AfterContext) {
        DashcamCombatPlugin.of(context.self)?.afterWorldRender()
    }

    /** CombatState calls this at the start of every frame, before any rendering. */
    @JvmStatic
    @Before(target = MethodMatch(methodName = "setViewport", parameterTypes = [Float::class, Float::class, Float::class, Float::class]))
    fun beforeSetViewport(context: BeforeContext) {
        DashcamCombatPlugin.of(context.self)?.onVanillaViewportSet()
    }

    /** Sun glows: drawn in a second world-space ortho after the UI pass. */
    @JvmStatic
    @Before(target = MethodMatch(methodName = "renderAboveWidgetsInEngineCoords", parameterCount = 0))
    fun beforeRenderAboveWidgets(context: BeforeContext) {
        DashcamCombatPlugin.of(context.self)?.beforeWorldOverlay()
    }
}
