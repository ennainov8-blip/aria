package id.ai.aria.feature.mode

import id.ai.aria.data.settings.ModeSettings
import id.ai.aria.data.settings.SettingsRepository

/**
 * Applies mode changes. Tool visibility follows the mode per run (see [forMode]), so a switch
 * change no longer rewrites stored tool permissions — those stay the user's manual layer.
 */
class ModeController(private val settings: SettingsRepository) {
    suspend fun update(transform: (ModeSettings) -> ModeSettings) {
        settings.updateMode(transform)
    }
}
