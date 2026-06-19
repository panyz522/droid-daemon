package com.example.droiddaemon.discord

import android.util.Base64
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

    /** Resolve the guild (server) id that owns [channelId], or null on failure. */
    fun resolveGuildId(botToken: String, channelId: String): String? {
        if (botToken.isBlank() || channelId.isBlank()) return null
        val request = authedRequest("$API_BASE/channels/$channelId", botToken).get().build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string() ?: return null
                JSONObject(body).optString("guild_id").takeIf { it.isNotBlank() }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Register (bulk-overwrite) the guild-scoped slash commands. Guild commands
     * appear instantly, unlike global commands. Idempotent.
     */
    fun registerGuildCommands(
        botToken: String,
        guildId: String,
        commands: JSONArray
    ): Boolean {
        val appId = appIdFromToken(botToken) ?: return false
        val url = "$API_BASE/applications/$appId/guilds/$guildId/commands"
        val request = authedRequest(url, botToken)
            .put(commands.toString().toRequestBody(JSON))
            .build()
        return try {
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    /** Reply to a slash-command interaction (ephemeral: only the invoker sees it). */
    fun respondToInteraction(
        interactionId: String,
        interactionToken: String,
        content: String
    ): Boolean {
        val data = JSONObject()
            .put("content", truncate(content, 2000))
            .put("flags", FLAG_EPHEMERAL)
        val payload = JSONObject()
            .put("type", INTERACTION_CALLBACK_MESSAGE)
            .put("data", data)
        // The interaction token authenticates the callback; no bot header needed.
        val url = "$API_BASE/interactions/$interactionId/$interactionToken/callback"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .post(payload.toString().toRequestBody(JSON))
            .build()
        return try {
            client.newCall(request).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    private fun post(botToken: String, channelId: String, payload: JSONObject): DiscordResult {
        if (botToken.isBlank() || channelId.isBlank()) {
            return DiscordResult.Fatal("Bot token or channel id not configured")
        }
        val url = "$API_BASE/channels/$channelId/messages"
        val request = authedRequest(url, botToken)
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

    private fun authedRequest(url: String, botToken: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bot $botToken")
            .header("User-Agent", USER_AGENT)

    companion object {
        private const val API_BASE = "https://discord.com/api/v10"
        private const val USER_AGENT = "DroidDaemon (https://example.com, 1.0)"
        private const val FLAG_EPHEMERAL = 64
        private const val INTERACTION_CALLBACK_MESSAGE = 4
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /**
         * A bot token's first dot-segment is the base64url-encoded application id.
         * Decoding it avoids storing a separate app-id setting.
         */
        fun appIdFromToken(botToken: String): String? {
            val first = botToken.substringBefore('.', "").takeIf { it.isNotBlank() } ?: return null
            return try {
                val decoded = Base64.decode(first, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
                String(decoded).takeIf { it.isNotBlank() && it.all(Char::isDigit) }
            } catch (_: Exception) {
                null
            }
        }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
