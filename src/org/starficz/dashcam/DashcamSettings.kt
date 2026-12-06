package org.starficz.dashcam

import lunalib.lunaSettings.LunaSettings
import lunalib.lunaSettings.LunaSettingsListener

/**
 * User settings, edited in LunaLib's mod settings menu (data/config/LunaSettings.csv has the descriptions). Read on
 * load and again whenever they change, so edits apply immediately, even mid-combat.
 */
object DashcamSettings : LunaSettingsListener {
    const val MOD_ID = "dashcam"

    /** World Locked: vanilla camera. Aim Locked: smooth heading follow + world-anchored aim. Ship Locked: rigid hull-mounted dashcam. */
    enum class Mode(val label: String) {
        WORLD_LOCKED("World Locked"),
        AIM_LOCKED("Aim Locked"),
        SHIP_LOCKED("Ship Locked");

        companion object {
            fun fromLabel(label: String): Mode? {
                val normalized = label.replace('-', ' ')
                return values().firstOrNull { it.label.equals(normalized, true) }
                    ?: when {
                        normalized.equals("Off", true) || normalized.equals("Vanilla", true) -> WORLD_LOCKED
                        normalized.equals("Smoothed", true) -> AIM_LOCKED
                        normalized.equals("Locked", true) -> SHIP_LOCKED
                        else -> null
                    }
            }
        }
    }

    var toggleKey = 41 // grave / backtick
        private set
    var startMode = Mode.AIM_LOCKED
        private set
    var smoothTime = 0.6f
        private set
    var deadzone = 3f
        private set
    var rotateBackground = true
        private set
    var lockCursorToWorld = true
        private set
    /** Smoothed mode: how far the camera leans towards the aim point (vanilla: 2). */
    var lookAhead = 2f
        private set
    /** Smoothed mode: seconds the look-ahead takes to follow the aim point. */
    var lookAheadSmoothing = 0.4f
        private set
    /** Ship Locked mode: heading changes smaller than this many degrees do not rotate the view. */
    var lockedDeadzone = 15f
        private set
    /** Ship Locked mode: how far the camera leans towards the OS cursor in screen axes. */
    var lockedLookAhead = 1f
        private set
    /** Locked mode: seconds the look-ahead takes to follow the OS cursor. */
    var lockedLookAheadSmoothing = 0.25f
        private set
    /** On a teleport cut, the view's rotation snaps to the new heading (else it turns there on the normal follow). */
    var cutRotation = true
        private set
    /** On a teleport cut, the camera moves to the new position at once (else it glides there). */
    var cutPosition = true
        private set
    var cutFreeze = 0.1f
        private set

    init {
        load()
    }

    override fun settingsChanged(modID: String) {
        if (modID == MOD_ID) load()
    }

    private fun load() {
        toggleKey = int("toggleKey") ?: toggleKey
        startMode = string("startMode")?.let { Mode.fromLabel(it) } ?: startMode
        smoothTime = float("smoothTime") ?: smoothTime
        deadzone = float("deadzone") ?: deadzone
        rotateBackground = bool("rotateBackground") ?: rotateBackground
        lockCursorToWorld = bool("lockCursorToWorld") ?: lockCursorToWorld
        lookAhead = float("lookAhead") ?: lookAhead
        lookAheadSmoothing = float("lookAheadSmoothing") ?: lookAheadSmoothing
        lockedDeadzone = float("lockedDeadzone") ?: lockedDeadzone
        lockedLookAhead = float("lockedLookAhead") ?: lockedLookAhead
        lockedLookAheadSmoothing = float("lockedLookAheadSmoothing") ?: lockedLookAheadSmoothing
        cutRotation = bool("cutRotation") ?: cutRotation
        cutPosition = bool("cutPosition") ?: cutPosition
        cutFreeze = float("cutFreeze") ?: cutFreeze
    }

    private fun int(id: String) = LunaSettings.getInt(MOD_ID, "dashcam_$id")
    private fun float(id: String) = LunaSettings.getFloat(MOD_ID, "dashcam_$id")
    private fun bool(id: String) = LunaSettings.getBoolean(MOD_ID, "dashcam_$id")
    private fun string(id: String) = LunaSettings.getString(MOD_ID, "dashcam_$id")
}
