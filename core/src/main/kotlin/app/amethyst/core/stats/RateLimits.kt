package app.amethyst.core.stats

import kotlinx.serialization.Serializable

/**
 * The rate-limit headroom Groq put in a response's headers. Groq has no spend, balance or
 * quota endpoint for an API key; these headers are the only usage signal it gives away.
 * Requests are per day, tokens per minute, and the reset values are refill times, not a
 * window boundary. Null fields mean the server sent no such header.
 */
@Serializable
data class RateLimits(
    val limitRequests: Int? = null,
    val remainingRequests: Int? = null,
    val resetRequests: String? = null,
    val limitTokens: Int? = null,
    val remainingTokens: Int? = null,
    val resetTokens: String? = null,
    val limitRequestsDay: Int? = null,
    val remainingRequestsDay: Int? = null,
    val resetRequestsDay: String? = null,
    val limitTokensDay: Int? = null,
    val remainingTokensDay: Int? = null,
    val resetTokensDay: String? = null,
) {
    companion object {
        /** Case-insensitive, as HTTP headers are; null when none of them are there. */
        fun from(headers: Map<String, String>): RateLimits? {
            fun get(name: String): String? = headers.entries
                .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
            fun int(name: String): Int? = get(name)?.toIntOrNull()
            val limits = RateLimits(
                limitRequests = int("x-ratelimit-limit-requests"),
                remainingRequests = int("x-ratelimit-remaining-requests"),
                resetRequests = get("x-ratelimit-reset-requests"),
                limitTokens = int("x-ratelimit-limit-tokens"),
                remainingTokens = int("x-ratelimit-remaining-tokens"),
                resetTokens = get("x-ratelimit-reset-tokens"),
                limitRequestsDay = int("x-ratelimit-limit-requests-day"),
                remainingRequestsDay = int("x-ratelimit-remaining-requests-day"),
                resetRequestsDay = get("x-ratelimit-reset-requests-day"),
                limitTokensDay = int("x-ratelimit-limit-tokens-day"),
                remainingTokensDay = int("x-ratelimit-remaining-tokens-day"),
                resetTokensDay = get("x-ratelimit-reset-tokens-day"),
            )
            return limits.takeIf {
                listOf(
                    it.limitRequests, it.remainingRequests, it.limitTokens, it.remainingTokens,
                    it.limitRequestsDay, it.remainingRequestsDay, it.limitTokensDay, it.remainingTokensDay,
                ).any { value -> value != null }
            }
        }
    }
}
