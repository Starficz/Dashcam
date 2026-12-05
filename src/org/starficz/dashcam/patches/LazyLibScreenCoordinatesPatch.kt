package org.starficz.dashcam.patches

import com.fs.starfarer.api.Global
import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Patch

/**
 * World/screen conversion for other mods' screen-space overlays under the rotated view. LazyLib's helpers convert one
 * axis at a time through the viewport, which cannot express a rotation; they take the whole point, though, so the
 * result is replaced with the rotated conversion. Mods that place markers through them (e.g. QoL Pack's heading arrow)
 * then draw at the ship's real on-screen position.
 *
 * Target: org.lazywizard.lazylib.combat.CombatUtils from LazyLib (public API, stable).
 */
@Patch(target = ClassMatch(typeName = "org.lazywizard.lazylib.combat.CombatUtils"))
object LazyLibScreenCoordinatesPatch {

    @JvmStatic
    @After(target = MethodMatch(methodName = "toScreenCoordinates", parameterTypes = [Vector2f::class]))
    fun afterToScreen(context: AfterContext) {
        val camera = activeCamera() ?: return
        context.returnValue = camera.worldToScreen(context.getArg(0) as Vector2f)
    }

    @JvmStatic
    @After(target = MethodMatch(methodName = "toWorldCoordinates", parameterTypes = [Vector2f::class]))
    fun afterToWorld(context: AfterContext) {
        val camera = activeCamera() ?: return
        val screen = context.getArg(0) as Vector2f
        val settings = Global.getSettings()
        val isMouse = screen.x == settings.mouseX.toFloat() && screen.y == settings.mouseY.toFloat()
        context.returnValue = if (isMouse) camera.mouseToWorld(screen.x, screen.y) else camera.screenToWorld(screen.x, screen.y)
    }

    private fun activeCamera(): DashcamCombatPlugin? {
        if (!DashcamCombatPlugin.onGameThread()) return null
        return DashcamCombatPlugin.current()?.takeIf { it.frameActive || it.virtualCursorActive }
    }
}
