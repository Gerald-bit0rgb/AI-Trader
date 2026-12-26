"""Generate and save a VAPID key pair for browser push notifications."""

import base64
from pathlib import Path

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec


def main() -> None:
    private_key = ec.generate_private_key(ec.SECP256R1())
    pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    path = Path(__file__).parent / "vapid_private.pem"
    path.write_bytes(pem)
    path.chmod(0o600)
    public_bytes = private_key.public_key().public_bytes(
        encoding=serialization.Encoding.X962,
        format=serialization.PublicFormat.UncompressedPoint,
    )
    public_key = base64.urlsafe_b64encode(public_bytes).decode().rstrip("=")
    print(f"Private key saved to {path}")
    print("Set VAPID_PRIVATE_KEY to that file path and add this to .env:")
    print(f"VAPID_PUBLIC_KEY={public_key}")
    print("Set VAPID_SUBJECT to a mailto: address you control.")


if __name__ == "__main__":
    main()
