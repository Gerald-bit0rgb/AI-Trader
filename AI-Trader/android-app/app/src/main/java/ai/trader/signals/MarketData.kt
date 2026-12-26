package ai.trader.signals

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class Instrument(
    val symbol: String,
    val name: String,
    val market: String,
    val providerSymbol: String,
) {
    val isCrypto: Boolean get() = market == "crypto"
}

data class Candle(
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
)

object MarketData {
    val instruments = listOf(
        Instrument("BTCUSDT", "Bitcoin / USDT", "crypto", "BTCUSDT"),
        Instrument("ETHUSDT", "Ethereum / USDT", "crypto", "ETHUSDT"),
        Instrument("SOLUSDT", "Solana / USDT", "crypto", "SOLUSDT"),
        Instrument("EURUSD", "EUR / USD", "forex", "frxEURUSD"),
        Instrument("GBPUSD", "GBP / USD", "forex", "frxGBPUSD"),
        Instrument("USDJPY", "USD / JPY", "forex", "frxUSDJPY"),
        Instrument("R_10", "Volatility 10 Index", "deriv_index", "R_10"),
        Instrument("R_25", "Volatility 25 Index", "deriv_index", "R_25"),
        Instrument("R_50", "Volatility 50 Index", "deriv_index", "R_50"),
        Instrument("R_75", "Volatility 75 Index", "deriv_index", "R_75"),
        Instrument("R_100", "Volatility 100 Index", "deriv_index", "R_100"),
    )

    private val http = OkHttpClient.Builder()
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    fun fetchCandles(instrument: Instrument, interval: String, count: Int = 120): List<Candle> {
        require(interval in setOf("1h", "4h", "1d")) { "Unsupported chart interval" }
        require(count in 15..500) { "Candle count must be between 15 and 500" }
        return if (instrument.isCrypto) {
            fetchBinance(instrument, interval, count)
        } else {
            fetchDeriv(instrument, interval, count)
        }
    }

    private fun fetchBinance(
        instrument: Instrument,
        interval: String,
        count: Int,
    ): List<Candle> {
        val url = "https://api.binance.com/api/v3/klines?symbol=${instrument.providerSymbol}" +
            "&interval=$interval&limit=$count"
        val request = Request.Builder().url(url).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Binance returned HTTP ${response.code}")
            val rows = JSONArray(response.body?.string() ?: error("Binance returned an empty response"))
            return (0 until rows.length()).map { index ->
                val row = rows.getJSONArray(index)
                Candle(
                    time = row.getLong(0) / 1000,
                    open = row.getString(1).toDouble(),
                    high = row.getString(2).toDouble(),
                    low = row.getString(3).toDouble(),
                    close = row.getString(4).toDouble(),
                )
            }.also { if (it.size < 15) error("Binance returned too few candles") }
        }
    }

    private fun fetchDeriv(
        instrument: Instrument,
        interval: String,
        count: Int,
    ): List<Candle> {
        val granularity = when (interval) {
            "1h" -> 3600
            "4h" -> 14400
            else -> 86400
        }
        val requestJson = JSONObject()
            .put("ticks_history", instrument.providerSymbol)
            .put("adjust_start_time", 1)
            .put("count", count)
            .put("end", "latest")
            .put("style", "candles")
            .put("granularity", granularity)

        val result = arrayOfNulls<String>(1)
        val failure = arrayOfNulls<String>(1)
        val latch = CountDownLatch(1)
        val webSocket = http.newWebSocket(
            Request.Builder()
                .url("wss://ws.derivws.com/websockets/v3?app_id=1089")
                .build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
                    webSocket.send(requestJson.toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    result[0] = text
                    latch.countDown()
                    webSocket.close(1000, "Request complete")
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    onMessage(webSocket, bytes.utf8())
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    error: Throwable,
                    response: okhttp3.Response?,
                ) {
                    failure[0] = error.message ?: "Deriv connection failed"
                    latch.countDown()
                }
            },
        )

        if (!latch.await(25, TimeUnit.SECONDS)) {
            webSocket.cancel()
            error("Deriv candle request timed out")
        }
        failure[0]?.let { error("Deriv: $it") }
        val json = JSONObject(result[0] ?: error("Deriv returned an empty response"))
        if (json.has("error")) {
            error("Deriv: ${json.getJSONObject("error").optString("message", "request failed")}")
        }
        val candles = json.optJSONArray("candles") ?: error("Deriv returned no candles")
        return (0 until candles.length()).map { index ->
            val candle = candles.getJSONObject(index)
            Candle(
                time = candle.getLong("epoch"),
                open = candle.getDouble("open"),
                high = candle.getDouble("high"),
                low = candle.getDouble("low"),
                close = candle.getDouble("close"),
            )
        }.also { if (it.size < 15) error("Deriv returned too few candles") }
    }
}
