package com.example.droiddaemon.discord

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Posts messages to a Discord channel using a bot token via the REST API.
 *
 * Sending does not require a gateway (WebSocket) connection, so this stays cheap
 * for a background app. The bot token is a high-value secret and is never logged.
 */
class DiscordClient(
    private val client: OkHttpClient = defaultClient()
) {

    /** Forward a parsed SMS as a color-coded embed. */
    fun sendSms(
        botToken: String,
        channelId: String,
        title: String,
        body: String,
        sender: String?,
        timestamp: String?,
        color: Int
    ): DiscordResult {
        val embed = JSONObject().apply {
            put("title", truncate(title, 256))
            put("description", truncate(body, 4096))
            put("color", color)
            val fields = JSONArray()
            if (sender != null) fields.put(field("From", sender))
            if (timestamp != null) fields.put(field("Received", timestamp))
            if (fields.length() > 0) put("fields", fields)
        }
        val payload = JSONObject().put("embeds", JSONArray().put(embed))
        return post(botToken, channelId, payload)
    }

    /** Send a plain content message (used for the "Test" button). */
    fun sendContent(botToken: String, channelId: String, content: String): DiscordResult {
        val payload = JSONObject().put("content", truncate(content, 2000))
        return post(botToken, channelId, payload)
    }

    /** Post a status/heartbeat embed so the channel reflects the daemon's liveness. */
    fun sendStatus(
        botToken: String,
        channelId: String,
        title: String,
        lines: List<Pair<String, String>>,
        color: Int
    ): DiscordResult {
        val embed = JSONObject().apply {
            put("title", truncate(title, 256))
            put("color", color)
            if (lines.isNotEmpty()) {
                val fields = JSONArray()
                for ((name, value) in lines) fields.put(field(name, value))
                put("fields", fields)
            }
        }
        val payload = JSONObject().put("embeds", JSONArray().put(embed))
        return post(botToken, channelId, payload)
    }

    private fun post(botToken: String, channelId: String, payload: JSONObject): DiscordResult {
        if (botToken.isBlank() || channelId.isBlank()) {
            return DiscordResult.Fatal("Bot token or channel id not configured")
        }
        val url = "https://discord.com/api/v10/channels/$channelId/messages"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bot $botToken")
            .header("User-Agent", "DroidDaemon (https://example.com, 1.0)")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> DiscordResult.Success
                    429 -> DiscordResult.RateLimited(parseRetryAfter(response.peekBody(64 * 1024).string()))
                    401, 403, 404 -> DiscordResult.Fatal("HTTP ${response.code} - check bot token, channel id, and bot permissions")
                    in 400..499 -> DiscordResult.Fatal("HTTP ${response.code} - ${response.message}")
                    else -> DiscordResult.Retryable("HTTP ${response.code}")
                }
            }
        } catch (e: IOException) {
            DiscordResult.Retryable(e.message ?: "network error")
        }
    }

    private fun parseRetryAfter(body: String): Long = try {
        val seconds = JSONObject(body).optDouble("retry_after", 1.0)
        (seconds * 1000).toLong().coerceAtLeast(1000)
    } catch (_: Exception) {
        1000
    }

    private fun field(name: String, value: String): JSONObject = JSONObject().apply {
        put("name", name)
        put("value", truncate(value, 1024))
        put("inline", true)
    }

    private fun truncate(text: String, max: Int): String =
        if (text.length <= max) text else text.substring(0, max - 1) + "\u2026"

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
