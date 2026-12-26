"""Hourly server-side analysis loop; this process does not place orders."""

import logging
import os
import time
from datetime import datetime, timezone

from .market_data import DEFAULT_SYMBOLS, fetch_candles
from .push import send_signal_notification
from .signals import analyze_market_data
from .storage import (
    initialize_database,
    record_worker_result,
    record_worker_start,
    save_signal,
)

logger = logging.getLogger("signal_service.worker")


def run_cycle() -> list[dict]:
    candles_by_symbol = {}
    for symbol in DEFAULT_SYMBOLS:
        try:
            candles_by_symbol[symbol] = fetch_candles(symbol, "1h", 100)
        except Exception:
            logger.exception("Could not fetch hourly market data for %s", symbol)
    if not candles_by_symbol:
        raise RuntimeError("No market data was available; no signals were generated")

    generated_signals = analyze_market_data(candles_by_symbol)
    for signal in generated_signals:
        save_signal(signal)
        logger.info(
            "Saved %s signal for %s (confidence %.0f%%)",
            signal["direction"],
            signal["symbol"],
            signal["confidence"],
        )
        if signal["direction"] != "HOLD":
            send_signal_notification(signal)
    return generated_signals


def run_forever(interval_seconds: int = 3600) -> None:
    if interval_seconds < 60:
        raise ValueError("Analysis interval must be at least 60 seconds")
    initialize_database()
    logger.info("Starting server-side signal analysis every %s seconds", interval_seconds)
    while True:
        started = time.monotonic()
        record_worker_start(datetime.now(timezone.utc).isoformat())
        try:
            run_cycle()
            record_worker_result(datetime.now(timezone.utc).isoformat(), None)
        except Exception:
            logger.exception("Signal analysis cycle failed")
            record_worker_result(None, "Analysis cycle failed; see worker logs")
        time.sleep(max(0, interval_seconds - (time.monotonic() - started)))


if __name__ == "__main__":
    logging.basicConfig(
        level=os.getenv("LOG_LEVEL", "INFO").upper(),
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    interval = int(os.getenv("ANALYSIS_INTERVAL_SECONDS", "3600"))
    run_forever(interval)
