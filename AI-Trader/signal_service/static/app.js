const state = {
  symbols: [],
  signals: [],
  filter: 'all',
  chart: null,
  candleSeries: null,
  resizeObserver: null,
  pushConfig: null,
  analysisConfigured: false
}

const byId = id => document.getElementById(id)
const escapeHtml = value => String(value).replace(/[&<>"']/g, char => ({
  '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
})[char])

async function api(path, options = {}) {
  const response = await fetch(path, {
    ...options,
    headers: { ...(options.body ? { 'Content-Type': 'application/json' } : {}), ...options.headers }
  })
  if (!response.ok) {
    let detail = `Request failed (${response.status})`
    try {
      const body = await response.json()
      if (body.detail) detail = body.detail
    } catch (error) {
      console.error('Could not read API error response', error)
    }
    throw new Error(detail)
  }
  return response.json()
}

function setServiceStatus(text, online = false) {
  byId('service-status').textContent = text
  document.querySelector('.pulse-dot').classList.toggle('online', online)
}

function formatPrice(value) {
  if (value === null || value === undefined || !Number.isFinite(Number(value))) return '—'
  return new Intl.NumberFormat(undefined, { maximumSignificantDigits: 8 }).format(Number(value))
}

function formatTime(value) {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return 'Unknown time'
  return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(date)
}

function renderLatestSignal(signal) {
  const container = byId('latest-signal')
  if (!signal) {
    container.className = 'latest-signal empty-state'
    container.innerHTML = '<span class="empty-icon" aria-hidden="true">⌁</span><strong>Waiting for the first analysis</strong><span>The server will publish its first signals after setup.</span>'
    return
  }
  container.className = 'latest-signal'
  container.innerHTML = `
    <div class="signal-side">
      <span class="direction ${escapeHtml(signal.direction)}">${escapeHtml(signal.direction)}</span>
      <span class="snapshot-market">${escapeHtml(signal.market.replace('_', ' '))}</span>
    </div>
    <div class="snapshot-symbol">${escapeHtml(signal.display_name)}</div>
    <div class="snapshot-price">${formatPrice(signal.entry_price)}</div>
    <div class="snapshot-market">${escapeHtml(signal.symbol)} · ${Number(signal.confidence).toFixed(0)}% confidence</div>
    <div class="snapshot-market">${escapeHtml(formatTime(signal.created_at))}</div>
  `
}

function signalCard(signal) {
  const risk = signal.direction === 'HOLD'
    ? 'No levels for HOLD'
    : `Stop ${formatPrice(signal.stop_loss)} · Target ${formatPrice(signal.take_profit)}`
  return `
    <article class="signal-card">
      <div>
        <span class="direction ${escapeHtml(signal.direction)}">${escapeHtml(signal.direction)}</span>
        <span class="signal-symbol">${escapeHtml(signal.display_name)} · ${escapeHtml(signal.symbol)}</span>
      </div>
      <div><span class="signal-label">ENTRY</span><span class="signal-value">${formatPrice(signal.entry_price)}</span></div>
      <div><span class="signal-label">RISK LEVELS</span><span class="signal-value">${risk}</span></div>
      <div><span class="signal-label">CONFIDENCE · TIME</span><span class="signal-value">${Number(signal.confidence).toFixed(0)}%</span><span class="signal-symbol">${escapeHtml(formatTime(signal.created_at))}</span></div>
      <div class="signal-reason">${escapeHtml(signal.rationale)}</div>
    </article>
  `
}

function renderSignals() {
  const filtered = state.filter === 'all'
    ? state.signals
    : state.signals.filter(signal => signal.market === state.filter)
  byId('signals-list').innerHTML = filtered.length
    ? filtered.map(signalCard).join('')
    : '<div class="empty-list">No signals in this category yet.</div>'
  renderLatestSignal(filtered[0] || state.signals[0])
}

async function loadSignals() {
  try {
    state.signals = await api('/api/signals?limit=60')
    renderSignals()
    byId('last-updated').textContent = `UPDATED ${new Date().toLocaleTimeString()}`
  } catch (error) {
    console.error('Could not load signals', error)
    byId('signals-list').innerHTML = `<div class="empty-list">${escapeHtml(error.message)}</div>`
    setServiceStatus('Server data unavailable')
  }
  try {
    const status = await api('/api/status')
    state.analysisConfigured = status.analysis_configured
    if (!state.analysisConfigured) {
      setServiceStatus('Add Gemini API key')
    } else if (status.worker?.last_error) {
      setServiceStatus('Analyzer needs attention')
    } else if (!status.worker?.last_success_at) {
      setServiceStatus('Waiting for first server analysis', true)
    } else if (
      Date.now() - new Date(status.worker.last_success_at).getTime()
      > status.analysis_interval_seconds * 2_000
    ) {
      setServiceStatus('Analyzer is overdue')
    } else {
      setServiceStatus('Signal service connected', true)
    }
  } catch (error) {
    console.error('Could not load analyzer status', error)
  }
}

function initializeChart() {
  const element = byId('chart')
  if (!window.LightweightCharts) {
    byId('chart-error').hidden = false
    byId('chart-error').textContent = 'Chart library did not load. Check your internet connection.'
    return
  }
  state.chart = LightweightCharts.createChart(element, {
    width: element.clientWidth,
    height: element.clientHeight,
    layout: { background: { color: '#101725' }, textColor: '#929fb2' },
    grid: { vertLines: { color: '#1b2635' }, horzLines: { color: '#1b2635' } },
    rightPriceScale: { borderColor: '#263244' },
    timeScale: { borderColor: '#263244', timeVisible: true, secondsVisible: false },
    crosshair: { mode: LightweightCharts.CrosshairMode.Normal }
  })
  state.candleSeries = state.chart.addCandlestickSeries({
    upColor: '#65e0b4',
    downColor: '#f17987',
    borderUpColor: '#65e0b4',
    borderDownColor: '#f17987',
    wickUpColor: '#65e0b4',
    wickDownColor: '#f17987'
  })
  state.resizeObserver = new ResizeObserver(entries => {
    const width = entries[0]?.contentRect.width
    if (width) state.chart.applyOptions({ width })
  })
  state.resizeObserver.observe(element)
}

async function loadChart() {
  if (!state.candleSeries) return
  const symbol = byId('symbol-select').value
  const interval = byId('interval-select').value
  const instrument = state.symbols.find(item => item.symbol === symbol)
  byId('chart-title').textContent = instrument ? instrument.display_name : symbol
  byId('chart-error').hidden = true
  try {
    const candles = await api(`/api/candles?symbol=${encodeURIComponent(symbol)}&interval=${interval}&limit=150`)
    state.candleSeries.setData(candles.map(candle => ({
      time: candle.time,
      open: candle.open,
      high: candle.high,
      low: candle.low,
      close: candle.close
    })))
    state.chart.timeScale().fitContent()
  } catch (error) {
    console.error(`Could not load candles for ${symbol}`, error)
    byId('chart-error').hidden = false
    byId('chart-error').textContent = error.message
  }
}

function decodeVapidKey(key) {
  const padded = key + '='.repeat((4 - key.length % 4) % 4)
  const decoded = atob(padded.replace(/-/g, '+').replace(/_/g, '/'))
  return Uint8Array.from(decoded, character => character.charCodeAt(0))
}

async function setupNotifications() {
  const button = byId('notify-button')
  const hint = byId('notification-hint')
  if (!('serviceWorker' in navigator) || !('PushManager' in window)) {
    hint.textContent = 'Push notifications are not supported by this browser.'
    return
  }
  if (!state.pushConfig?.enabled || !state.pushConfig.public_key) {
    hint.textContent = 'Server push is not configured yet. See the setup guide.'
    return
  }
  try {
    const registration = await navigator.serviceWorker.register('/sw.js')
    const existing = await registration.pushManager.getSubscription()
    if (existing) {
      await api('/api/push/subscriptions', {
        method: 'POST',
        body: JSON.stringify(existing)
      })
      button.textContent = '✓ Notifications enabled'
      button.disabled = true
      hint.textContent = 'This device is registered for new directional signals.'
      return
    }
    button.disabled = false
    button.addEventListener('click', async () => {
      button.disabled = true
      try {
        const permission = await Notification.requestPermission()
        if (permission !== 'granted') throw new Error('Notification permission was not granted.')
        const subscription = await registration.pushManager.subscribe({
          userVisibleOnly: true,
          applicationServerKey: decodeVapidKey(state.pushConfig.public_key)
        })
        await api('/api/push/subscriptions', {
          method: 'POST',
          body: JSON.stringify(subscription)
        })
        button.textContent = '✓ Notifications enabled'
        hint.textContent = 'This device is registered for new directional signals.'
      } catch (error) {
        console.error('Could not enable push notifications', error)
        hint.textContent = error.message
        button.disabled = false
      }
    })
  } catch (error) {
    console.error('Could not register the notification service worker', error)
    hint.textContent = 'Could not enable notifications: ' + error.message
  }
}

async function start() {
  try {
    state.symbols = await api('/api/symbols')
    const select = byId('symbol-select')
    for (const instrument of state.symbols) {
      const option = document.createElement('option')
      option.value = instrument.symbol
      option.textContent = `${instrument.display_name} (${instrument.symbol})`
      select.append(option)
    }
    const requestedSymbol = new URLSearchParams(location.search).get('symbol')
    if (state.symbols.some(item => item.symbol === requestedSymbol)) select.value = requestedSymbol
    initializeChart()
    await loadChart()
  } catch (error) {
    console.error('Could not initialize dashboard', error)
    setServiceStatus('Dashboard setup error')
  }

  byId('symbol-select').addEventListener('change', loadChart)
  byId('interval-select').addEventListener('change', loadChart)
  byId('refresh-button').addEventListener('click', loadSignals)
  document.querySelectorAll('.filter-button').forEach(button => {
    button.addEventListener('click', () => {
      document.querySelector('.filter-button.active')?.classList.remove('active')
      button.classList.add('active')
      state.filter = button.dataset.filter
      renderSignals()
    })
  })

  try {
    state.pushConfig = await api('/api/push/config')
    await setupNotifications()
  } catch (error) {
    console.error('Could not load push configuration', error)
    byId('notification-hint').textContent = error.message
  }
  await loadSignals()
  window.setInterval(loadSignals, 60_000)
}

window.addEventListener('DOMContentLoaded', start)
