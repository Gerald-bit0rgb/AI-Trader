"""SQLite persistence shared by the API and analysis worker."""

import json
import os
import sqlite3
from pathlib import Path
from typing import Any


DEFAULT_DB_PATH = Path(__file__).parent / "data" / "signals.sqlite3"


def _connect() -> sqlite3.Connection:
    path = Path(os.getenv("SIGNAL_DB_PATH", "").strip() or DEFAULT_DB_PATH)
    path.parent.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(path, timeout=10)
    connection.row_factory = sqlite3.Row
    return connection


def initialize_database() -> None:
    with _connect() as connection:
        connection.execute(
            """
            CREATE TABLE IF NOT EXISTS signals (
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
            """
        )
        connection.execute(
            """
            CREATE TABLE IF NOT EXISTS push_subscriptions (
                endpoint TEXT PRIMARY KEY,
                subscription_json TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """
        )
        connection.execute(
            """
            CREATE TABLE IF NOT EXISTS worker_status (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                last_started_at TEXT,
                last_success_at TEXT,
                last_error TEXT
            )
            """
        )


def save_signal(signal: dict[str, Any]) -> None:
    with _connect() as connection:
        connection.execute(
            """
            INSERT INTO signals (
                id, created_at, symbol, display_name, market, interval,
                direction, confidence, entry_price, stop_loss, take_profit, rationale
            ) VALUES (
                :id, :created_at, :symbol, :display_name, :market, :interval,
                :direction, :confidence, :entry_price, :stop_loss, :take_profit, :rationale
            )
            """,
            signal,
        )


def recent_signals(limit: int = 50) -> list[dict[str, Any]]:
    with _connect() as connection:
        rows = connection.execute(
            "SELECT * FROM signals ORDER BY created_at DESC LIMIT ?", (limit,)
        ).fetchall()
    return [dict(row) for row in rows]


def save_subscription(subscription: dict[str, Any], created_at: str) -> None:
    with _connect() as connection:
        connection.execute(
            """
            INSERT INTO push_subscriptions (endpoint, subscription_json, created_at)
            VALUES (?, ?, ?)
            ON CONFLICT(endpoint) DO UPDATE SET
                subscription_json = excluded.subscription_json,
                created_at = excluded.created_at
            """,
            (subscription["endpoint"], json.dumps(subscription), created_at),
        )


def push_subscriptions() -> list[dict[str, Any]]:
    with _connect() as connection:
        rows = connection.execute(
            "SELECT subscription_json FROM push_subscriptions"
        ).fetchall()
    return [json.loads(row["subscription_json"]) for row in rows]


def delete_subscription(endpoint: str) -> None:
    with _connect() as connection:
        connection.execute(
            "DELETE FROM push_subscriptions WHERE endpoint = ?", (endpoint,)
        )


def record_worker_start(started_at: str) -> None:
    with _connect() as connection:
        connection.execute(
            """
            INSERT INTO worker_status (id, last_started_at, last_success_at, last_error)
            VALUES (1, ?, NULL, NULL)
            ON CONFLICT(id) DO UPDATE SET
                last_started_at = excluded.last_started_at,
                last_error = NULL
            """,
            (started_at,),
        )


def record_worker_result(success_at: str | None, error: str | None) -> None:
    with _connect() as connection:
        connection.execute(
            """
            UPDATE worker_status
            SET last_success_at = COALESCE(?, last_success_at), last_error = ?
            WHERE id = 1
            """,
            (success_at, error),
        )


def get_worker_status() -> dict[str, Any] | None:
    with _connect() as connection:
        row = connection.execute(
            """
            SELECT last_started_at, last_success_at, last_error
            FROM worker_status WHERE id = 1
            """
        ).fetchone()
    return dict(row) if row else None
