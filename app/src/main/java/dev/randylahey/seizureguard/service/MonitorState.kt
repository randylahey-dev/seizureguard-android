package dev.randylahey.seizureguard.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared state between the monitoring service and the UI. */
object MonitorState {

    enum class Status { STOPPED, MONITORING, COUNTDOWN, SENDING, SENT, FAILED }

    private val _status = MutableStateFlow(Status.STOPPED)
    val status = _status.asStateFlow()

    private val _magnitude = MutableStateFlow(0f)
    val magnitude = _magnitude.asStateFlow()

    private val _variance = MutableStateFlow(0f)
    val variance = _variance.asStateFlow()

    private val _frequency = MutableStateFlow(0f)
    val frequency = _frequency.asStateFlow()

    private val _sampleRate = MutableStateFlow(0f)
    val sampleRate = _sampleRate.asStateFlow()

    private val _lastEvent = MutableStateFlow<String?>(null)
    val lastEvent = _lastEvent.asStateFlow()

    private val _pendingCount = MutableStateFlow(0)
    val pendingCount = _pendingCount.asStateFlow()

    fun setStatus(s: Status) { _status.value = s }
    fun setLive(mag: Float, variance: Float, freq: Float, rate: Float) {
        _magnitude.value = mag; _variance.value = variance
        _frequency.value = freq; _sampleRate.value = rate
    }
    fun setLastEvent(text: String?) { _lastEvent.value = text }
    fun setPendingCount(n: Int) { _pendingCount.value = n }
}
