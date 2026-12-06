package org.starficz.dashcam.patches

import com.fs.starfarer.api.combat.CombatViewOffsetAPI
import com.fs.starfarer.api.combat.ShipSystemAPI
import org.starficz.dashcam.DashcamCombatPlugin
import org.starficz.dashcam.DashcamSettings
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * Vanilla's own teleport camera smoothing, replaced by Dashcam's glide.
 *
 * When the player's ship teleports (TELEPORTER-type systems such as the Hyperion's Phase Teleporter), the system's
 * systemActivated() adds old position - new position to the camera's mouse look-ahead offset through
 * CombatViewOffsetAPI.setCurr, and vanilla's offset smoothing then glides the view. That offset is in world axes, but
 * Dashcam treats the look-ahead offset as screen axes and rotates it with the view, so under rotation the camera
 * would jump; the mod's own glide would also add the same displacement a second time. While the mod drives the
 * camera, that one call is skipped and the glide (world axes, cursor-locked) does the job alone. With the camera off
 * or under external control, vanilla runs as is.
 *
 * Host: systemActivated() of the engine's ship systems (subtype ShipSystemAPI). Call: CombatViewOffsetAPI.setCurr
 * (public API, stable). 0.98.5a-RC6 Windows: the teleporter is com.fs.starfarer.combat.systems.int, and it is the
 * only systemActivated() calling setCurr. Re-check after game updates that teleports still go through setCurr.
 */
@Patch(target = ClassMatch(subtype = ShipSystemAPI::class))
object TeleporterCameraPatch {

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(methodName = "systemActivated", parameterCount = 0),
        call = MethodMatch(methodName = "setCurr", parameterTypes = [Float::class, Float::class]),
        owner = ClassMatch(type = CombatViewOffsetAPI::class)
    )
    fun redirectTeleportOffset(context: MethodCallContext) {
        val camera = DashcamCombatPlugin.current()
        if (camera == null || camera.mode == DashcamSettings.Mode.WORLD_LOCKED) context.call()
    }
}
