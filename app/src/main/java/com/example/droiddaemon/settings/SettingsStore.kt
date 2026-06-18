package com.example.droiddaemon.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * Configuration storage. Holds the Discord bot token (secret), target channel id,
 * per-SIM forwarding toggles, and message-format options.
 */
class SettingsStore(private val context: Context) {

    data class Settings(
        val botToken: String,
        val channelId: String,
        val forwardSim1: Boolean,
        val forwardSim2: Boolean,
        val sim1Alias: String,
        val sim2Alias: String,
        val includeSender: Boolean,
        val includeTimestamp: Boolean,
        val statusHeartbeat: Boolean
    ) {
        val isConfigured: Boolean
            get() = botToken.isNotBlank() && channelId.isNotBlank()
    }

    suspend fun current(): Settings = context.dataStore.data.first().toSettings()

    suspend fun setBotToken(value: String) = edit(KEY_BOT_TOKEN, value.trim())
    suspend fun setChannelId(value: String) = edit(KEY_CHANNEL_ID, value.trim())

    suspend fun setForwardSim1(value: Boolean) = editBool(KEY_FORWARD_SIM1, value)
    suspend fun setForwardSim2(value: Boolean) = editBool(KEY_FORWARD_SIM2, value)
    suspend fun setSim1Alias(value: String) = edit(KEY_SIM1_ALIAS, value.trim())
    suspend fun setSim2Alias(value: String) = edit(KEY_SIM2_ALIAS, value.trim())
    suspend fun setIncludeSender(value: Boolean) = editBool(KEY_INCLUDE_SENDER, value)
    suspend fun setIncludeTimestamp(value: Boolean) = editBool(KEY_INCLUDE_TIMESTAMP, value)
    suspend fun setStatusHeartbeat(value: Boolean) = editBool(KEY_STATUS_HEARTBEAT, value)

    suspend fun lastHeartbeatAt(): Long = context.dataStore.data.first()[KEY_LAST_HEARTBEAT] ?: 0L
    suspend fun setLastHeartbeatAt(value: Long) {
        context.dataStore.edit { it[KEY_LAST_HEARTBEAT] = value }
    }

    private suspend fun edit(key: Preferences.Key<String>, value: String) {
        context.dataStore.edit { it[key] = value }
    }

    private suspend fun editBool(key: Preferences.Key<Boolean>, value: Boolean) {
        context.dataStore.edit { it[key] = value }
    }

    private fun Preferences.toSettings() = Settings(
        botToken = this[KEY_BOT_TOKEN].orEmpty(),
        channelId = this[KEY_CHANNEL_ID].orEmpty(),
        forwardSim1 = this[KEY_FORWARD_SIM1] ?: true,
        forwardSim2 = this[KEY_FORWARD_SIM2] ?: true,
        sim1Alias = this[KEY_SIM1_ALIAS].orEmpty(),
        sim2Alias = this[KEY_SIM2_ALIAS].orEmpty(),
        includeSender = this[KEY_INCLUDE_SENDER] ?: true,
        includeTimestamp = this[KEY_INCLUDE_TIMESTAMP] ?: true,
        statusHeartbeat = this[KEY_STATUS_HEARTBEAT] ?: true
    )

    companion object {
        private val KEY_BOT_TOKEN = stringPreferencesKey("bot_token")
        private val KEY_CHANNEL_ID = stringPreferencesKey("channel_id")
        private val KEY_FORWARD_SIM1 = booleanPreferencesKey("forward_sim1")
        private val KEY_FORWARD_SIM2 = booleanPreferencesKey("forward_sim2")
        private val KEY_SIM1_ALIAS = stringPreferencesKey("sim1_alias")
        private val KEY_SIM2_ALIAS = stringPreferencesKey("sim2_alias")
        private val KEY_INCLUDE_SENDER = booleanPreferencesKey("include_sender")
        private val KEY_INCLUDE_TIMESTAMP = booleanPreferencesKey("include_timestamp")
        private val KEY_STATUS_HEARTBEAT = booleanPreferencesKey("status_heartbeat")
        private val KEY_LAST_HEARTBEAT = longPreferencesKey("last_heartbeat_at")
    }
}
