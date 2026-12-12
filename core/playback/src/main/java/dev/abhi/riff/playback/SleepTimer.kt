package dev.abhi.riff.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Sleep timer state, set from the UI and enforced by the playback service (with a fade-out). */
object SleepTimer {
    data class State(val endsAtMs: Long? = null, val endOfTrack: Boolean = false) {
        val active get() = endsAtMs != null || endOfTrack
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun start(minutes: Int) { _state.value = State(endsAtMs = System.currentTimeMillis() + minutes * 60_000L) }
    fun endOfTrack() { _state.value = State(endOfTrack = true) }
    fun cancel() { _state.value = State() }
}
