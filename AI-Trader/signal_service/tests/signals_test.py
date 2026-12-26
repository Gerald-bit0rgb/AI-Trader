import unittest

from pydantic import ValidationError

from signal_service.app import PushSubscription
from signal_service.signals import analyze_market_data, market_context


def candles(start=100.0):
    return [
        {
            "time": index * 3600,
            "open": start + index,
            "high": start + index + 2,
            "low": start + index - 1,
            "close": start + index + 1,
            "volume": 10,
        }
        for index in range(30)
    ]


class SignalAnalysisTests(unittest.TestCase):
    def test_context_calculates_price_and_indicators(self):
        context = market_context(candles())

        self.assertEqual(context["last_price"], 130)
        self.assertEqual(len(context["last_24_closes"]), 24)
        self.assertGreater(context["rsi_14"], 0)
        self.assertGreater(context["atr_14"], 0)

    def test_flat_market_has_neutral_rsi(self):
        flat = [
            {"time": i, "open": 100, "high": 101, "low": 99, "close": 100}
            for i in range(20)
        ]

        self.assertEqual(market_context(flat)["rsi_14"], 50)

    def test_directions_have_valid_levels_and_hold_has_none(self):
        market_data = {
            "BTCUSDT": candles(),
            "ETHUSDT": candles(200),
            "SOLUSDT": candles(50),
        }

        def analyzer(contexts):
            return {
                "signals": [
                    {"symbol": "BTCUSDT", "direction": "BUY", "confidence": 80, "rationale": "Uptrend"},
                    {"symbol": "ETHUSDT", "direction": "SELL", "confidence": 70, "rationale": "Weak momentum"},
                    {"symbol": "SOLUSDT", "direction": "HOLD", "confidence": 50, "rationale": "Mixed data"},
                ]
            }

        result = {signal["symbol"]: signal for signal in analyze_market_data(market_data, analyzer)}
        buy = result["BTCUSDT"]
        sell = result["ETHUSDT"]
        hold = result["SOLUSDT"]

        self.assertLess(buy["stop_loss"], buy["entry_price"])
        self.assertGreater(buy["take_profit"], buy["entry_price"])
        self.assertGreater(sell["stop_loss"], sell["entry_price"])
        self.assertLess(sell["take_profit"], sell["entry_price"])
        self.assertIsNone(hold["stop_loss"])
        self.assertIsNone(hold["take_profit"])

    def test_rejects_missing_and_invalid_recommendations(self):
        data = {"BTCUSDT": candles()}

        for recommendation in (
            [],
            [{"symbol": "BTCUSDT", "direction": "BUY", "confidence": 101, "rationale": "bad"}],
            [{"symbol": "UNKNOWN", "direction": "BUY", "confidence": 50, "rationale": "bad"}],
        ):
            with self.subTest(recommendation=recommendation):
                with self.assertRaises(RuntimeError):
                    analyze_market_data(data, lambda _: {"signals": recommendation})

    def test_push_subscription_rejects_non_push_hosts(self):
        valid = {
            "endpoint": "https://fcm.googleapis.com/fcm/send/example",
            "keys": {"p256dh": "public", "auth": "secret"},
        }
        self.assertEqual(PushSubscription(**valid).endpoint.host, "fcm.googleapis.com")
        for endpoint in (
            "http://fcm.googleapis.com/fcm/send/example",
            "https://127.0.0.1/internal",
            "https://attacker.example/push",
        ):
            with self.subTest(endpoint=endpoint):
                with self.assertRaises(ValidationError):
                    PushSubscription(**{**valid, "endpoint": endpoint})


if __name__ == "__main__":
    unittest.main()
