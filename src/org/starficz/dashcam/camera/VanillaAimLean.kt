package org.starficz.dashcam.camera

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.CombatEngineAPI
import org.lwjgl.util.vector.Vector2f
import org.starficz.dashcam.util.ReflectionUtils.getFieldsMatching

/**
 * Vanilla's aim lean: the mouse look-ahead the combat camera adds to the followed ship (screen axes, world units).
 * CombatState feeds it [SCALE] times the cursor's offset from the screen centre each frame as a raw target; the lean
 * adopts that as its target once it moved far enough and eases its current value towards it.
 *
 * [settle] puts all of it (raw, target and current) on one value, so vanilla is at rest there: nothing eases, and
 * the next raw value from the cursor matches when the cursor is where that lean expects it. Found through the
 * combat UI's getViewMouseOffset() (CombatViewOffsetAPI) and the lean object's Vector2f fields, by type only (no obfuscated names);
 * 0.98.5a-RC4: com.fs.starfarer.combat.D, which implements CombatViewOffsetAPI. That API's setCurr / setDest cannot set
 * the target exactly (setDest scales its input and the target only follows the raw value past a threshold), so the fields
 * are set directly.
 */
object VanillaAimLean {
    /** Vanilla's lean target per unit of cursor offset (CombatState, ViewMouseOffset; 1 in the tutorial). */
    const val SCALE = 2f

    private var failed = false

    /** Sets vanilla's raw, target and current lean to [lean]; false if the lean object could not be reached. */
    fun settle(engine: CombatEngineAPI, lean: Vector2f): Boolean {
        val vectors = vectors(engine) ?: return false
        for (vector in vectors) vector.set(lean)
        return true
    }

    private fun vectors(engine: CombatEngineAPI): List<Vector2f>? {
        if (failed) return null
        try {
            val offset = engine.combatUI?.viewMouseOffset ?: return null
            val fields = offset.getFieldsMatching(type = Vector2f::class.java)
            check(fields.size == 3) { "expected 3 Vector2f fields on the aim lean, found ${fields.size}" }
            return fields.map { it.get(offset) as Vector2f }
        } catch (error: Throwable) {
            failed = true
            Global.getLogger(VanillaAimLean::class.java).warn("Dashcam: cannot reach vanilla's aim lean, jumps keep its easing", error)
            return null
        }
    }
}
