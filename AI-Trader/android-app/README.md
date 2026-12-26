# AI-Trader Signals for Android

The Android app analyzes markets on the phone. It does **not** depend on the
Render website or an always-on server:

- Binance public candles: BTC/USDT, ETH/USDT, SOL/USDT
- Deriv public candles: EUR/USD, GBP/USD, USD/JPY, and Volatility 10/25/50/75/100
- Gemini generates BUY/SELL/HOLD signals hourly
- Signals are kept in a local SQLite database; BUY/SELL signals show Android
  notifications
- TradingView Lightweight Charts displays the selected market
- No broker credentials or order execution

## Build and install

The repository's GitHub Actions workflow builds a debug-signed APK. After
the workflow completes, download the `ai-trader-signals-debug-apk` artifact,
extract `app-debug.apk`, and transfer it to the phone. Open it on Android 9 or
newer and allow installation from that source when Android asks.

To build locally, install Android Studio or the Android SDK and JDK 17, then
run from this directory:

```bash
./gradlew assembleDebug
```

The APK is written to
`app/build/outputs/apk/debug/app-debug.apk`. A locally generated APK is not
signed for Play Store distribution; this debug build is for personal
sideloading.

## First launch

1. Open **AI-Trader Signals** and paste your own Gemini API key.
2. Tap **Save key**. It is encrypted using Android Keystore on that phone and
   sent only to Google's Gemini API. It is not embedded in the APK and is not
   uploaded to Render.
3. Grant notification permission and tap **Start hourly analysis**.
4. Use **Battery** to allow exact alarms (Android 12+) and open Android's
   battery-optimization exemption prompt. If Android opens its exact-alarm
   settings, grant access and return; the app will then open battery settings.
   Allow the app to run unrestricted. Keep the ongoing **AI-Trader analysis is
   on** notification visible.
5. Leave **Resume analysis after phone restart** enabled if desired.

The first scan starts immediately. Later scans run about once per hour. The
app attempts to resume after a reboot while that option is enabled, but the
service may not start until the phone is unlocked on some Android builds.

Android 9 supports a foreground service, which keeps analysis eligible to run
with the screen off. Exact alarms are used where Android allows them; otherwise
the hourly schedule can be delayed. It is not an absolute uptime guarantee:
force-stopping the app, manufacturer battery controls, no network, Android
resource pressure, Gemini limits, or market-provider outages can stop or delay
scans. This app uses a persistent notification and a short wake lock during
each scan; battery use will be higher than a passive web page.

The website hosted on a free Render service is separate and may sleep. The APK
continues locally when that happens; this version does not synchronize phone
signals to the website. Render deployment steps and the free-tier limitations
are in the [`signal_service` guide](../signal_service/README.md#deploy-the-website-on-render).

## Privacy and limits

- Enter the Gemini key on your own phone; do not share a personal APK with a
  key built into it. API keys in any distributed APK can be extracted.
- The app sends market candles and technical indicators plus the key to Google
  Gemini over HTTPS. No trade or brokerage account credentials are used.
- Gemini's free-tier availability and quotas can change. This build makes one
  Gemini request per hourly scan; free usage is not guaranteed.
- Signals and suggested ATR stop/target levels are examples, not financial
  advice or a guarantee. Verify market prices before making any decision.
