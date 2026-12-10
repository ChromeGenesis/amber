package app.amethyst.core

import app.amethyst.core.stats.ApiUsage
import app.amethyst.core.stats.DictationStat
import app.amethyst.core.stats.RateLimits
import app.amethyst.core.stats.TelemetrySummary
import app.amethyst.core.privacy.TrustLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TelemetryTest {

    private val reply = """{"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":18,"completion_tokens":6,"total_tokens":24,"queue_time":0.1,"prompt_tokens_details":{"cached_tokens":4}},"x_groq":{"id":"req_1"}}"""

    @Test
    fun `a chat reply's usage is read, with cache hits and Groq timing`() {
        val usage = assertNotNull(ApiUsage.from(reply))
        assertEquals(18, usage.promptTokens)
        assertEquals(6, usage.completionTokens)
        assertEquals(4, usage.cachedTokens)
        assertEquals(100, usage.queueMs)
        assertEquals("req_1", usage.requestId)
        assertNull(ApiUsage.from("""{"choices":[]}"""))
    }

    @Test
    fun `a streamed usage chunk is read too`() {
        val body = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3,\"total_tokens\":10}}\n\n" +
            "data: [DONE]\n\n"
        val usage = assertNotNull(ApiUsage.from(body))
        assertEquals(7, usage.promptTokens)
        assertEquals(3, usage.completionTokens)
    }

    @Test
    fun `rate limit headers are read without caring about case`() {
        val limits = assertNotNull(
            RateLimits.from(
                mapOf(
                    "X-RateLimit-Remaining-Requests" to "9",
                    "x-ratelimit-remaining-tokens" to "18000",
                    "x-ratelimit-limit-requests-day" to "100",
                    "x-ratelimit-remaining-requests-day" to "90",
                ),
            ),
        )
        assertEquals(9, limits.remainingRequests)
        assertEquals(18_000, limits.remainingTokens)
        assertEquals(90, limits.remainingRequestsDay)
        assertNull(RateLimits.from(emptyMap()))
    }

    @Test
    fun `the five hour window only counts its own dictations`() {
        val now = 1_000_000L
        val stats = listOf(
            DictationStat(now - 6 * 3_600_000, 0, "g", trust = TrustLevel.CLOUD, words = 1, audioMs = 1, waitMs = 1, costMicroUsd = 100, promptTokens = 10, remainingRequests = 1),
            DictationStat(now - 1_000, 0, "g", trust = TrustLevel.CLOUD, words = 2, audioMs = 2, waitMs = 2, costMicroUsd = 200, promptTokens = 20, completionTokens = 5, remainingRequests = 8),
        )
        val summary = TelemetrySummary.of(stats, now - 5 * 3_600_000, now)
        assertEquals(1, summary.count)
        assertEquals(20, summary.promptTokens)
        assertEquals(5, summary.completionTokens)
        assertEquals(200, summary.costMicroUsd)
        assertEquals(8, summary.remainingRequests)
    }
}
