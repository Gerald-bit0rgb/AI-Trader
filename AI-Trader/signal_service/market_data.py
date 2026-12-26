"""Public market-data access for Binance spot and Deriv markets."""

from dataclasses import dataclass
from typing import Any

import requests
from websockets.sync.client import connect


@dataclass(frozen=True)
class Instrument:
    symbol: str
    display_name: str
    market: str
    provider_symbol: str


INSTRUMENTS = {
    item.symbol: item
    for item in (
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
}

DEFAULT_SYMBOLS = tuple(INSTRUMENTS)
INTERVALS = {
    "1h": {"binance": "1h", "deriv": 3600},
    "4h": {"binance": "4h", "deriv": 14400},
    "1d": {"binance": "1d", "deriv": 86400},
}
DERIV_WS_URL = "wss://ws.derivws.com/websockets/v3"


def _fetch_binance_candles(
    instrument: Instrument, interval: str, limit: int
) -> list[dict[str, Any]]:
    response = requests.get(
        "https://api.binance.com/api/v3/klines",
        params={
            "symbol": instrument.provider_symbol,
            "interval": INTERVALS[interval]["binance"],
            "limit": limit,
        },
        timeout=15,
    )
    response.raise_for_status()
    candles = []
    for row in response.json():
        candles.append(
            {
                "time": int(row[0]) // 1000,
                "open": float(row[1]),
                "high": float(row[2]),
                "low": float(row[3]),
                "close": float(row[4]),
                "volume": float(row[5]),
            }
        )
    return candles


def _fetch_deriv_candles(
    instrument: Instrument, interval: str, limit: int
) -> list[dict[str, Any]]:
    import json
    import os

    app_id = os.getenv("DERIV_APP_ID", "1089")
    request = {
        "ticks_history": instrument.provider_symbol,
        "adjust_start_time": 1,
        "count": limit,
        "end": "latest",
        "style": "candles",
        "granularity": INTERVALS[interval]["deriv"],
    }
    with connect(f"{DERIV_WS_URL}?app_id={app_id}", open_timeout=15, close_timeout=3) as ws:
        ws.send(json.dumps(request))
        result = json.loads(ws.recv(timeout=20))

    if "error" in result:
        raise RuntimeError(
            f"Deriv rejected {instrument.provider_symbol}: "
            f"{result['error'].get('message', 'unknown API error')}"
        )
    candles = result.get("candles")
    if not isinstance(candles, list) or not candles:
        raise RuntimeError(f"Deriv returned no candles for {instrument.provider_symbol}")
    return [
        {
            "time": int(row["epoch"]),
            "open": float(row["open"]),
            "high": float(row["high"]),
            "low": float(row["low"]),
            "close": float(row["close"]),
            "volume": 0,
        }
        for row in candles
    ]


def fetch_candles(
    symbol: str, interval: str = "1h", limit: int = 100
) -> list[dict[str, Any]]:
    """Return normalized OHLCV candles for a supported symbol and timeframe."""
    instrument = INSTRUMENTS.get(symbol)
    if instrument is None:
        raise ValueError(f"Unsupported symbol: {symbol}")
    if interval not in INTERVALS:
        raise ValueError(f"Unsupported interval: {interval}")
    if not 2 <= limit <= 500:
        raise ValueError("Candle limit must be between 2 and 500")

    if instrument.market == "crypto":
        candles = _fetch_binance_candles(instrument, interval, limit)
    else:
        candles = _fetch_deriv_candles(instrument, interval, limit)
    if len(candles) < 2:
        raise RuntimeError(f"Not enough candle data returned for {symbol}")
    return candles
