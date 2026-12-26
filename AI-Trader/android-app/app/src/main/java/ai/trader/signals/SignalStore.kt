package ai.trader.signals

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class SignalStore(context: Context) : SQLiteOpenHelper(context, "signals.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE signals (
                id TEXT PRIMARY KEY,
                created_at TEXT NOT NULL,
                symbol TEXT NOT NULL,
                display_name TEXT NOT NULL,
                market TEXT NOT NULL,
                interval TEXT NOT NULL,
                direction TEXT NOT NULL,
                confidence REAL NOT NULL,
                entry_price REAL NOT NULL,
                stop_loss REAL,
                take_profit REAL,
                rationale TEXT NOT NULL
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(signal: Signal) {
        val values = ContentValues().apply {
            put("id", signal.id)
            put("created_at", signal.createdAt)
            put("symbol", signal.symbol)
            put("display_name", signal.displayName)
            put("market", signal.market)
            put("interval", signal.interval)
            put("direction", signal.direction)
            put("confidence", signal.confidence)
            put("entry_price", signal.entryPrice)
            signal.stopLoss?.let { put("stop_loss", it) } ?: putNull("stop_loss")
            signal.takeProfit?.let { put("take_profit", it) } ?: putNull("take_profit")
            put("rationale", signal.rationale)
        }
        writableDatabase.insertOrThrow("signals", null, values)
        writableDatabase.execSQL(
            "DELETE FROM signals WHERE id NOT IN (SELECT id FROM signals ORDER BY created_at DESC LIMIT 300)",
        )
    }

    fun latest(limit: Int = 50): List<Signal> {
        val result = mutableListOf<Signal>()
        readableDatabase.query(
            "signals",
            arrayOf(
                "id", "created_at", "symbol", "display_name", "market", "interval",
                "direction", "confidence", "entry_price", "stop_loss", "take_profit", "rationale",
            ),
            null,
            null,
            null,
            null,
            "created_at DESC",
            limit.coerceIn(1, 300).toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += Signal(
                    id = cursor.getString(0),
                    createdAt = cursor.getString(1),
                    symbol = cursor.getString(2),
                    displayName = cursor.getString(3),
                    market = cursor.getString(4),
                    interval = cursor.getString(5),
                    direction = cursor.getString(6),
                    confidence = cursor.getDouble(7),
                    entryPrice = cursor.getDouble(8),
                    stopLoss = if (cursor.isNull(9)) null else cursor.getDouble(9),
                    takeProfit = if (cursor.isNull(10)) null else cursor.getDouble(10),
                    rationale = cursor.getString(11),
                )
            }
        }
        return result
    }
}
