package ai.trader.signals

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var statusText: TextView
    private lateinit var statusDot: TextView
    private lateinit var apiKeyInput: EditText
    private lateinit var saveKeyButton: Button
    private lateinit var monitorButton: Button
    private lateinit var rebootSwitch: CheckBox
    private lateinit var chartWebView: WebView
    private lateinit var instrumentSpinner: Spinner
    private lateinit var intervalSpinner: Spinner
    private lateinit var signalsContainer: LinearLayout
    private lateinit var signalStore: SignalStore
    private var chartReady = false
    private var chartLoading = false
    private var waitingForAlarmPermission = false
    private var hasSavedKey = false

    private val signalUpdateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshSignals()
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshSignals()
            if (!isFinishing) mainHandler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.rgb(9, 14, 24)
        window.navigationBarColor = Color.rgb(9, 14, 24)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        val root = buildScreen()
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                systemBars.top + dp(18),
                view.paddingRight,
                systemBars.bottom + dp(24),
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
        signalStore = SignalStore(this)
        updateMonitorControls()
        refreshSignals()
        loadChart()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(SignalMonitorService.ACTION_UPDATED)
        ContextCompat.registerReceiver(
            this,
            signalUpdateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        mainHandler.post(refreshRunnable)
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAlarmPermission) {
            waitingForAlarmPermission = false
            if (Build.VERSION.SDK_INT >= 31 &&
                getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()
            ) {
                mainHandler.post { requestBatteryExemption() }
            }
        }
    }

    override fun onStop() {
        mainHandler.removeCallbacks(refreshRunnable)
        unregisterReceiver(signalUpdateReceiver)
        super.onStop()
    }

    override fun onDestroy() {
        chartWebView.destroy()
        signalStore.close()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun buildScreen(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(9, 14, 24))
            clipToPadding = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(32))
        }
        scroll.addView(content)

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brandRow.addView(text("↗", 25, ACCENT, true), LinearLayout.LayoutParams(dp(40), dp(40)))
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("AI-TRADER", 15, WHITE, true))
        brand.addView(text("SIGNAL DESK", 9, MUTED, false))
        brandRow.addView(brand)
        val statusSpace = View(this)
        brandRow.addView(statusSpace, LinearLayout.LayoutParams(0, 1, 1f))
        statusDot = text("●", 11, AMBER, true)
        brandRow.addView(statusDot)
        statusText = text("Checking analyzer", 10, MUTED, false)
        brandRow.addView(statusText)
        content.addView(brandRow)
        content.addView(divider(top = 15, bottom = 20))

        content.addView(text("YOUR MARKET, AT A GLANCE", 10, ACCENT, true))
        content.addView(text("Signals.\nNot trades.", 34, WHITE, true).apply {
            setPadding(0, dp(12), 0, dp(8))
        })
        content.addView(text(
            "Hourly AI analysis for crypto, forex and Deriv indices. Review every idea before acting.",
            13,
            MUTED,
        ).apply { setPadding(0, 0, 0, dp(16)) })

        content.addView(card().apply {
            addView(text("ON-DEVICE ANALYSIS", 10, ACCENT, true))
            addView(text(
                "Analysis runs on this phone. Allow exact alarms and unrestricted battery use for best hourly reliability while locked. A persistent notification stays visible.",
                12,
                LIGHT,
            ).apply { setPadding(0, dp(8), 0, 0) })
        }, cardParams(top = 0, bottom = 14))

        content.addView(sectionTitle("Gemini API key"))
        val settingsCard = card()
        apiKeyInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            hint = if (SecureKeyStore.hasKey(this@MainActivity)) {
                "Key saved securely on this phone"
            } else {
                "Paste your Gemini API key"
            }
            setHintTextColor(MUTED)
            setTextColor(WHITE)
            textSize = 13f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = roundedBackground(0xff0b1220.toInt(), 0xff2b3749.toInt(), 7)
        }
        settingsCard.addView(apiKeyInput, LinearLayout.LayoutParams(-1, dp(48)))
        hasSavedKey = SecureKeyStore.hasKey(this)
        val keyButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        saveKeyButton = button(if (hasSavedKey) "Replace key" else "Save key", primary = true)
        saveKeyButton.setOnClickListener { saveApiKey() }
        keyButtons.addView(saveKeyButton)
        if (hasSavedKey) {
            keyButtons.addView(button("Remove", primary = false).apply {
                setOnClickListener {
                    if (settings().getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)) {
                        startService(
                            Intent(this@MainActivity, SignalMonitorService::class.java)
                                .setAction(SignalMonitorService.ACTION_STOP),
                        )
                    }
                    SecureKeyStore.clear(this@MainActivity)
                    hasSavedKey = false
                    apiKeyInput.setText("")
                    apiKeyInput.hint = "Paste your Gemini API key"
                    saveKeyButton.text = "Save key"
                    updateMonitorControls()
                    Toast.makeText(this@MainActivity, "Saved key removed from this phone", Toast.LENGTH_SHORT).show()
                }
            }, LinearLayout.LayoutParams(-2, dp(42)).apply { leftMargin = dp(8) })
        }
        settingsCard.addView(keyButtons, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(10)
        })
        settingsCard.addView(text(
            "Encrypted with Android Keystore. The key is sent only to Google Gemini; it is never put in the APK or uploaded to Render.",
            10,
            MUTED,
        ).apply { setPadding(0, dp(9), 0, 0) })
        content.addView(settingsCard, cardParams(top = 9, bottom = 14))

        rebootSwitch = CheckBox(this).apply {
            text = "Resume analysis after phone restart"
            textSize = 12f
            setTextColor(LIGHT)
            buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            isChecked = settings().getBoolean(RESUME_AFTER_BOOT_KEY, true)
            setOnCheckedChangeListener { _, checked ->
                settings().edit().putBoolean(RESUME_AFTER_BOOT_KEY, checked).apply()
            }
        }
        content.addView(rebootSwitch)

        val controlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        monitorButton = button("Start hourly analysis", primary = true)
        monitorButton.setOnClickListener { toggleMonitoring() }
        controlRow.addView(monitorButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        controlRow.addView(button("Battery", primary = false).apply {
            setOnClickListener { requestBatteryExemption() }
        }, LinearLayout.LayoutParams(dp(92), dp(46)).apply { leftMargin = dp(9) })
        content.addView(controlRow, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(6)
        })

        content.addView(sectionTitle("Market chart").apply { setPadding(0, dp(26), 0, dp(10)) })
        val chartControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        instrumentSpinner = spinner(MarketData.instruments.map { "${it.name} (${it.symbol})" })
        intervalSpinner = spinner(listOf("1 hour", "4 hours", "1 day"))
        chartControls.addView(instrumentSpinner, LinearLayout.LayoutParams(0, dp(44), 1f))
        chartControls.addView(intervalSpinner, LinearLayout.LayoutParams(dp(105), dp(44)).apply {
            leftMargin = dp(8)
        })
        content.addView(chartControls)

        chartWebView = WebView(this).apply {
            setBackgroundColor(PANEL)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = false
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    chartReady = true
                    chartLoading = false
                    loadChart()
                }
            }
            webChromeClient = WebChromeClient()
        }
        content.addView(chartWebView, LinearLayout.LayoutParams(-1, dp(250)).apply {
            topMargin = dp(8)
        })
        instrumentSpinner.onItemSelectedListener = SimpleItemSelectedListener { loadChart() }
        intervalSpinner.onItemSelectedListener = SimpleItemSelectedListener { loadChart() }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(sectionTitle("Recent signals"), LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(button("Refresh", primary = false).apply {
            setOnClickListener { refreshSignals() }
        })
        content.addView(titleRow, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(26)
            bottomMargin = dp(10)
        })
        signalsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(signalsContainer)

        content.addView(text(
            "For information only. AI-generated signals can be wrong and are not financial advice. No trades are executed. Your phone, network and Gemini quota must be available for analysis.",
            10,
            MUTED,
        ).apply {
            setPadding(0, dp(24), 0, 0)
            gravity = Gravity.CENTER
        })
        return scroll
    }

    private fun saveApiKey() {
        val key = apiKeyInput.text.toString().trim()
        if (key.isBlank()) {
            Toast.makeText(this, "Enter a Gemini API key first", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            SecureKeyStore.save(this, key)
            apiKeyInput.setText("")
            apiKeyInput.hint = "Key saved securely on this phone"
            hasSavedKey = true
            saveKeyButton.text = "Replace key"
            updateMonitorControls()
            Toast.makeText(this, "Gemini key saved on this phone", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not save key: ${error.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleMonitoring() {
        val enabled = settings().getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)
        if (enabled) {
            stopMonitoring()
            return
        }
        if (!SecureKeyStore.hasKey(this)) {
            Toast.makeText(this, "Save your Gemini key before starting.", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
            return
        }
        startMonitoring()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                startMonitoring()
            } else {
                Toast.makeText(
                    this,
                    "Analysis can run, but Android will hide signal alerts without notification permission.",
                    Toast.LENGTH_LONG,
                ).show()
                startMonitoring()
            }
        }
    }

    private fun startMonitoring() {
        settings().edit()
            .putBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, true)
            .remove(SignalMonitorService.LAST_ERROR_KEY)
            .apply()
        ContextCompat.startForegroundService(
            this,
            Intent(this, SignalMonitorService::class.java),
        )
        updateMonitorControls()
        Toast.makeText(this, "Hourly analysis started on this phone.", Toast.LENGTH_SHORT).show()
    }

    private fun stopMonitoring() {
        startService(
            Intent(this, SignalMonitorService::class.java)
                .setAction(SignalMonitorService.ACTION_STOP),
        )
        updateMonitorControls()
        Toast.makeText(this, "Hourly analysis stopped.", Toast.LENGTH_SHORT).show()
    }

    private fun updateMonitorControls() {
        if (!::monitorButton.isInitialized) return
        hasSavedKey = SecureKeyStore.hasKey(this)
        val enabled = settings().getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)
        monitorButton.text = if (enabled) "Stop hourly analysis" else "Start hourly analysis"
        monitorButton.setBackgroundColor(if (enabled) 0xff402631.toInt() else ACCENT)
        monitorButton.setTextColor(if (enabled) 0xffffa0aa.toInt() else 0xff07130f.toInt())
        monitorButton.isEnabled = hasSavedKey
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= 31) {
            val alarmManager = getSystemService(android.app.AlarmManager::class.java)
            if (!alarmManager.canScheduleExactAlarms()) {
                try {
                    waitingForAlarmPermission = true
                    startActivity(
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                            .setData(Uri.parse("package:$packageName")),
                    )
                    return
                } catch (error: Exception) {
                    Toast.makeText(
                        this,
                        "Allow exact alarms in Android special app access for hourly monitoring.",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Battery optimization is already disabled for this app.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName")),
            )
        } catch (error: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun loadChart() {
        if (!::chartWebView.isInitialized) return
        if (!chartReady) {
            if (!chartLoading) {
                chartLoading = true
                chartWebView.loadUrl("file:///android_asset/chart.html")
            }
            return
        }
        val instrument = MarketData.instruments.getOrNull(instrumentSpinner.selectedItemPosition) ?: return
        val interval = when (intervalSpinner.selectedItemPosition) {
            1 -> "4h"
            2 -> "1d"
            else -> "1h"
        }
        executor.execute {
            try {
                val candles = MarketData.fetchCandles(instrument, interval, 120)
                val json = org.json.JSONArray()
                candles.forEach { candle ->
                    json.put(
                        org.json.JSONObject()
                            .put("time", candle.time)
                            .put("open", candle.open)
                            .put("high", candle.high)
                            .put("low", candle.low)
                            .put("close", candle.close),
                    )
                }
                runOnUiThread {
                    chartWebView.evaluateJavascript("window.setCandles($json)", null)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this,
                        "Could not load chart: ${error.message ?: "market data unavailable"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun refreshSignals() {
        if (!::signalsContainer.isInitialized) return
        executor.execute {
            val signals = try {
                signalStore.latest()
            } catch (error: Exception) {
                runOnUiThread {
                    statusText.text = "Signal storage error"
                    statusDot.setTextColor(AMBER)
                }
                return@execute
            }
            runOnUiThread {
                signalsContainer.removeAllViews()
                if (signals.isEmpty()) {
                    val empty = card().apply {
                        addView(text("No signals yet", 14, WHITE, true))
                        addView(text(
                            "Start hourly analysis. The first scan begins immediately.",
                            11,
                            MUTED,
                        ).apply { setPadding(0, dp(6), 0, 0) })
                    }
                    signalsContainer.addView(empty, cardParams(top = 4, bottom = 0))
                } else {
                    signals.forEach { signal ->
                        signalsContainer.addView(signalCard(signal), cardParams(top = 4, bottom = 6))
                    }
                }
                updateAnalyzerStatus()
            }
        }
    }

    private fun updateAnalyzerStatus() {
        val enabled = settings().getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)
        val error = settings().getString(SignalMonitorService.LAST_ERROR_KEY, null)
        statusText.text = when {
            !SecureKeyStore.hasKey(this) -> "Add Gemini key"
            error != null -> "Analyzer needs attention"
            enabled -> "Phone analyzer active"
            else -> "Analyzer stopped"
        }
        statusDot.setTextColor(
            when {
                enabled && error == null -> ACCENT
                else -> AMBER
            },
        )
        updateMonitorControls()
    }

    private fun signalCard(signal: Signal): View = card().apply {
        val heading = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(
            text(signal.direction, 11, directionColor(signal.direction), true),
            LinearLayout.LayoutParams(dp(70), -2),
        )
        heading.addView(text(signal.displayName, 13, WHITE, true), LinearLayout.LayoutParams(0, -2, 1f))
        addView(heading)
        addView(text(
            "${signal.symbol}  ·  ${signal.confidence.toInt()}% confidence  ·  ${signal.interval}",
            10,
            MUTED,
        ).apply { setPadding(0, dp(7), 0, 0) })
        val levels = if (signal.direction == "HOLD") {
            "Entry ${formatPrice(signal.entryPrice)}"
        } else {
            "Entry ${formatPrice(signal.entryPrice)}   Stop ${formatPrice(signal.stopLoss)}   Target ${formatPrice(signal.takeProfit)}"
        }
        addView(text(levels, 10, LIGHT, false).apply { setPadding(0, dp(7), 0, 0) })
        addView(text(signal.rationale, 11, LIGHT, false).apply { setPadding(0, dp(8), 0, 0) })
        addView(text(formatTime(signal.createdAt), 9, MUTED, false).apply { setPadding(0, dp(7), 0, 0) })
    }

    private fun settings() =
        getSharedPreferences(SignalMonitorService.SETTINGS, Context.MODE_PRIVATE)

    private fun sectionTitle(label: String) = text(label, 16, WHITE, true)

    private fun text(
        value: String,
        size: Int,
        color: Int,
        bold: Boolean = false,
    ) = TextView(this).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = true
    }

    private fun button(label: String, primary: Boolean) = Button(this).apply {
        text = label
        textSize = 11f
        isAllCaps = false
        minHeight = dp(42)
        minimumHeight = dp(42)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(if (primary) 0xff07130f.toInt() else WHITE)
        background = roundedBackground(
            if (primary) ACCENT else 0xff172130.toInt(),
            if (primary) ACCENT else 0xff354456.toInt(),
            8,
        )
    }

    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(
            this@MainActivity,
            android.R.layout.simple_spinner_dropdown_item,
            items,
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        setBackgroundColor(0xff172130.toInt())
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = roundedBackground(PANEL, 0xff202b3b.toInt(), 9)
    }

    private fun cardParams(top: Int, bottom: Int) = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    private fun divider(top: Int, bottom: Int) = View(this).apply {
        setBackgroundColor(0xff202b3b.toInt())
        layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }
    }

    private fun roundedBackground(fill: Int, stroke: Int, radius: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(fill)
            setCornerRadius(dp(radius).toFloat())
            setStroke(dp(1), stroke)
        }

    private fun directionColor(direction: String) = when (direction) {
        "BUY" -> ACCENT
        "SELL" -> 0xffff929b.toInt()
        else -> 0xffd9bd7c.toInt()
    }

    private fun formatPrice(value: Double?) =
        value?.let { String.format(Locale.US, "%.8g", it) } ?: "—"

    private fun formatTime(iso: String): String = try {
        DateTimeFormatter.ofPattern("MMM d, HH:mm")
            .withZone(ZoneId.systemDefault())
            .format(Instant.parse(iso))
    } catch (_: Exception) {
        iso
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private class SimpleItemSelectedListener(
        private val onSelected: () -> Unit,
    ) : android.widget.AdapterView.OnItemSelectedListener {
        override fun onItemSelected(
            parent: android.widget.AdapterView<*>?,
            view: View?,
            position: Int,
            id: Long,
        ) = onSelected()

        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
    }

    companion object {
        private const val NOTIFICATION_PERMISSION_REQUEST = 703
        const val RESUME_AFTER_BOOT_KEY = "resume_after_boot"
        private const val PANEL = 0xff101725.toInt()
        private const val WHITE = 0xffe9edf5.toInt()
        private const val LIGHT = 0xffaab4c3.toInt()
        private const val MUTED = 0xff8993a5.toInt()
        private const val ACCENT = 0xff65e0b4.toInt()
        private const val AMBER = 0xffe5b967.toInt()
    }
}
