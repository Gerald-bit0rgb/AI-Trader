"""Web Push delivery for installed PWA clients."""

import json
import logging
import os

from pywebpush import WebPushException, webpush

from .storage import delete_subscription, push_subscriptions

logger = logging.getLogger(__name__)


def public_vapid_key() -> str | None:
    return os.getenv("VAPID_PUBLIC_KEY", "").strip() or None


def push_is_configured() -> bool:
    subject = os.getenv("VAPID_SUBJECT", "").strip()
    valid_subject = subject.startswith("mailto:") or subject.startswith("https://")
    return bool(
        public_vapid_key()
        and os.getenv("VAPID_PRIVATE_KEY", "").strip()
        and valid_subject
    )


def send_signal_notification(signal: dict) -> None:
    if not push_is_configured():
        logger.warning("Web Push is not configured; signal saved without a push notification")
        return
    private_key = os.environ["VAPID_PRIVATE_KEY"]
    claims = {
        "sub": os.environ["VAPID_SUBJECT"],
    }
    payload = json.dumps(
        {
            "title": f"{signal['direction']} signal: {signal['symbol']}",
            "body": (
                f"Entry {signal['entry_price']:.8g} · "
                f"{signal['confidence']:.0f}% confidence. "
                f"{signal['rationale'][:180]}"
            ),
            "url": f"/?symbol={signal['symbol']}",
        }
    )
    for subscription in push_subscriptions():
        try:
            webpush(
                subscription_info=subscription,
                data=payload,
                vapid_private_key=private_key,
                vapid_claims=claims,
            )
        except WebPushException as error:
            status = error.response.status_code if error.response is not None else None
            if status in {404, 410}:
                delete_subscription(subscription["endpoint"])
                logger.info("Removed expired push subscription (%s)", status)
            else:
                logger.exception("Web Push delivery failed (status=%s)", status)
