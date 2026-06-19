package com.example.droiddaemon.discord

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Maintains a Discord **Gateway** (WebSocket) connection purely so the bot shows
 * as **online** (the green presence dot) while the monitor service is alive.
 *
 * Presence can only be set over the gateway — the REST API cannot mark a bot
 * online. We identify with `intents = 0` (no event subscriptions) and a presence
 * of `status = "online"`, then keep the connection warm with heartbeats. When the
 * service is killed the socket drops and Discord flips the bot to offline within
 * about a minute, making this a natural liveness indicator.
 */
class GatewayClient {

    /** Invoked when the bot receives a slash command over the gateway. */
    fun interface CommandHandler {
        fun onCommand(name: String, interactionId: String, interactionToken: String)
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(0, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var running = false
    @Volatile private var token: String = ""
    @Volatile private var sequence: Int? = null
    @Volatile private var heartbeatAcked = true
    @Volatile private var commandHandler: CommandHandler? = null

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null

    /** Open (or keep) the gateway connection for [botToken]. Idempotent. */
    @Synchronized
    fun start(botToken: String, onCommand: CommandHandler? = null) {
        if (botToken.isBlank()) return
        commandHandler = onCommand
        if (running && token == botToken) return
        token = botToken
        running = true
        connect()
    }

    /** Close the connection; the bot goes offline shortly after. */
    @Synchronized
    fun stop() {
        running = false
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        runCatching { webSocket?.close(1000, "service stopped") }
        webSocket = null
    }

    private fun connect() {
        if (!running) return
        sequence = null
        heartbeatAcked = true
        val request = Request.Builder().url(GATEWAY_URL).build()
        webSocket = client.newWebSocket(request, Listener())
    }

    private fun scheduleReconnect() {
        if (!running) return
        heartbeatJob?.cancel()
        runCatching { webSocket?.cancel() }
        webSocket = null
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MILLIS)
            if (running) connect()
        }
    }

    private fun startHeartbeat(intervalMillis: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            // Initial jitter as required by the gateway protocol.
            delay((intervalMillis * Math.random()).toLong())
            while (isActive && running) {
                if (!heartbeatAcked) {
                    // Zombie connection: no ACK since the last beat. Reconnect.
                    scheduleReconnect()
                    return@launch
                }
                heartbeatAcked = false
                sendHeartbeat()
                delay(intervalMillis)
            }
        }
    }

    private fun sendHeartbeat() {
        val payload = JSONObject()
            .put("op", OP_HEARTBEAT)
            .put("d", sequence ?: JSONObject.NULL)
        runCatching { webSocket?.send(payload.toString()) }
    }

    private fun sendIdentify() {
        val presence = JSONObject()
            .put("status", "online")
            .put("afk", false)
            .put("since", JSONObject.NULL)
            .put("activities", JSONArray())
        val properties = JSONObject()
            .put("os", "android")
            .put("browser", "DroidDaemon")
            .put("device", "DroidDaemon")
        val d = JSONObject()
            .put("token", token)
            .put("intents", 0)
            .put("properties", properties)
            .put("presence", presence)
        val payload = JSONObject().put("op", OP_IDENTIFY).put("d", d)
        runCatching { webSocket?.send(payload.toString()) }
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (!json.isNull("s")) sequence = json.optInt("s")
            when (json.optInt("op", -1)) {
                OP_DISPATCH -> handleDispatch(json)
                OP_HEARTBEAT -> sendHeartbeat()
                OP_HEARTBEAT_ACK -> heartbeatAcked = true
                OP_HELLO -> {
                    val interval = json.getJSONObject("d").getLong("heartbeat_interval")
                    startHeartbeat(interval)
                    sendIdentify()
                }
                OP_RECONNECT, OP_INVALID_SESSION -> scheduleReconnect()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            // Fatal auth/intent errors: stop retrying so we don't spam a bad token.
            if (code in FATAL_CLOSE_CODES) {
                stop()
            } else {
                scheduleReconnect()
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            scheduleReconnect()
        }
    }

    /** Route APPLICATION_COMMAND interactions to the registered handler. */
    private fun handleDispatch(json: JSONObject) {
        if (json.optString("t") != EVENT_INTERACTION_CREATE) return
        val d = json.optJSONObject("d") ?: return
        if (d.optInt("type") != INTERACTION_APPLICATION_COMMAND) return
        val name = d.optJSONObject("data")?.optString("name").orEmpty()
        val id = d.optString("id")
        val interactionToken = d.optString("token")
        if (name.isBlank() || id.isBlank() || interactionToken.isBlank()) return
        commandHandler?.onCommand(name, id, interactionToken)
    }

    companion object {
        private const val GATEWAY_URL = "wss://gateway.discord.gg/?v=10&encoding=json"
        private const val RECONNECT_DELAY_MILLIS = 5_000L

        private const val OP_DISPATCH = 0
        private const val OP_HEARTBEAT = 1
        private const val OP_IDENTIFY = 2
        private const val OP_RECONNECT = 7
        private const val OP_INVALID_SESSION = 9
        private const val OP_HELLO = 10
        private const val OP_HEARTBEAT_ACK = 11

        private const val EVENT_INTERACTION_CREATE = "INTERACTION_CREATE"
        private const val INTERACTION_APPLICATION_COMMAND = 2

        // 4004 auth failed, 4010-4014 invalid shard/version/intents → not recoverable.
        private val FATAL_CLOSE_CODES = setOf(4004, 4010, 4011, 4012, 4013, 4014)
    }
}
