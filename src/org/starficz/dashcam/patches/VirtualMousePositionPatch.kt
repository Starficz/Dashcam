package org.starficz.dashcam.patches

import com.fs.starfarer.api.input.InputEventAPI
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.AfterContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.match.StaticType
import patchlib.api.patch.After
import patchlib.api.patch.Patch

/**
 * Exposes the virtual world-target cursor's projected screen coordinates through vanilla's mouse-position getters
 * while Dashcam's virtual cursor is active in live combat.
 *
 * CombatState reads the mouse screen position directly through this class's static `getMouseX()` / `getMouseY()`
 * (and `StarfarerSettings.getMouseX()` / `getMouseY()` delegates to them too). Returning the virtual reticle's
 * projected UI coordinates while grabbed keeps ship hover, target reticles, view-on-target pan, LazyLib, and other
 * mods reading `SettingsAPI.getMouseX/Y` aligned with the virtual reticle. Outside active virtual-cursor flight
 * (menus, pause, command UI, Dashcam Off, campaign, title screen), the real OS mouse passes through untouched.
 *
 * Target: the sole implementation of `com.fs.starfarer.api.input.InputEventAPI` (0.98.5a-RC4 Windows:
 * `com.fs.starfarer.util.oOOO.C`), matched by its stable API supertype and its readable static methods
 * `getMouseX()` / `getMouseY()` (inferred-stable; re-check after game updates).
 */
@Patch(target = ClassMatch(subtype = InputEventAPI::class))
object VirtualMousePositionPatch {

    @JvmStatic
    @After(target = MethodMatch(
        methodName = "getMouseX",
        parameterCount = 0,
        returnType = Int::class,
        staticType = StaticType.STATIC
    ))
    fun afterGetMouseX(context: AfterContext) {
        if (!DashcamCombatPlugin.onGameThread()) return
        val camera = DashcamCombatPlugin.current()?.takeIf { it.virtualCursorActive } ?: return
        context.returnValue = camera.virtualCursorScreenX
    }

    @JvmStatic
    @After(target = MethodMatch(
        methodName = "getMouseY",
        parameterCount = 0,
        returnType = Int::class,
        staticType = StaticType.STATIC
    ))
    fun afterGetMouseY(context: AfterContext) {
        if (!DashcamCombatPlugin.onGameThread()) return
        val camera = DashcamCombatPlugin.current()?.takeIf { it.virtualCursorActive } ?: return
        context.returnValue = camera.virtualCursorScreenY
    }
}
