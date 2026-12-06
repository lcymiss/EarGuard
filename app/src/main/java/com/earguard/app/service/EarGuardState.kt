package com.earguard.app.service

import com.earguard.app.audio.AudioOutputDevice
import com.earguard.app.data.DailyStat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class MonitorMode {
    STOPPED,
    IDLE,
    COUNTING,
    RESTING,
    ALERTED
}

data class EarGuardUiState(
    val mode: MonitorMode = MonitorMode.IDLE,
    val elapsedSeconds: Int = 0,
    val targetSeconds: Int = 45 * 60,
    val restingSeconds: Int = 0,
    val resetThresholdSeconds: Int = 5 * 60,
    val activeDevice: AudioOutputDevice? = null,
    val isAudioPlaying: Boolean = false,
    val todayTotalSeconds: Int = 0,
    val todayReminderCount: Int = 0,
    val weeklyStats: List<DailyStat> = emptyList(),
    val serviceRunning: Boolean = false
)

object EarGuardStateBus {
    private val _state = MutableStateFlow(EarGuardUiState())
    val state: StateFlow<EarGuardUiState> = _state.asStateFlow()

    @Volatile
    var isUiVisible: Boolean = false

    fun update(newState: EarGuardUiState) {
        _state.value = newState
    }
}
