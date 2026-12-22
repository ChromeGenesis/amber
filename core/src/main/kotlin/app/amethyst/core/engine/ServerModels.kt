package app.amethyst.core.engine

import app.amethyst.core.net.HttpRequest
import app.amethyst.core.net.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One model of a plain list: its id, its human name when the server sends one, and the thinking levels it reports (null: the server says nothing). */
data class ListedModel(val id: String, val name: String? = null, val reasoningEfforts: List<String>? = null)

/** What an own server's `GET /models` said: Amber's list, a plain OpenAI list, or nothing usable. */
sealed interface ModelList {
    data class Amber(val catalog: AmberCatalog) : ModelList

    /** Any other OpenAI-compatible server (Ollama, LM Studio, LocalAI ...): its models. */
    data class Plain(val ids: List<String>, val models: List<ListedModel> = ids.map { ListedModel(it) }) : ModelList

    /** No answer, an error, or no model list. */
    data class Failed(val detail: String) : ModelList
}

/**
 * Asks an own server which models it has, in one request: an Amber PC or Amber Server answers
 * with its [AmberCatalog], any other OpenAI-compatible server with the plain `data` list.
 */
object ServerModels {

    private val json = Json { ignoreUnknownKeys = true }

    /** Never throws, except to cancel. */
    suspend fun fetch(transport: HttpTransport, baseUrl: String, apiKey: String?): ModelList {
        val request = HttpRequest(
            method = "GET",
            url = AmberCatalog.modelsUrl(baseUrl),
            headers = buildMap {
                if (!apiKey.isNullOrBlank()) put("Authorization", "Bearer $apiKey")
                put("Accept", "application/json")
            },
            timeoutMs = AmberCatalog.TIMEOUT_MS,
        )
        val response = try {
            transport.execute(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ModelList.Failed(e.javaClass.simpleName)
        }
        if (!response.isSuccessful) return ModelList.Failed("HTTP ${response.code}")
        return parse(response.bodyAsText())
    }

    /** [body] of a `GET /models`: Amber's list first, else the ids of an OpenAI list, in its order. */
    fun parse(body: String): ModelList {
        AmberCatalog.parse(body)?.let { return ModelList.Amber(it) }
        val data = runCatching { (json.parseToJsonElement(body) as? JsonObject)?.get("data") as? JsonArray }.getOrNull()
            ?: return ModelList.Failed("not a model list")
        // A stranger's list: only plain ids, as on Amber's - no control or bidi characters, no
        // overlong names - and no more than a picker can hold.
        val models = data.asSequence().mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val id = ((obj["id"] as? JsonPrimitive)?.takeIf { it.isString })?.content?.trim()
                ?.takeIf(AmberCatalog::isPlainModelId) ?: return@mapNotNull null
            ListedModel(id, plainName(obj), reasoningEfforts(obj))
        }.distinctBy { it.id }.take(MAX_MODELS).toList()
        return ModelList.Plain(models.map { it.id }, models)
    }

    /** The human name of a model ("Muse Ember 1.1"), where the server sends one. */
    private fun plainName(obj: JsonObject): String? =
        ((obj["name"] as? JsonPrimitive)?.takeIf { it.isString })?.content?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= 80 }

    /**
     * The thinking levels a model reports, in the usual order: OpenCode's
     * `capabilities.reasoning.effort` list, OpenRouter's `reasoning.supported_efforts`, or the
     * generic set where a server only names the switch. Null where the server says nothing,
     * empty where it says the model does not reason. A reported toggle adds "none".
     */
    private fun reasoningEfforts(obj: JsonObject): List<String>? {
        val caps = obj["capabilities"] as? JsonObject
        val reasoning = (caps?.get("reasoning") as? JsonObject) ?: (obj["reasoning"] as? JsonObject)
        if (reasoning != null) {
            if ((reasoning["supported"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == false) return emptyList()
            val found = mutableListOf<String>()
            fun collect(values: JsonArray?) {
                values?.forEach { value ->
                    val effort = (value as? JsonPrimitive)?.content?.trim()?.lowercase()
                    if (effort != null && effort in EFFORT_ORDER && effort !in found) found += effort
                }
            }
            collect(reasoning["effort"] as? JsonArray)
            collect(reasoning["supported_efforts"] as? JsonArray)
            collect(reasoning["efforts"] as? JsonArray)
            if (found.isEmpty()) return null
            val toggle = (reasoning["toggle"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true
            return EFFORT_ORDER.filter { it in found || (toggle && it == "none") }
        }
        val params = (obj["supported_parameters"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?: return null
        return if ("reasoning_effort" in params || "reasoning" in params) GENERIC_EFFORTS else null
    }

    private val EFFORT_ORDER = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")
    private val GENERIC_EFFORTS = listOf("none", "low", "medium", "high")

    /** More than any server needs to offer for one cleanup (OpenRouter lists a few hundred). */
    const val MAX_MODELS = 400
}
