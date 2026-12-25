package com.bungaacord.android

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

object ChatSession {
    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val events: SharedFlow<JSONObject> = _events

    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val errors: SharedFlow<String> = _errors

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected

    @Volatile
    private var sender: ((JSONObject) -> Unit)? = null

    fun attachSender(send: ((JSONObject) -> Unit)?) {
        sender = send
    }

    fun send(payload: JSONObject) {
        sender?.invoke(payload)
    }

    fun emit(json: JSONObject) {
        _events.tryEmit(json)
    }

    fun emitError(message: String) {
        _errors.tryEmit(message)
    }

    fun setConnected(connected: Boolean) {
        _connected.value = connected
    }
}
