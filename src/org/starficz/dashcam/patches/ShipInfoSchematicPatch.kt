package org.starficz.dashcam.patches

import com.fs.starfarer.api.combat.CombatEntityAPI
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * The armor schematic (paperdoll) in the combat ship info panel, the bottom-left status of your own ship with its
 * weapon groups. The panel rotates the schematic by the ship's world facing; under the rotated view that no longer
 * matches the ship on screen, so the view angle is added to the facing it reads, as for the target reticle's
 * schematic (see [ReticleOverlayPatch]). The schematic widget itself is left alone: it un-rotates the ship's outline
 * with the real facing internally, and the command map uses it north-up.
 *
 * Target class: the ship info panel, matched by its readable public methods reFanOut() and
 * setFanOutBrightness(float). 0.98.5a-RC6 Windows: com.fs.starfarer.E.B.F (its only getFacing call is the
 * schematic's glRotatef). Inferred; re-check after game updates.
 */
@Patch(
    target = ClassMatch(
        packageName = "com.fs.starfarer",
        packageRecursive = true,
        methodMatches = [
            MethodMatch(methodName = "reFanOut", parameterCount = 0),
            MethodMatch(methodName = "setFanOutBrightness", parameterTypes = [Float::class]),
        ]
    )
)
object ShipInfoSchematicPatch {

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
