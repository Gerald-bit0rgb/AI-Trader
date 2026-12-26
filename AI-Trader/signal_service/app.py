"""FastAPI web app for the signals dashboard and PWA."""

import os
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from fastapi import FastAPI, HTTPException, Query
from fastapi.responses import FileResponse
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, HttpUrl, field_validator
from requests import RequestException
from websockets.exceptions import WebSocketException

from .market_data import DEFAULT_SYMBOLS, INSTRUMENTS, INTERVALS, fetch_candles
from .push import public_vapid_key, push_is_configured
from .storage import (
    get_worker_status,
    initialize_database,
    recent_signals,
    save_subscription,
)

STATIC_DIR = Path(__file__).parent / "static"
app = FastAPI(title="AI-Trader Signals", version="1.0.0")
app.mount("/static", StaticFiles(directory=STATIC_DIR), name="static")


class PushKeys(BaseModel):
    p256dh: str = Field(min_length=1, max_length=256)
    auth: str = Field(min_length=1, max_length=256)


class PushSubscription(BaseModel):
    endpoint: HttpUrl
    keys: PushKeys

    @field_validator("endpoint")
    @classmethod
    def endpoint_must_be_push_service(cls, endpoint: HttpUrl) -> HttpUrl:
        host = (endpoint.host or "").lower().rstrip(".")
        allowed = (
            host == "fcm.googleapis.com"
            or host == "web.push.apple.com"
            or host == "updates.push.services.mozilla.com"
            or host.endswith(".push.services.mozilla.com")
            or host.endswith(".notify.windows.com")
        )
        if endpoint.scheme != "https" or not allowed:
            raise ValueError("Push endpoint must use HTTPS on a supported push service")
        return endpoint


@app.on_event("startup")
def startup() -> None:
    initialize_database()


@app.get("/")
def dashboard() -> FileResponse:
    return FileResponse(STATIC_DIR / "index.html")


@app.get("/manifest.webmanifest")
def manifest() -> FileResponse:
    return FileResponse(
        STATIC_DIR / "manifest.webmanifest",
        media_type="application/manifest+json",
    )


@app.get("/sw.js")
def service_worker() -> FileResponse:
    return FileResponse(
        STATIC_DIR / "sw.js",
        media_type="application/javascript",
        headers={"Service-Worker-Allowed": "/"},
    )


@app.get("/api/status")
def status() -> dict[str, Any]:
    latest = recent_signals(limit=1)
    return {
        "analysis_configured": bool(os.getenv("GEMINI_API_KEY", "").strip()),
        "push_configured": push_is_configured(),
        "analysis_interval_seconds": int(
            os.getenv("ANALYSIS_INTERVAL_SECONDS", "3600")
        ),
        "last_signal_at": latest[0]["created_at"] if latest else None,
        "worker": get_worker_status(),
    }


@app.get("/api/symbols")
def symbols() -> list[dict[str, str]]:
    return [
        {
            "symbol": symbol,
            "display_name": INSTRUMENTS[symbol].display_name,
            "market": INSTRUMENTS[symbol].market,
        }
        for symbol in DEFAULT_SYMBOLS
    ]


@app.get("/api/signals")
def signals(limit: int = Query(default=50, ge=1, le=100)) -> list[dict[str, Any]]:
    return recent_signals(limit)


@app.get("/api/candles")
def candles(
    symbol: str = Query(..., min_length=1, max_length=20),
    interval: str = Query(default="1h"),
    limit: int = Query(default=100, ge=2, le=500),
) -> list[dict[str, Any]]:
    if symbol not in INSTRUMENTS:
        raise HTTPException(status_code=404, detail="Unsupported symbol")
    if interval not in INTERVALS:
        raise HTTPException(status_code=422, detail="Unsupported interval")
    try:
        return fetch_candles(symbol, interval, limit)
    except (
        ValueError,
        RuntimeError,
        RequestException,
        WebSocketException,
        TimeoutError,
        OSError,
    ) as error:
        raise HTTPException(status_code=502, detail=str(error)) from error


@app.get("/api/push/config")
def push_config() -> dict[str, Any]:
    return {
        "enabled": push_is_configured(),
        "public_key": public_vapid_key(),
    }


@app.post("/api/push/subscriptions", status_code=201)
def register_push_subscription(subscription: PushSubscription) -> dict[str, bool]:
    if not push_is_configured():
        raise HTTPException(status_code=503, detail="Web Push is not configured")
    serialized = subscription.model_dump(mode="json")
    save_subscription(
        serialized,
        datetime.now(timezone.utc).isoformat(),
    )
    return {"saved": True}
