package org.starficz.dashcam

import lunalib.lunaSettings.LunaSettings
import lunalib.lunaSettings.LunaSettingsListener

/**
 * User settings, edited in LunaLib's mod settings menu (data/config/LunaSettings.csv has the descriptions). Read on
 * load and again whenever they change, so edits apply immediately, even mid-combat.
 */
object DashcamSettings : LunaSettingsListener {
    const val MOD_ID = "dashcam"

    /** Off: normal camera. Smoothed: damped follow of the ship's heading. Locked: heading fixed exactly up. */
    enum class Mode(val label: String) { OFF("Off"), SMOOTHED("Smoothed"), LOCKED("Locked") }

    var toggleKey = 41 // grave / backtick
        private set
    var startMode = Mode.SMOOTHED
        private set
    var smoothTime = 0.6f
        private set
    var deadzone = 3f
        private set
    var rotateBackground = true
        private set
    var lockCursorToWorld = true
        private set
    /** The camera leans this share of the cursor's offset from the screen centre towards it (vanilla: 2). */
    var lookAhead = 0.5f
        private set
    /** Seconds the look-ahead takes to follow the mouse. */
    var lookAheadSmoothing = 0.05f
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
        startMode = string("startMode")?.let { label -> Mode.values().firstOrNull { it.label.equals(label, true) } } ?: startMode
        smoothTime = float("smoothTime") ?: smoothTime
        deadzone = float("deadzone") ?: deadzone
        rotateBackground = bool("rotateBackground") ?: rotateBackground
        lockCursorToWorld = bool("lockCursorToWorld") ?: lockCursorToWorld
        lookAhead = float("lookAhead") ?: lookAhead
        lookAheadSmoothing = float("lookAheadSmoothing") ?: lookAheadSmoothing
        cutRotation = bool("cutRotation") ?: cutRotation
        cutPosition = bool("cutPosition") ?: cutPosition
        cutFreeze = float("cutFreeze") ?: cutFreeze
    }

    private fun int(id: String) = LunaSettings.getInt(MOD_ID, "dashcam_$id")
    private fun float(id: String) = LunaSettings.getFloat(MOD_ID, "dashcam_$id")
    private fun bool(id: String) = LunaSettings.getBoolean(MOD_ID, "dashcam_$id")
    private fun string(id: String) = LunaSettings.getString(MOD_ID, "dashcam_$id")
}
