package org.starficz.dashcam.patches

import org.starficz.dashcam.DashcamCombatPlugin
import org.starficz.dashcam.camera.VirtualCursor
import patchlib.api.context.AfterContext
import patchlib.api.context.ExceptContext
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.match.StaticType
import patchlib.api.patch.After
import patchlib.api.patch.Except
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * Guarantees the OS mouse is returned cleanly when leaving combat, and suppresses vanilla's software cursor sprite
 * while Dashcam renders its own virtual world-target reticle.
 *
 * 1. `traverse()` exit / exception: `EveryFrameCombatPlugin` has no end-of-combat hook, so `@After` and `@Except` on
 *    `CombatState.traverse()` ensure `Mouse.setGrabbed(false)` always runs no matter how combat ends.
 * 2. Software cursor suppression: when the player has `"useSoftwareMouseCursor"` enabled in Starsector settings,
 *    `CombatState.traverse()` draws a second cursor sprite at raw `Mouse.getX()/getY()`. Returning `false` for that
 *    setting check while Dashcam's virtual cursor is active prevents a duplicate phantom cursor; the instant a menu
 *    or pause releases the virtual cursor, vanilla's software cursor resumes normally.
 *
 * Target: `com.fs.starfarer.combat.CombatState` (`traverse()` implements `AppState.traverse()`, stable) and its
 * static boolean setting lookup on `com.fs.starfarer.settings.StarfarerSettings` (0.98.5a-RC4 Windows:
 * `StarfarerSettings.Õ00000(String)`; matched by owner + `(String) -> boolean` static shape, inferred; re-check
 * after game updates).
 */
@Patch(target = ClassMatch(typeName = "com.fs.starfarer.combat.CombatState"))
object CombatStateCursorPatch {

    @JvmStatic
    @After(target = MethodMatch(methodName = "traverse", parameterCount = 0, returnType = String::class))
    fun afterTraverse(context: AfterContext) {
        VirtualCursor.forceRelease()
    }

    @JvmStatic
    @Except(target = MethodMatch(methodName = "traverse", parameterCount = 0, returnType = String::class))
    fun exceptTraverse(context: ExceptContext) {
        VirtualCursor.forceRelease()
    }

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "traverse", parameterCount = 0, returnType = String::class),
        call = MethodMatch(
            parameterTypes = [String::class],
            returnType = Boolean::class,
            staticType = StaticType.STATIC
        ),
        owner = ClassMatch(typeName = "com.fs.starfarer.settings.StarfarerSettings")
    )
    fun redirectSoftwareCursorSetting(context: MethodCallContext) {
        if (context.getCallArg(0) == "useSoftwareMouseCursor" &&
            DashcamCombatPlugin.current()?.virtualCursorActive == true
        ) {
            context.setResult(false)
            return
        }
        context.setResult(context.call())
    }
}
