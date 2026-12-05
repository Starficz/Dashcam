package org.starficz.dashcam.patches

import com.fs.starfarer.api.Global
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.After
import patchlib.api.patch.Patch

/**
 * Screen-to-world conversion for the mouse under the rotated view.
 *
 * ViewportAPI converts one axis at a time, which cannot express a rotation. Every vanilla combat caller converts the
 * mouse position (InputEvent.getMouseX/Y, the same values as SettingsAPI.getMouseX/Y), so when the argument is
 * exactly the current mouse coordinate it is paired with the other mouse coordinate and the rotated result returned.
 * Any other argument keeps vanilla's value.
 *
 * Target: com.fs.starfarer.combat.CombatViewport (DoNotObfuscate, inferred-stable), with methods that ViewportAPI
 * requires (stable).
 */
@Patch(target = ClassMatch(typeName = "com.fs.starfarer.combat.CombatViewport"))
object CombatViewportMousePatch {

    @JvmStatic
    @After(target = MethodMatch(methodName = "convertScreenXToWorldX", parameterTypes = [Float::class]))
    fun afterScreenX(context: AfterContext) {
        val camera = activeCamera(context.self) ?: return
        val screenX = context.getArg(0) as Float
        val settings = Global.getSettings()
        if (screenX != settings.mouseX.toFloat()) return
        context.returnValue = camera.mouseToWorld(screenX, settings.mouseY.toFloat()).x
    }

    @JvmStatic
    @After(target = MethodMatch(methodName = "convertScreenYToWorldY", parameterTypes = [Float::class]))
    fun afterScreenY(context: AfterContext) {
        val camera = activeCamera(context.self) ?: return
        val screenY = context.getArg(0) as Float
        val settings = Global.getSettings()
        if (screenY != settings.mouseY.toFloat()) return
        context.returnValue = camera.mouseToWorld(settings.mouseX.toFloat(), screenY).y
    }

    /** The camera of the combat whose viewport [self] is, while its view is rotated or virtual cursor is active, else null. */
    private fun activeCamera(self: Any?): DashcamCombatPlugin? {
        val engine = Global.getCombatEngine() ?: return null
        if (engine.viewport !== self) return null
        return DashcamCombatPlugin.of(engine)?.takeIf { it.frameActive || it.virtualCursorActive }
    }
}
