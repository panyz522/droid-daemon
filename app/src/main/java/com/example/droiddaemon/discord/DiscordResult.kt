package com.example.droiddaemon.discord

/**
 * The outcome of attempting to post a message to Discord.
 */
sealed class DiscordResult {
    /** Message accepted by Discord. */
    object Success : DiscordResult()

    /** Rate limited; caller should retry after [retryAfterMillis]. */
    data class RateLimited(val retryAfterMillis: Long) : DiscordResult()

    /** Transient failure (network, 5xx). Safe to retry later. */
    data class Retryable(val reason: String) : DiscordResult()

    /** Permanent failure (bad token, missing channel, bad request). */
    data class Fatal(val reason: String) : DiscordResult()
}
