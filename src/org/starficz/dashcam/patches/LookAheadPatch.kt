package org.starficz.dashcam.patches

import com.fs.starfarer.api.combat.CombatViewOffsetAPI
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.BeforeContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.Before
import patchlib.api.patch.Patch

/**
 * Hands the camera's look-ahead to Dashcam: while Dashcam owns the camera ([DashcamCombatPlugin.ownsLookAhead]),
 * vanilla's per-frame update of its aim lean (dead zone, slow easing) is skipped, and Dashcam writes the lean itself
 * through CombatViewOffsetAPI.setCurr ([org.starficz.dashcam.camera.LookAhead]). Otherwise (camera off, view on
 * target, following another entity, external control, no live player ship) vanilla's update runs as usual.
 *
 * Target: advance(float, float) of CombatViewOffsetAPI implementations (public API, stable). 0.98.5a-RC4 Windows:
 * the only implementation is com.fs.starfarer.combat.D, advanced once per frame by CombatState.
 */
@Patch(target = ClassMatch(subtype = CombatViewOffsetAPI::class))
object LookAheadPatch {

    @JvmStatic
    @Before(target = MethodMatch(methodName = "advance", parameterTypes = [Float::class, Float::class]))
    fun beforeAdvance(context: BeforeContext) {
        if (!context.isMostDerivedCall) return
        if (DashcamCombatPlugin.current()?.ownsLookAhead == true) context.skipOriginal(null)
    }
}
