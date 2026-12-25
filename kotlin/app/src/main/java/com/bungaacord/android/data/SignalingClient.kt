package com.bungaacord.android.data

import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

class SignalingClient(
    private val api: ApiClient,
    private val listener: Listener,
) {
    interface Listener {
        fun onOpen()
        fun onClosed(reason: String)
        fun onMessage(json: JSONObject)
        fun onFailure(error: String)
    }

    @Volatile
    private var socket: WebSocket? = null

    fun connect() {
        disconnect()
        val wsUrl = api.backendUrl
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://") + "/ws?user=${api.userUuid}"
        val request = runCatching { Request.Builder().url(wsUrl).build() }.getOrElse {
            listener.onFailure("Некорректный адрес сервера")
            return
        }
        socket = api.httpClient().newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                listener.onOpen()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { JSONObject(text) }
                    .onSuccess(listener::onMessage)
                    .onFailure { listener.onFailure(it.message ?: "Некорректное сообщение") }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosed(reason.ifBlank { "Соединение закрыто ($code)" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener.onFailure(t.message ?: "Ошибка WebSocket")
                listener.onClosed(t.message ?: "Ошибка WebSocket")
            }
        })
    }

    fun send(payload: JSONObject) {
        socket?.send(payload.toString())
    }

    fun disconnect() {
        socket?.close(1000, "client disconnect")
        socket = null
    }
}
