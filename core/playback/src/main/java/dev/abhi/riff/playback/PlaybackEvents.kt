package dev.abhi.riff.playback

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Short user-facing messages from the playback service (skips, recoveries, failures). */
object PlaybackEvents {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    fun post(message: String) { _messages.tryEmit(message) }
}
