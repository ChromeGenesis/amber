package app.amethyst.core.stats

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What Groq reported for one cleanup, from the `usage` object of a chat completion. Speech
 * transcriptions have no usage object: Groq bills them by audio time instead. Counts are what
 * the server charged, not a guess from characters.
 */
@Serializable
data class ApiUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    val cachedTokens: Int = 0,
    val queueMs: Long? = null,
    val promptMs: Long? = null,
    val completionMs: Long? = null,
    val totalMs: Long? = null,
    val requestId: String? = null,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses a whole reply, or the events of a streamed one. Null when no usage was sent. */
        fun from(body: String): ApiUsage? {
            val whole = runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                root["usage"]?.jsonObject?.let { fromObject(it, root.requestId()) }
            }.getOrNull()
            if (whole != null) return whole
            return runCatching {
                body.lineSequence()
                    .map { it.trim() }
                    .filter { it.startsWith("data:") }
                    .mapNotNull { line ->
                        runCatching { json.parseToJsonElement(line.removePrefix("data:").trim()).jsonObject }.getOrNull()
                    }
                    .firstNotNullOfOrNull { event -> event["usage"]?.jsonObject?.let { fromObject(it, event.requestId()) } }
            }.getOrNull()
        }

        private fun kotlinx.serialization.json.JsonObject.requestId(): String? =
            this["x_groq"]?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull

        private fun fromObject(
            usage: kotlinx.serialization.json.JsonObject,
            requestId: String? = null,
        ): ApiUsage = ApiUsage(
            promptTokens = usage.int("prompt_tokens") ?: usage.int("input_tokens") ?: 0,
            completionTokens = usage.int("completion_tokens") ?: usage.int("output_tokens") ?: 0,
            totalTokens = usage.int("total_tokens") ?: 0,
            cachedTokens = usage["prompt_tokens_details"]?.jsonObject?.int("cached_tokens")
                ?: usage["input_tokens_details"]?.jsonObject?.int("cached_tokens") ?: 0,
            queueMs = usage.seconds("queue_time"),
            promptMs = usage.seconds("prompt_time"),
            completionMs = usage.seconds("completion_time"),
            totalMs = usage.seconds("total_time"),
            requestId = requestId,
        )

        private fun kotlinx.serialization.json.JsonObject.int(name: String): Int? =
            this[name]?.jsonPrimitive?.contentOrNull?.toIntOrNull()

        private fun kotlinx.serialization.json.JsonObject.seconds(name: String): Long? =
            this[name]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let { (it * 1000).toLong() }
    }
}
