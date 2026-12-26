# AI-Trader Signals

This is a signals-only dashboard for Binance crypto markets and Deriv forex and
synthetic indices. It uses public market data, asks Gemini for an hourly
BUY/SELL/HOLD assessment, stores signal history in SQLite, and can notify
installed PWA clients. **It does not connect to an account or place trades.**

Charts use TradingView Lightweight Charts and candles from the same market
providers used for analysis.

## Deploy the website on Render

The repository includes a [`render.yaml`](../../render.yaml) Blueprint for a
free Render web service:

1. Push this repository to your GitHub account.
2. In Render, select **New +** → **Blueprint** and connect this repository.
3. Render detects `render.yaml`; review the `ai-trader-signals` service and
   click **Apply**.
4. Wait for the service to finish deploying, then open its `onrender.com` URL.
   The dashboard and public market charts are served over HTTPS.

The Blueprint uses `AI-Trader/signal_service/requirements.txt`, starts Uvicorn
on Render's assigned `$PORT`, and sets `/api/status` as its health check. No
Gemini key is needed for this website-only deployment; the Android app keeps
its Gemini key on the phone.

**Free Render services sleep when idle and have ephemeral storage.** The free
service hosts the dashboard and live candle endpoints, but does not run the
hourly analysis worker. Because the Android app was set up to keep signals
locally, its signals and alerts do not appear on the Render website. The site's
signal history will remain empty unless you separately deploy an always-on
worker and configure shared persistent storage. You can still use the Android
APK for on-device hourly analysis and notifications when Render is asleep.

To run the server-generated dashboard signals described below, use an
always-on web service and a separate supervised worker with the same persistent
database. Render free web instances are not suitable for that setup.

## Setup

Run commands from `AI-Trader/`. Install the project requirements, then configure
the server environment:

```bash
python3.11 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp -n .env.example .env
```

Add one Gemini API key from Google AI Studio to `.env`:

```dotenv
GEMINI_API_KEY=your_server_side_key
GEMINI_MODEL=gemini-2.5-flash
```

One key is enough to start. Free-tier model availability and quotas are set by
Google and can change. This service makes one Gemini request per hourly scan;
creating multiple keys does not guarantee a higher free quota. The key is read
only by the server and must never be added to frontend files or committed.

By default the monitored symbols are BTC/USDT, ETH/USDT and SOL/USDT on Binance;
EUR/USD, GBP/USD and USD/JPY plus Deriv Volatility 10, 25, 50, 75 and 100
indices on Deriv. Binance spot data and Deriv public candles do not require
exchange trading credentials. `DERIV_APP_ID` can override the default public
Deriv app ID.

## Start the website and analyzer

Start the dashboard API:

```bash
uvicorn signal_service.app:app --host 0.0.0.0 --port 8010
```

In a second terminal, start the persistent hourly worker:

```bash
python -m signal_service.worker
```

Both processes must use the same `.env` and database path. For a hosted service,
run them under a process supervisor such as systemd or Docker with restart-on-
failure enabled. The analysis interval defaults to one hour and can be changed
with `ANALYSIS_INTERVAL_SECONDS` (minimum 60 seconds). Keep the worker running
on an always-on server; the Android phone does not perform the analysis.

## Install on Android 9 and enable notifications

Publish the dashboard at a stable HTTPS URL. A PWA cannot receive background
push notifications from an ordinary LAN HTTP address; HTTPS is required except
for localhost development.

Generate a VAPID key pair once on the server:

```bash
python -m signal_service.generate_vapid
```

The command saves `signal_service/vapid_private.pem` and prints the public key.
Set the following in `.env` (keep the private key file and value secret):

```dotenv
VAPID_PRIVATE_KEY=/absolute/path/to/AI-Trader/signal_service/vapid_private.pem
VAPID_PUBLIC_KEY=the_public_key_printed_by_the_command
VAPID_SUBJECT=mailto:you@example.com
```

Restart the API and worker. Open the HTTPS URL in Chrome on Android, use the
browser menu to install/add the app to the home screen, then tap **Enable
notifications** and grant permission. Install and allow notifications on every
device that should receive alerts. Android power-saving settings or network
availability may delay delivery.

The worker creates hourly analysis records for all available instruments.
Directional BUY/SELL records trigger push notifications; HOLD records remain
visible in the dashboard without an alert. If a market feed or Gemini request
fails, the worker logs the error and retries on the next cycle.

## Notes

- Signals, confidence, and suggested risk levels are informational, not a
  guarantee or financial advice. ATR-based stop/target levels are examples,
  not a risk-management guarantee.
- Only the public candle endpoints are used; the app has no order execution
  path. Do not add exchange trade keys to this service.
- Push delivery and model quotas depend on the relevant providers and may have
  limits even when no-cost tiers are available.
- Configure HTTPS, process supervision, database backups, and appropriate
  access controls before exposing a self-hosted instance publicly.
