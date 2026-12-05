package org.starficz.dashcam.patches

import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Patch

/**
 * [GlOrthoPatch] for players running Fast Rendering. Its agent rewrites every org/lwjgl/opengl/GL11 reference in game
 * and mod classes to its own bridge class, so LWJGL's GL11.glOrtho is never reached and the bridge's glOrtho
 * (a static wrapper that forwards to Fast Rendering's renderer) is hooked instead. Without Fast Rendering this class
 * never loads and the patch does nothing.
 *
 * Target: com.genir.renderer.bridge.opengl.GL11 from Fast Rendering (seen in 0.9.8; another mod's internal class, so
 * re-check after Fast Rendering updates: if it is renamed, overlays drawn with their own viewport ortho stop rotating).
 */
@Patch(target = ClassMatch(typeName = "com.genir.renderer.bridge.opengl.GL11"))
object FastRenderingOrthoPatch {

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
