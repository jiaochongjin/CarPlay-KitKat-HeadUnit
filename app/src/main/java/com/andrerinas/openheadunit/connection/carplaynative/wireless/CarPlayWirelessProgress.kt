package com.andrerinas.openheadunit.connection.carplaynative.wireless

import androidx.annotation.StringRes
import com.andrerinas.openheadunit.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A user-visible step of bringing wireless CarPlay up, shown on the home card while the listener
 * waits for the iPhone and during the handshake.
 *
 * Declared ranks give the display order; [FAILED] sits past every step so a failure reported from
 * an earlier step is not ignored, while [CarPlayWirelessProgressTracker.advance] never lets a late
 * callback from an earlier step rewind a later one.
 */
enum class CarPlayWirelessStage(val rank: Int, @StringRes val label: Int) {
    /** The listener is being set up (MFi identity check, reading the link settings). */
    STARTING(10, R.string.cp_wireless_stage_starting),

    /** Waiting for the hotspot / named Wi-Fi network this unit will tell the iPhone about. */
    NETWORK(20, R.string.cp_wireless_stage_network),

    /** AirPlay and Bluetooth listeners are up; waiting for the iPhone to dial in over Bluetooth. */
    WAITING_FOR_PHONE(30, R.string.cp_wireless_stage_waiting),

    /** The iPhone opened the Bluetooth iAP2 link; MFi certificate/challenge exchange is running. */
    BLUETOOTH(40, R.string.cp_wireless_stage_bluetooth),

    /** MFi authentication passed; identification is being exchanged. */
    AUTHENTICATED(50, R.string.cp_wireless_stage_authenticated),

    /** Wi-Fi name/password/channel were sent; the iPhone is expected to join the hotspot now. */
    WIFI_SENT(60, R.string.cp_wireless_stage_wifi_sent),

    /** The iPhone is on the network (mDNS service seen); AirPlay is being opened. */
    PHONE_ON_NETWORK(70, R.string.cp_wireless_stage_phone_on_network),

    /** AirPlay control connection is up; the CarPlay session is starting. */
    AIRPLAY(80, R.string.cp_wireless_stage_airplay),

    /** Video/audio are streaming. */
    STREAMING(90, R.string.cp_wireless_stage_streaming),

    /** Something stopped the bring-up; [CarPlayWirelessProgress.detail] says what. */
    FAILED(100, R.string.cp_wireless_stage_failed),
}

/** Current step plus an optional second line (the network in use, or why it failed). */
data class CarPlayWirelessProgress(val stage: CarPlayWirelessStage, val detail: String? = null)

/** One reached step with the wall-clock time it was reached and its optional detail line. */
data class CarPlayWirelessStep(
    val stage: CarPlayWirelessStage,
    val atMs: Long,
    val detail: String? = null,
)

/**
 * Process-wide progress for the home card, so the home can follow it without forcing the wireless
 * manager to be created first. StateFlow is safe to write from the iAP2 / AirPlay threads.
 *
 * Besides the single current step it keeps the multi-line history of this attempt ([steps]) and the
 * previous completed attempt ([lastRun]), so a fast handshake is no longer lost after one line.
 */
object CarPlayWirelessProgressTracker {

    private val lock = Any()
    private val _progress = MutableStateFlow<CarPlayWirelessProgress?>(null)
    val progress = _progress.asStateFlow()

    private val _steps = MutableStateFlow<List<CarPlayWirelessStep>>(emptyList())
    val steps = _steps.asStateFlow()

    private val _lastRun = MutableStateFlow<List<CarPlayWirelessStep>>(emptyList())
    val lastRun = _lastRun.asStateFlow()

    /** Unconditional: a fresh start, a return to waiting after a session, or a failure. */
    fun set(stage: CarPlayWirelessStage, detail: String? = null) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val current = _progress.value
            val existing = _steps.value
            val step = CarPlayWirelessStep(stage, now, detail)
            val startsFresh = stage == CarPlayWirelessStage.STARTING ||
                current == null ||
                (current.stage == CarPlayWirelessStage.FAILED && stage != CarPlayWirelessStage.FAILED)
            // A finished session dropping back to "waiting for phone" closes the run: keep its
            // trace as the previous attempt instead of appending waiting to the completed flow.
            val closesRun = current != null &&
                (current.stage == CarPlayWirelessStage.STREAMING || current.stage == CarPlayWirelessStage.AIRPLAY) &&
                stage.rank < current.stage.rank
            val next = when {
                startsFresh || closesRun -> listOf(step)
                else -> merge(existing, step)
            }
            if ((startsFresh || closesRun) && isMeaningful(existing)) {
                _lastRun.value = existing
            }
            _steps.value = next
            _progress.value = CarPlayWirelessProgress(stage, detail)
        }
    }

    /**
     * Forward only: a stale callback from an earlier step cannot rewind the display, and a failure
     * stays visible until a fresh [set] starts the next attempt. Keeps the current detail unless a
     * new one is given.
     */
    fun advance(stage: CarPlayWirelessStage, detail: String? = _progress.value?.detail) {
        synchronized(lock) {
            val current = _progress.value
            if (current == null || current.stage == CarPlayWirelessStage.FAILED || stage.rank >= current.stage.rank) {
                val step = CarPlayWirelessStep(stage, System.currentTimeMillis(), detail)
                _steps.value = merge(_steps.value, step)
                _progress.value = CarPlayWirelessProgress(stage, detail)
            }
        }
    }

    fun clear() {
        // Keep steps/lastRun: the connection flow page should still show what was connected after
        // the listener stops. The next STARTING replaces the current trace.
        _progress.value = null
    }

    private fun merge(
        list: List<CarPlayWirelessStep>,
        step: CarPlayWirelessStep,
    ): List<CarPlayWirelessStep> {
        val index = list.indexOfLast { it.stage == step.stage }
        if (index < 0) return list + step
        return list.toMutableList().also { it[index] = step }
    }

    private fun isMeaningful(steps: List<CarPlayWirelessStep>): Boolean =
        steps.any { it.stage.rank >= CarPlayWirelessStage.BLUETOOTH.rank }
}
