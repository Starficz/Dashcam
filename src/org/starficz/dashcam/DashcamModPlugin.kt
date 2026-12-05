package org.starficz.dashcam

import com.fs.starfarer.api.BaseModPlugin
import lunalib.lunaSettings.LunaSettings

class DashcamModPlugin : BaseModPlugin() {
    override fun onApplicationLoad() {
        LunaSettings.addSettingsListener(DashcamSettings)
    }
}
