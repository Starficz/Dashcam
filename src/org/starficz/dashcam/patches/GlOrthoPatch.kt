package org.starficz.dashcam.patches

import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Patch

/**
 * Rotates world-space overlays that other code draws outside CombatEngine.render with its own projection built from
 * the combat viewport, e.g. Leading Pip's lead pips: glLoadIdentity + glOrtho(viewport.getLLX(), ...) in a combat
 * plugin's advance(). Only orthos that exactly match the current world view are touched (see DashcamCombatPlugin.afterOrtho);
 * the call itself always runs unchanged.
 *
 * Target: org.lwjgl.opengl.GL11.glOrtho(double x6), LWJGL 2's public API (stable).
 */
@Patch(target = ClassMatch(typeName = "org.lwjgl.opengl.GL11"))
object GlOrthoPatch {

    @JvmStatic
    @After(target = MethodMatch(
        methodName = "glOrtho",
        parameterTypes = [Double::class, Double::class, Double::class, Double::class, Double::class, Double::class]
    ))
    fun afterGlOrtho(context: AfterContext) {
        if (!DashcamCombatPlugin.onGameThread()) return
        val camera = DashcamCombatPlugin.current() ?: return
        camera.afterOrtho(
            context.getArg(0) as Double, context.getArg(1) as Double,
            context.getArg(2) as Double, context.getArg(3) as Double
        )
    }
}
