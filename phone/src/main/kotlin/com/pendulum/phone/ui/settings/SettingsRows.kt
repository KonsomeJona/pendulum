package com.pendulum.phone.ui.settings

import com.pendulum.phone.R
import com.pendulum.phone.data.PairingState
import com.pendulum.phone.data.WatchState
import com.pendulum.phone.health.SleepReader
import com.pendulum.phone.ui.text.UiText
import com.pendulum.phone.ui.text.text

/** What the rows of the settings say of the devices. Pure. */
object SettingsRows {

    fun watch(state: WatchState): UiText {
        val name = state.name?.let { text(it) } ?: text(R.string.settings_watch_unnamed)
        return when (state.state) {
            PairingState.READY -> text(R.string.settings_watch_ready, name)
            PairingState.APP_MISSING_OR_OUT_OF_RANGE -> text(R.string.settings_watch_unreachable, name)
            PairingState.NO_WATCH -> text(R.string.settings_watch_none)
        }
    }

    fun health(availability: SleepReader.Availability): UiText = text(
        when (availability) {
            SleepReader.Availability.READY -> R.string.settings_hc_ready
            SleepReader.Availability.BACKGROUND_READ_UNAVAILABLE -> R.string.settings_hc_foreground
            SleepReader.Availability.PERMISSIONS_MISSING -> R.string.settings_hc_permission
            SleepReader.Availability.UPDATE_REQUIRED -> R.string.settings_hc_update
            SleepReader.Availability.SDK_UNAVAILABLE -> R.string.settings_hc_absent
        },
    )

    /**
     * @param current the preferred package, `null` for automatic.
     * @param sources the packages that wrote a session lately. A current choice that is no longer
     *   among them goes back to automatic. `null` when they have not been read: like an empty
     *   list, it says nothing about the current choice, which stays.
     */
    fun nextSource(current: String?, sources: List<String>?): String? {
        if (sources.isNullOrEmpty()) return current
        val order = sources.distinct().sorted()
        return if (current == null) order.firstOrNull() else order.getOrNull(order.indexOf(current) + 1)
            .takeIf { current in order }
    }
}
