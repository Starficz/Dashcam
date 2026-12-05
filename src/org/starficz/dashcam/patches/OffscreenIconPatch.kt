package org.starficz.dashcam.patches

import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.DashcamCombatPlugin
import patchlib.api.context.MethodCallContext
import patchlib.api.match.ClassMatch
import patchlib.api.match.FieldMatch
import patchlib.api.match.MethodMatch
import patchlib.api.patch.Patch
import patchlib.api.patch.RedirectMethodCall

/**
 * Offscreen indicators: the small icons at the screen edge for ships, fighter wings, objectives and missiles outside
 * the view. Each icon intersects the line from the viewport centre to its target with the viewport rectangle in world
 * space, then projects that point to the screen one axis at a time. Under the rotated view the rectangle is the
 * screen only in the rotated frame, so the icons sat where the target would be with an unrotated camera.
 *
 * Inside that edge-position method, the icon's read of its own target position is redirected to where the target
 * appears relative to the screen, C + R(angle)(P - C). Vanilla's clamp to the (unrotated, centred on C) viewport
 * rectangle and its per-axis projection then put the icon at the right edge point, and the distance label and
 * offsets follow. The target getter is untouched everywhere else (fog-of-war checks keep the real position).
 *
 * Host classes: the offscreen-icon base class and its missile variant, which override the edge-position method;
 * matched by shape as classes under com.fs.starfarer holding a CombatViewport, a Fader and a Sprite. Host method: the
 * no-argument method returning Vector2f. Call: a no-argument Vector2f call on the icon itself (calls on other
 * receivers, like viewport.getCenter(), pass through). 0.98.5a-RC6 Windows: two classes in com.fs.starfarer.E with
 * very long obfuscated names (0.98.5a-RC4: com.fs.starfarer.E.D.G and its missile subclass E.D.F). Inferred; re-check after game updates.
 */
@Patch(
    target = ClassMatch(
        packageName = "com.fs.starfarer",
        packageRecursive = true,
        fieldMatches = [
            FieldMatch(typeName = "com.fs.starfarer.combat.CombatViewport"),
            FieldMatch(typeName = "com.fs.graphics.util.Fader"),
            FieldMatch(typeName = "com.fs.graphics.Sprite"),
        ]
    )
)
object OffscreenIconPatch {

    @JvmStatic
    @RedirectMethodCall(
        target = MethodMatch(parameterCount = 0, returnType = Vector2f::class),
        call = MethodMatch(parameterCount = 0, returnType = Vector2f::class)
    )
    fun redirectTargetLocation(context: MethodCallContext) {
        val location = context.call() as Vector2f?
        if (location == null || context.callReceiver !== context.self) {
            context.setResult(location)
            return
        }
        val camera = DashcamCombatPlugin.current()?.takeIf { it.frameActive }
        context.setResult(camera?.apparentPosition(location) ?: location)
    }
}
