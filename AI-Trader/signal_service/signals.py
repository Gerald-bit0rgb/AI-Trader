"""Gemini analysis and deterministic signal-level validation."""

import json
import math
import os
import uuid
from datetime import datetime, timezone
from typing import Any

import requests

from .market_data import INSTRUMENTS


def market_context(candles: list[dict[str, Any]]) -> dict[str, Any]:
    if len(candles) < 15:
        raise ValueError("At least 15 candles are required for analysis")
    closes = [candle["close"] for candle in candles]
    current = closes[-1]
    if current <= 0:
        raise ValueError("Candle close must be positive")

    changes = []
    true_ranges = []
    for index in range(1, len(candles)):
        previous_close = closes[index - 1]
        candle = candles[index]
        changes.append((candle["close"] / previous_close - 1) * 100)
        true_ranges.append(
            max(
                candle["high"] - candle["low"],
                abs(candle["high"] - previous_close),
                abs(candle["low"] - previous_close),
            )
        )
    gains = [max(change, 0) for change in changes[-14:]]
    losses = [max(-change, 0) for change in changes[-14:]]
    average_gain = sum(gains) / len(gains)
    average_loss = sum(losses) / len(losses)
    rsi = (
        (100.0 if average_gain > 0 else 50.0) if average_loss == 0 else
        100 - (100 / (1 + average_gain / average_loss))
    )
    return {
        "last_24_closes": [round(value, 8) for value in closes[-24:]],
        "last_price": current,
        "change_24h_percent": round((current / closes[-25] - 1) * 100, 3)
        if len(closes) >= 25
        else None,
        "sma_20": sum(closes[-20:]) / 20,
        "rsi_14": round(rsi, 2),
        "atr_14": sum(true_ranges[-14:]) / min(14, len(true_ranges)),
        "recent_candles": [
            {key: candle[key] for key in ("open", "high", "low", "close")}
            for candle in candles[-12:]
        ],
    }


def _gemini_response(contexts: dict[str, dict[str, Any]]) -> dict[str, Any]:
    api_key = os.getenv("GEMINI_API_KEY", "").strip()
    if not api_key:
        raise RuntimeError("GEMINI_API_KEY is required to generate signals")
    model = os.getenv("GEMINI_MODEL", "gemini-2.5-flash").strip()
    if not model:
        raise RuntimeError("GEMINI_MODEL cannot be empty")

    schema = {
        "type": "OBJECT",
        "properties": {
            "signals": {
                "type": "ARRAY",
                "items": {
                    "type": "OBJECT",
                    "properties": {
                        "symbol": {"type": "STRING"},
                        "direction": {
                            "type": "STRING",
                            "enum": ["BUY", "SELL", "HOLD"],
                        },
                        "confidence": {"type": "NUMBER"},
                        "rationale": {"type": "STRING"},
                    },
                    "required": ["symbol", "direction", "confidence", "rationale"],
                },
            }
        },
        "required": ["signals"],
    }
    prompt = (
        "Analyze these hourly market candles and technical indicators. For each "
        "provided symbol return exactly one conservative directional suggestion: "
        "BUY, SELL, or HOLD. Use HOLD when evidence is mixed or weak. Confidence "
        "is an estimate from 0 to 100, not a probability guarantee. Give a short "
        "rationale grounded only in the supplied data. Do not invent prices, "
        "news, or data. This is signal-only analysis; never place or describe "
        "orders. Return JSON matching the requested schema. "
        f"Market data: {json.dumps(contexts, separators=(',', ':'))}"
    )
    response = requests.post(
        f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent",
        headers={"x-goog-api-key": api_key},
        json={
            "contents": [{"parts": [{"text": prompt}]}],
            "generationConfig": {
                "responseMimeType": "application/json",
                "responseSchema": schema,
            },
        },
        timeout=60,
    )
    response.raise_for_status()
    payload = response.json()
    candidates = payload.get("candidates", [])
    if not candidates:
        block_reason = payload.get("promptFeedback", {}).get("blockReason")
        raise RuntimeError(f"Gemini returned no analysis (block reason: {block_reason or 'unspecified'})")
    parts = candidates[0].get("content", {}).get("parts", [])
    text = next((part.get("text") for part in parts if part.get("text")), None)
    if not text:
        raise RuntimeError("Gemini returned an empty analysis")
    try:
        result = json.loads(text)
    except json.JSONDecodeError as error:
        raise RuntimeError("Gemini returned invalid JSON") from error
    if not isinstance(result, dict) or not isinstance(result.get("signals"), list):
        raise RuntimeError("Gemini response is missing the signals array")
    return result


def _validate_recommendations(
    recommendations: list[dict[str, Any]], contexts: dict[str, dict[str, Any]]
) -> dict[str, dict[str, Any]]:
    validated = {}
    for recommendation in recommendations:
        if not isinstance(recommendation, dict):
            raise RuntimeError("Gemini returned a malformed signal")
        symbol = recommendation.get("symbol")
        if symbol not in contexts or symbol in validated:
            raise RuntimeError(f"Gemini returned an unknown or duplicate symbol: {symbol}")
        direction = recommendation.get("direction")
        if direction not in {"BUY", "SELL", "HOLD"}:
            raise RuntimeError(f"Gemini returned an invalid direction for {symbol}")
        confidence = recommendation.get("confidence")
        if isinstance(confidence, bool) or not isinstance(confidence, (int, float)):
            raise RuntimeError(f"Gemini returned invalid confidence for {symbol}")
        if not math.isfinite(confidence) or not 0 <= confidence <= 100:
            raise RuntimeError(f"Gemini confidence is out of range for {symbol}")
        rationale = recommendation.get("rationale")
        if not isinstance(rationale, str) or not rationale.strip():
            raise RuntimeError(f"Gemini returned no rationale for {symbol}")
        validated[symbol] = {
            "direction": direction,
            "confidence": float(confidence),
            "rationale": rationale.strip()[:600],
        }
    missing = set(contexts) - set(validated)
    if missing:
        raise RuntimeError(f"Gemini omitted signals for: {', '.join(sorted(missing))}")
    return validated


def analyze_market_data(
    candles_by_symbol: dict[str, list[dict[str, Any]]],
    analyzer=_gemini_response,
) -> list[dict[str, Any]]:
    if not candles_by_symbol:
        raise ValueError("No market data was supplied for analysis")
    unknown_symbols = set(candles_by_symbol) - set(INSTRUMENTS)
    if unknown_symbols:
        raise ValueError(f"Unsupported symbols: {', '.join(sorted(unknown_symbols))}")

    contexts = {
        symbol: market_context(candles)
        for symbol, candles in candles_by_symbol.items()
    }
    recommendations = _validate_recommendations(analyzer(contexts)["signals"], contexts)
    now = datetime.now(timezone.utc).isoformat()
    signals = []
    for symbol, context in contexts.items():
        instrument = INSTRUMENTS[symbol]
        recommendation = recommendations[symbol]
        entry = context["last_price"]
        stop_loss = None
        take_profit = None
        if recommendation["direction"] != "HOLD":
            distance = min(max(context["atr_14"] * 1.5, entry * 0.002), entry * 0.25)
            reward = distance * 2
            if recommendation["direction"] == "BUY":
                stop_loss, take_profit = entry - distance, entry + reward
            else:
                stop_loss, take_profit = entry + distance, entry - reward
        signals.append(
            {
                "id": str(uuid.uuid4()),
                "created_at": now,
                "symbol": symbol,
                "display_name": instrument.display_name,
                "market": instrument.market,
                "interval": "1h",
                "direction": recommendation["direction"],
                "confidence": recommendation["confidence"],
                "entry_price": entry,
                "stop_loss": stop_loss,
                "take_profit": take_profit,
                "rationale": recommendation["rationale"],
            }
        )
    return signals
