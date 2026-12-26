package ai.trader.signals

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class Signal(
    val id: String,
    val createdAt: String,
    val symbol: String,
    val displayName: String,
    val market: String,
    val interval: String,
    val direction: String,
    val confidence: Double,
    val entryPrice: Double,
    val stopLoss: Double?,
    val takeProfit: Double?,
    val rationale: String,
)

object SignalAnalyzer {
    private val http = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun analyze(
        apiKey: String,
        candlesByInstrument: Map<Instrument, List<Candle>>,
    ): List<Signal> {
        require(apiKey.isNotBlank()) { "Enter a Gemini API key in Settings first." }
        require(candlesByInstrument.isNotEmpty()) { "No market data was available." }

        val contexts = JSONObject()
        candlesByInstrument.forEach { (instrument, candles) ->
            contexts.put(instrument.symbol, context(candles))
        }
        val schema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject().put(
                    "signals",
                    JSONObject()
                        .put("type", "ARRAY")
                        .put(
                            "items",
                            JSONObject()
                                .put("type", "OBJECT")
                                .put(
                                    "properties",
                                    JSONObject()
                                        .put("symbol", JSONObject().put("type", "STRING"))
                                        .put(
                                            "direction",
                                            JSONObject()
                                                .put("type", "STRING")
                                                .put("enum", JSONArray(listOf("BUY", "SELL", "HOLD"))),
                                        )
                                        .put("confidence", JSONObject().put("type", "NUMBER"))
                                        .put("rationale", JSONObject().put("type", "STRING")),
                                )
                                .put(
                                    "required",
                                    JSONArray(listOf("symbol", "direction", "confidence", "rationale")),
                                ),
                        ),
                ),
            )
            .put("required", JSONArray(listOf("signals")))

        val prompt = """
            Analyze these hourly market candles and technical indicators. For every provided symbol,
            return one conservative suggestion: BUY, SELL, or HOLD. Use HOLD when evidence is mixed
            or weak. Confidence is an estimate from 0 to 100, not a guarantee. Give a short rationale
            grounded only in the supplied data. Do not invent data. This is signal-only analysis:
            never place or describe orders. Return JSON matching the schema.
            Market data: $contexts
        """.trimIndent()
        val requestBody = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("responseSchema", schema),
            )
            .toString()

        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(requestBody.toRequestBody(jsonMediaType))
            .build()

        val responseText = http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = try {
                    JSONObject(body).optJSONObject("error")?.optString("message")
                } catch (_: Exception) {
                    null
                }
                error("Gemini request failed (HTTP ${response.code}): ${message ?: "check your key and quota"}")
            }
            body
        }
        val response = JSONObject(responseText)
        val candidate = response.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?: error("Gemini returned no analysis. Check model availability and API quota.")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
            ?: error("Gemini returned an empty analysis.")
        val jsonText = (0 until parts.length())
            .mapNotNull { parts.optJSONObject(it)?.optString("text") }
            .firstOrNull { it.isNotBlank() }
            ?: error("Gemini returned an empty analysis.")
        val recommendations = JSONObject(jsonText).optJSONArray("signals")
            ?: error("Gemini response is missing the signals list.")

        val bySymbol = mutableMapOf<String, JSONObject>()
        for (index in 0 until recommendations.length()) {
            val recommendation = recommendations.optJSONObject(index)
                ?: error("Gemini returned a malformed signal.")
            val symbol = recommendation.optString("symbol")
            if (symbol !in candlesByInstrument.keys.map { it.symbol } || bySymbol.containsKey(symbol)) {
                error("Gemini returned an unknown or duplicate symbol: $symbol")
            }
            val direction = recommendation.optString("direction")
            if (direction !in setOf("BUY", "SELL", "HOLD")) {
                error("Gemini returned an invalid direction for $symbol.")
            }
            val confidence = recommendation.optDouble("confidence", Double.NaN)
            if (!confidence.isFinite() || confidence !in 0.0..100.0) {
                error("Gemini returned invalid confidence for $symbol.")
            }
            if (recommendation.optString("rationale").isBlank()) {
                error("Gemini returned no rationale for $symbol.")
            }
            bySymbol[symbol] = recommendation
        }
        if (bySymbol.keys != candlesByInstrument.keys.map { it.symbol }.toSet()) {
            error("Gemini omitted one or more market signals.")
        }

        val createdAt = Instant.now().toString()
        return candlesByInstrument.map { (instrument, candles) ->
            val rec = bySymbol.getValue(instrument.symbol)
            val direction = rec.getString("direction")
            val entry = candles.last().close
            val atr = context(candles).getDouble("atr_14")
            val distance = min(max(atr * 1.5, entry * 0.002), entry * 0.25)
            val stop = when (direction) {
                "BUY" -> entry - distance
                "SELL" -> entry + distance
                else -> null
            }
            val target = when (direction) {
                "BUY" -> entry + distance * 2
                "SELL" -> entry - distance * 2
                else -> null
            }
            Signal(
                id = UUID.randomUUID().toString(),
                createdAt = createdAt,
                symbol = instrument.symbol,
                displayName = instrument.name,
                market = instrument.market,
                interval = "1h",
                direction = direction,
                confidence = rec.getDouble("confidence"),
                entryPrice = entry,
                stopLoss = stop,
                takeProfit = target,
                rationale = rec.getString("rationale").take(600),
            )
        }
    }

    private fun context(candles: List<Candle>): JSONObject {
        require(candles.size >= 15) { "At least 15 hourly candles are required." }
        val closes = candles.map { it.close }
        val changes = (1 until closes.size).map { index ->
            (closes[index] / closes[index - 1] - 1.0) * 100
        }
        val recentChanges = changes.takeLast(14)
        val gains = recentChanges.sumOf { max(it, 0.0) } / recentChanges.size
        val losses = recentChanges.sumOf { max(-it, 0.0) } / recentChanges.size
        val rsi = if (losses == 0.0) {
            if (gains > 0.0) 100.0 else 50.0
        } else {
            100 - 100 / (1 + gains / losses)
        }
        val ranges = (1 until candles.size).map { index ->
            val candle = candles[index]
            val previous = candles[index - 1].close
            max(candle.high - candle.low, max(abs(candle.high - previous), abs(candle.low - previous)))
        }
        val atr = ranges.takeLast(14).average()
        val recentCandles = JSONArray()
        candles.takeLast(12).forEach { candle ->
            recentCandles.put(
                JSONObject()
                    .put("open", candle.open)
                    .put("high", candle.high)
                    .put("low", candle.low)
                    .put("close", candle.close),
            )
        }
        val recentCloses = JSONArray()
        closes.takeLast(24).forEach { recentCloses.put(it) }
        return JSONObject()
            .put("last_24_closes", recentCloses)
            .put("last_price", closes.last())
            .put("change_24h_percent", if (closes.size >= 25) (closes.last() / closes[closes.size - 25] - 1) * 100 else JSONObject.NULL)
            .put("sma_20", closes.takeLast(20).average())
            .put("rsi_14", rsi)
            .put("atr_14", atr)
            .put("recent_candles", recentCandles)
    }
}
