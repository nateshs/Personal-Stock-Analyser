/* ── Stock Analyser – Frontend App ───────────────────────────────────── */

const API = '/api';

// ── State ──────────────────────────────────────────────────────────────
let stocks = [];
let currentStockId = null;        // stock currently shown in analysis panel
let scheduleInfo = null;          // { nextRun, nextRunLabel, description, ... }
let nextRunEpoch = null;          // ms timestamp of next scheduled run (for countdown)
const pendingRuns = new Set();    // stockIds the user just triggered (instant "Running" feedback)
let fastPollTimer = null;         // active fast-poll interval while runs are in progress
let minPollUntil = 0;             // keep polling until at least this time (covers trigger→RUNNING gap)

// ── Init ───────────────────────────────────────────────────────────────
document.addEventListener('DOMContentLoaded', () => {
  bindUI();
  loadStocks();
  loadAlertCount();
  loadSchedule();
  // Auto-refresh every 60 s
  setInterval(loadStocks, 60_000);
  // Poll alerts every 30 s
  setInterval(loadAlertCount, 30_000);
  // Refresh schedule every 5 min; tick the countdown every second
  setInterval(loadSchedule, 300_000);
  setInterval(tickCountdown, 1_000);
});

function bindUI() {
  document.getElementById('btnAddStock').addEventListener('click', () => toggleAddForm(true));
  document.getElementById('btnCancelAdd').addEventListener('click', () => toggleAddForm(false));
  document.getElementById('btnSaveStock').addEventListener('click', addStock);
  document.getElementById('btnRunAll').addEventListener('click', runAll);
  document.getElementById('btnClosePanel').addEventListener('click', closePanel);
  document.getElementById('btnManageAlerts').addEventListener('click', openAlertModal);
  document.getElementById('btnCloseAlertModal').addEventListener('click', closeAlertModal);
  document.getElementById('modalOverlay').addEventListener('click', closeAlertModal);
  document.getElementById('btnBell').addEventListener('click', openAlertDrawer);
  document.getElementById('btnCloseDrawer').addEventListener('click', closeAlertDrawer);
  document.getElementById('drawerOverlay').addEventListener('click', closeAlertDrawer);
  document.getElementById('btnMarkRead').addEventListener('click', markAllRead);
  document.getElementById('btnAddRule').addEventListener('click', addAlertRule);
  document.getElementById('alertType').addEventListener('change', onAlertTypeChange);

  // Allow Enter key in add form
  document.getElementById('inputTicker').addEventListener('keydown', e => {
    if (e.key === 'Enter') addStock();
  });
}

// ── API helpers ────────────────────────────────────────────────────────
async function get(path) {
  const r = await fetch(API + path);
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return r.json();
}

async function post(path, body) {
  const r = await fetch(API + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body)
  });
  if (!r.ok) {
    const err = await r.json().catch(() => ({}));
    throw new Error(err.error || `HTTP ${r.status}`);
  }
  return r.json();
}

async function del(path) {
  const r = await fetch(API + path, { method: 'DELETE' });
  return r.ok;
}

async function patch(path) {
  const r = await fetch(API + path, { method: 'PATCH' });
  if (!r.ok) throw new Error(`HTTP ${r.status}`);
  return r.json();
}

// ── Load watchlist ─────────────────────────────────────────────────────
async function loadStocks() {
  try {
    stocks = await get('/stocks');
    renderWatchlist();
    updateStatusBar();
    syncPolling();
  } catch (e) {
    showToast('Failed to load watchlist: ' + e.message, 'error');
  }
}

// Stocks the backend says are RUNNING, or that we just triggered locally
function runningStockIds() {
  const ids = new Set(pendingRuns);
  stocks.forEach(s => { if (s.analysisStatus === 'RUNNING') ids.add(s.id); });
  return ids;
}

// Poll every 3 s while any analysis is in progress; stop once everything settles
function syncPolling() {
  const busy = runningStockIds().size > 0 || Date.now() < minPollUntil;
  if (busy && !fastPollTimer) {
    fastPollTimer = setInterval(loadStocks, 3_000);
  } else if (!busy && fastPollTimer) {
    clearInterval(fastPollTimer);
    fastPollTimer = null;
  }
}

// ── Render table ───────────────────────────────────────────────────────
function renderWatchlist() {
  const tbody = document.getElementById('watchlistBody');
  if (!stocks.length) {
    tbody.innerHTML = '<tr><td colspan="9" class="empty">No stocks yet. Add one above!</td></tr>';
    return;
  }

  tbody.innerHTML = stocks.map(s => {
    const a = s.latestAnalysis;
    const priceStr   = a?.currentPrice    ? '$' + a.currentPrice.toFixed(2) : '—';
    const changeStr  = a?.priceChangePct  ? formatPct(a.priceChangePct) : '—';
    const changeClass = a?.priceChangePct > 0 ? 'price-up' : a?.priceChangePct < 0 ? 'price-down' : 'price-flat';
    const recBadge   = a?.recommendation ? badge(a.recommendation) : '<span class="badge" style="background:#22263a;color:#64748b">—</span>';
    const riskBadge  = a?.riskLevel ? riskBadgeHtml(a.riskLevel) : '—';
    const updatedStr = a?.analyzedAt ? relTime(a.analyzedAt) : 'Never';
    const statusStr  = runStatusHtml(s);

    return `<tr>
      <td class="ticker-cell">${s.ticker}</td>
      <td>${s.companyName || '<span style="color:var(--muted)">—</span>'}</td>
      <td>${priceStr}</td>
      <td class="${changeClass}">${changeStr}</td>
      <td>${recBadge}</td>
      <td>${riskBadge}</td>
      <td style="color:var(--muted);font-size:12px">${updatedStr}</td>
      <td>${statusStr}</td>
      <td>
        <button class="btn btn-icon" title="View Analysis" onclick="viewAnalysis(${s.id}, '${s.ticker}')">🔍</button>
        <button class="btn btn-icon" title="Analyse Now" onclick="runOne(${s.id}, '${s.ticker}')">▶</button>
        <button class="btn btn-icon" title="${s.active ? 'Pause' : 'Resume'} monitoring" onclick="toggleStock(${s.id})">${s.active ? '⏸' : '▶'}</button>
        <button class="btn btn-icon" title="Remove" onclick="deleteStock(${s.id}, '${s.ticker}')">🗑</button>
      </td>
    </tr>`;
  }).join('');
}

// ── Add stock ──────────────────────────────────────────────────────────
function toggleAddForm(show) {
  document.getElementById('addForm').classList.toggle('hidden', !show);
  if (show) document.getElementById('inputTicker').focus();
}

async function addStock() {
  const ticker = document.getElementById('inputTicker').value.trim().toUpperCase();
  const sector = document.getElementById('inputSector').value.trim();
  const notes  = document.getElementById('inputNotes').value.trim();

  if (!ticker) { showToast('Enter a ticker symbol', 'error'); return; }

  try {
    await post('/stocks', { ticker, sector, notes, active: true });
    toggleAddForm(false);
    document.getElementById('inputTicker').value = '';
    document.getElementById('inputSector').value = '';
    document.getElementById('inputNotes').value  = '';
    showToast(`${ticker} added to watchlist`, 'success');
    loadStocks();
  } catch (e) {
    showToast(e.message, 'error');
  }
}

// ── Delete / toggle ────────────────────────────────────────────────────
async function deleteStock(id, ticker) {
  if (!confirm(`Remove ${ticker} from your watchlist?`)) return;
  await del(`/stocks/${id}`);
  showToast(`${ticker} removed`, 'success');
  loadStocks();
}

async function toggleStock(id) {
  try {
    await patch(`/stocks/${id}/toggle`);
    loadStocks();
  } catch (e) {
    showToast('Toggle failed: ' + e.message, 'error');
  }
}

// ── Run analysis ───────────────────────────────────────────────────────
async function runOne(id, ticker) {
  showToast(`⟳ Analysing ${ticker}…`, 'success');
  pendingRuns.add(id);            // instant "Running" pill
  renderWatchlist();
  updateStatusBar();
  syncPolling();
  try {
    const result = await post(`/analysis/stock/${id}/run`, {});
    showToast(`${ticker}: ${result.recommendation}`, 'success');
    if (document.getElementById('analysisPanel').dataset.stockId == id) {
      renderAnalysisPanel(ticker, result);
    }
  } catch (e) {
    showToast(`Analysis failed: ${e.message}`, 'error');
  } finally {
    pendingRuns.delete(id);
    loadStocks();
  }
}

async function runAll() {
  showToast('⟳ Triggering analysis for all active stocks…', 'success');
  // Optimistically mark every active stock as running so the UI reacts instantly
  stocks.forEach(s => { if (s.active) pendingRuns.add(s.id); });
  minPollUntil = Date.now() + 12_000;   // keep polling through the trigger→RUNNING gap
  renderWatchlist();
  updateStatusBar();
  syncPolling();
  try {
    await post('/analysis/run-all', {});
    // After ~6 s the backend has created RUNNING records; let real status drive the pills
    setTimeout(() => { pendingRuns.clear(); loadStocks(); }, 6_000);
  } catch (e) {
    showToast('Error: ' + e.message, 'error');
    pendingRuns.clear();
    minPollUntil = 0;
    loadStocks();
  }
}

// ── View analysis panel ────────────────────────────────────────────────
async function viewAnalysis(stockId, ticker) {
  try {
    const result = await get(`/analysis/stock/${stockId}/latest`);
    currentStockId = stockId;
    renderAnalysisPanel(ticker, result);
    document.getElementById('analysisPanel').dataset.stockId = stockId;
  } catch {
    showToast(`No analysis found for ${ticker}. Run one first.`, 'error');
  }
}

function renderAnalysisPanel(ticker, a) {
  document.getElementById('analysisPanelTitle').textContent = `${ticker} — Analysis`;
  document.getElementById('analysisPanel').classList.remove('hidden');

  const rec = a.recommendation || 'HOLD';

  // Parse earnings JSON
  let earningsRows = '';
  try {
    const q = JSON.parse(a.earningsData || '[]');
    earningsRows = q.map(r => `
      <tr>
        <td>${r.quarter || r.period || '—'}</td>
        <td>$${(r.epsActual ?? '—')}</td>
        <td>$${(r.epsEstimate ?? '—')}</td>
        <td class="${(r.surprisePct ?? 0) >= 0 ? 'beat' : 'miss'}">${r.surprisePct != null ? (r.surprisePct >= 0 ? '+' : '') + (r.surprisePct * 100).toFixed(1) + '%' : '—'}</td>
      </tr>`).join('');
  } catch {}

  // Parse news
  let newsItems = '';
  if (a.newsHeadlines?.length) {
    newsItems = a.newsHeadlines.map(h => {
      const parts = h.split(' | ');
      const title = parts[0] || h;
      const link  = parts[1] || '#';
      return `<li><a href="${link}" target="_blank" rel="noopener">${escHtml(title)}</a></li>`;
    }).join('');
  } else {
    newsItems = '<li style="color:var(--muted)">No headlines available</li>';
  }

  document.getElementById('analysisContent').innerHTML = `
    <!-- Signal banner -->
    <div class="signal-big">
      <div>
        <div class="rec ${signalClass(rec)}">${rec.replace('_', ' ')}</div>
        <div style="color:var(--muted);font-size:12px;margin-top:4px">AI Recommendation</div>
      </div>
      <div style="display:flex;gap:16px;flex-wrap:wrap">
        ${metricCard('Price', a.currentPrice ? '$' + a.currentPrice.toFixed(2) : '—', changeColor(a.priceChangePct))}
        ${metricCard('Change', a.priceChangePct ? formatPct(a.priceChangePct) : '—', changeColor(a.priceChangePct))}
        ${metricCard('Risk', a.riskLevel || '—', riskColor(a.riskLevel))}
        ${metricCard('P/E', a.peRatio ? a.peRatio.toFixed(1) : '—')}
        ${metricCard('EPS (TTM)', a.eps ? '$' + a.eps.toFixed(2) : '—')}
        ${metricCard('Beta', a.beta ? a.beta.toFixed(2) : '—')}
        ${metricCard('52W High', a.weekHigh52 ? '$' + a.weekHigh52.toFixed(2) : '—')}
        ${metricCard('52W Low',  a.weekLow52 ? '$' + a.weekLow52.toFixed(2) : '—')}
        ${metricCard('Margin',   a.profitMargin ? pct(a.profitMargin) : '—')}
        ${metricCard('Rev Growth', a.revenueGrowth ? pct(a.revenueGrowth) : '—')}
        ${metricCard('D/E', a.debtToEquity ? a.debtToEquity.toFixed(1) : '—')}
        ${metricCard('Next Earnings', a.nextEarningsDate || '—')}
      </div>
    </div>

    <!-- How this call was made (quant scorecard) -->
    ${renderQuantSection(a)}

    <!-- Analysis text -->
    <div>
      <div class="section-title">Analysis <span class="section-hint">— Claude explains the scores above</span></div>
      <div class="analysis-text">${escHtml(a.analysisText || 'No analysis available.')}</div>
    </div>

    <!-- Key risks -->
    ${a.keyRisks ? `<div>
      <div class="section-title">⚠ Key Risks <span class="section-hint">— what could invalidate this call</span></div>
      <div class="risk-box">${escHtml(a.keyRisks)}</div>
    </div>` : ''}

    <!-- Option strategies -->
    ${a.optionStrategies ? `<div>
      <div class="section-title">Options Strategy</div>
      <div class="option-box">${escHtml(a.optionStrategies)}</div>
    </div>` : ''}

    <!-- Earnings history -->
    ${earningsRows ? `<div>
      <div class="section-title">Earnings History (Last 4 Quarters)</div>
      <table class="earnings-table">
        <thead><tr><th>Quarter</th><th>EPS Actual</th><th>EPS Estimate</th><th>Surprise</th></tr></thead>
        <tbody>${earningsRows}</tbody>
      </table>
    </div>` : ''}

    <!-- News -->
    <div>
      <div class="section-title">Recent News</div>
      <ul class="news-list">${newsItems}</ul>
    </div>

    <div style="color:var(--muted);font-size:11px">
      Analysed at: ${a.analyzedAt ? new Date(a.analyzedAt).toLocaleString() : '—'}
    </div>
  `;
}

function closePanel() {
  document.getElementById('analysisPanel').classList.add('hidden');
}

// ── Explainability: "How this call was made" ───────────────────────────
const STEP_NAMES = ['Market data', 'News headlines', 'Quant signals', 'AI synthesis'];

function renderQuantSection(a) {
  let q = null;
  try { q = JSON.parse(a.quantSignalsJson || 'null'); } catch {}

  // Pipeline trace — the 4 steps that produced this analysis (all complete here)
  const pipeline = `<div class="pipeline">${
    STEP_NAMES.map((n, i) =>
      `<div class="pipe-step done"><span class="pipe-dot">✓</span><span>${i + 1}. ${n}</span></div>` +
      (i < STEP_NAMES.length - 1 ? '<span class="pipe-arrow">→</span>' : '')
    ).join('')}</div>`;

  if (!q) {
    return `<div class="quant-card">
      <div class="section-title">How this call was made</div>${pipeline}
      <div style="color:var(--muted);font-size:12px;margin-top:10px">Quant scorecard unavailable for this run.</div>
    </div>`;
  }

  const composite = q.compositeScore ?? 0;
  const signal = q.quantSignal || a.recommendation || 'HOLD';

  const breakdown = `<div class="score-breakdown">
    ${scoreRow('Technical',   q.technicalScore,   30, 'trend · RSI · momentum')}
    ${scoreRow('Earnings',    q.earningsScore,    25, 'beat rate · EPS trend')}
    ${scoreRow('Fundamental', q.fundamentalScore, 25, 'growth · margins · P/E')}
    ${scoreRow('Sentiment',   q.sentimentScore,   20, (q.sentimentFromModel ? 'FinBERT' : 'keyword') + ' news')}
  </div>`;

  return `<div class="quant-card">
    <div class="section-title">How this call was made <span class="section-hint">— models score, Claude explains</span></div>
    ${pipeline}
    ${compositeGauge(composite, signal)}
    <div class="quant-subtitle">Score components <span class="section-hint">— each weighted into the composite</span></div>
    ${breakdown}
    <div class="quant-subtitle">Key signals</div>
    ${renderSignalChips(q)}
    ${renderSentiment(q)}
  </div>`;
}

// Diverging composite gauge from -100 (sell) to +100 (buy) with threshold zones
function compositeGauge(score, signal) {
  const pos = Math.max(0, Math.min(100, (score + 100) / 2));
  return `<div class="gauge-wrap">
    <div class="gauge-head">
      <span>Composite signal</span>
      <span class="gauge-score ${signalClass(signal)}">${signed(score)} → ${signal.replace('_', ' ')}</span>
    </div>
    <div class="gauge-bar">
      <div class="gauge-zone z-ssell">S.SELL</div>
      <div class="gauge-zone z-sell">SELL</div>
      <div class="gauge-zone z-hold">HOLD</div>
      <div class="gauge-zone z-buy">BUY</div>
      <div class="gauge-zone z-sbuy">S.BUY</div>
      <div class="gauge-marker" style="left:${pos}%"></div>
    </div>
    <div class="gauge-scale"><span>−100</span><span>0</span><span>+100</span></div>
  </div>`;
}

// One sub-score as a diverging bar centred at 0
function scoreRow(label, score, weight, desc) {
  score = score ?? 0;
  const pos = (score + 100) / 2;         // 0..100
  const left = Math.min(50, pos);
  const width = Math.abs(pos - 50);
  const cls = score > 0 ? 'pos' : score < 0 ? 'neg' : 'zero';
  return `<div class="score-row">
    <div class="score-label">${label}<span class="score-weight">${weight}%</span></div>
    <div class="score-track">
      <div class="score-center"></div>
      <div class="score-fill ${cls}" style="left:${left}%;width:${width}%"></div>
    </div>
    <div class="score-val ${cls}">${signed(score)}</div>
  </div>
  <div class="score-desc">${desc}</div>`;
}

function renderSignalChips(q) {
  const chips = [];
  if (q.goldenCross != null)
    chips.push(chip(q.goldenCross ? 'Golden Cross' : 'Death Cross', 'MA50 vs MA200', q.goldenCross ? 'good' : 'bad'));
  if (q.rsi14 != null) {
    const tone = q.rsi14 < 30 ? 'good' : q.rsi14 > 70 ? 'bad' : 'neutral';
    const lbl  = q.rsi14 < 30 ? 'Oversold' : q.rsi14 > 70 ? 'Overbought' : 'Neutral';
    chips.push(chip('RSI ' + q.rsi14.toFixed(0), lbl, tone));
  }
  if (q.priceVsMa50Pct != null)
    chips.push(chip('Price vs MA50', signedPct(q.priceVsMa50Pct), q.priceVsMa50Pct > 0 ? 'good' : 'bad'));
  if (q.momentum3m != null)
    chips.push(chip('3M Momentum', signedPct(q.momentum3m), q.momentum3m > 0 ? 'good' : 'bad'));
  if (q.momentum6m != null)
    chips.push(chip('6M Momentum', signedPct(q.momentum6m), q.momentum6m > 0 ? 'good' : 'bad'));
  if (q.weekRangePositionPct != null)
    chips.push(chip('52W Range Pos', q.weekRangePositionPct.toFixed(0) + '%', 'neutral'));
  if (q.realizedVolPct != null)
    chips.push(chip('Volatility', q.realizedVolPct.toFixed(0) + '%', q.realizedVolPct > 40 ? 'bad' : 'neutral'));
  if (q.earningsBeatRate != null)
    chips.push(chip('Beat Rate', Math.round(q.earningsBeatRate * 100) + '%', q.earningsBeatRate >= 0.5 ? 'good' : 'bad'));
  if (q.avgEpsSurprisePct != null)
    chips.push(chip('Avg EPS Surprise', signedPct(q.avgEpsSurprisePct), q.avgEpsSurprisePct >= 0 ? 'good' : 'bad'));
  if (q.epsTrending != null)
    chips.push(chip('EPS Trend', q.epsTrending ? 'Growing' : 'Declining', q.epsTrending ? 'good' : 'bad'));
  return `<div class="chip-grid">${chips.join('')}</div>`;
}

function chip(title, sub, tone) {
  return `<div class="sig-chip ${tone}"><div class="chip-title">${escHtml(title)}</div><div class="chip-sub">${escHtml(sub)}</div></div>`;
}

function renderSentiment(q) {
  const pos = q.positiveHeadlines ?? 0, neg = q.negativeHeadlines ?? 0, neu = q.neutralHeadlines ?? 0;
  const total = pos + neg + neu;
  if (!total) return '';
  const src = q.sentimentFromModel ? 'FinBERT classifier' : 'keyword fallback';
  return `<div class="quant-subtitle">News sentiment <span class="section-hint">— ${src}, ${total} headlines</span></div>
    <div class="sent-bar">
      <div class="sent-seg pos" style="width:${pos / total * 100}%"></div>
      <div class="sent-seg neu" style="width:${neu / total * 100}%"></div>
      <div class="sent-seg neg" style="width:${neg / total * 100}%"></div>
    </div>
    <div class="sent-legend"><span class="pos">● ${pos} positive</span><span class="neu">● ${neu} neutral</span><span class="neg">● ${neg} negative</span></div>`;
}

function signalClass(sig) {
  if (!sig) return 'sig-hold';
  if (sig.includes('BUY'))  return 'sig-buy';
  if (sig.includes('SELL')) return 'sig-sell';
  return 'sig-hold';
}
function signed(v)    { return (v >= 0 ? '+' : '') + v; }
function signedPct(v) { return (v >= 0 ? '+' : '') + v.toFixed(1) + '%'; }

// ── UI helpers ─────────────────────────────────────────────────────────
function badge(rec) {
  const cls = !rec ? 'badge-hold'
    : rec.includes('BUY') ? 'badge-buy'
    : rec.includes('SELL') ? 'badge-sell'
    : 'badge-hold';
  return `<span class="badge ${cls}">${(rec || '—').replace('_', ' ')}</span>`;
}

function riskBadgeHtml(risk) {
  const cls = { LOW: 'badge-low', MEDIUM: 'badge-medium', HIGH: 'badge-high' }[risk] || '';
  return `<span class="badge ${cls}">${risk}</span>`;
}

// Status cell: live run state (Running/Failed) takes priority over Active/Paused
function runStatusHtml(s) {
  const running = pendingRuns.has(s.id) || s.analysisStatus === 'RUNNING';
  if (running) {
    const label = s.analysisStepLabel || 'Starting';
    const total = s.analysisTotalSteps || 4;
    const stepTxt = s.analysisStep ? ` ${s.analysisStep}/${total}` : '';
    return `<span class="badge badge-running-live" title="${escHtml(label)}"><span class="spinner"></span> ${escHtml(label)}${stepTxt}</span>`;
  }
  if (s.analysisStatus === 'FAILED') {
    const tip = s.analysisError ? ` title="${escHtml(s.analysisError)}"` : '';
    return `<span class="badge badge-failed"${tip}>⚠ Failed</span>`;
  }
  return s.active
      ? `<span class="badge badge-active">Active</span>`
      : `<span class="badge badge-paused">Paused</span>`;
}

function metricCard(label, value, color) {
  return `<div class="metric-card">
    <div class="label">${label}</div>
    <div class="value" ${color ? `style="color:${color}"` : ''}>${value}</div>
  </div>`;
}

function changeColor(pct) {
  if (!pct) return null;
  return pct > 0 ? 'var(--green)' : pct < 0 ? 'var(--red)' : null;
}

function riskColor(risk) {
  return { LOW: 'var(--green)', MEDIUM: 'var(--yellow)', HIGH: 'var(--red)' }[risk] || null;
}

function formatPct(v) {
  if (v == null) return '—';
  const pct = (v * 100);
  return (pct >= 0 ? '+' : '') + pct.toFixed(2) + '%';
}

function pct(v) {
  if (v == null) return '—';
  return (v * 100).toFixed(1) + '%';
}

function relTime(iso) {
  const diff = (Date.now() - new Date(iso)) / 1000;
  if (diff < 60) return 'just now';
  if (diff < 3600) return Math.floor(diff / 60) + 'm ago';
  if (diff < 86400) return Math.floor(diff / 3600) + 'h ago';
  return Math.floor(diff / 86400) + 'd ago';
}

function escHtml(str) {
  return str.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
}

function showToast(msg, type) {
  const t = document.getElementById('toast');
  t.textContent = msg;
  t.className = `toast ${type}`;
  t.classList.remove('hidden');
  clearTimeout(t._timer);
  t._timer = setTimeout(() => t.classList.add('hidden'), 3500);
}

// ── Schedule + status bar ──────────────────────────────────────────────
async function loadSchedule() {
  try {
    scheduleInfo = await get('/analysis/schedule');
    nextRunEpoch = scheduleInfo.nextRun ? new Date(scheduleInfo.nextRun).getTime() : null;
    document.getElementById('nextRunValue').textContent = scheduleInfo.nextRunLabel || '—';
    document.getElementById('nextRunSub').textContent   = scheduleInfo.description || '';
    tickCountdown();
  } catch {
    document.getElementById('nextRunSub').textContent = 'Schedule unavailable';
  }
}

// Live "in 1h 12m" countdown to the next scheduled run, updated every second
function tickCountdown() {
  if (!nextRunEpoch) return;
  const el = document.getElementById('nextRunValue');
  const label = scheduleInfo?.nextRunLabel || '';
  const secs = Math.round((nextRunEpoch - Date.now()) / 1000);
  if (secs <= 0) {
    el.textContent = label + ' · due now';
    return;
  }
  el.textContent = `${label} · in ${fmtDuration(secs)}`;
}

function fmtDuration(totalSecs) {
  const h = Math.floor(totalSecs / 3600);
  const m = Math.floor((totalSecs % 3600) / 60);
  const s = totalSecs % 60;
  if (h > 0) return `${h}h ${m}m`;
  if (m > 0) return `${m}m ${s}s`;
  return `${s}s`;
}

// Refresh the four dashboard tiles from the current stocks list
function updateStatusBar() {
  // Activity tile
  const running = runningStockIds();
  const activityValue = document.getElementById('activityValue');
  const activitySub   = document.getElementById('activitySub');
  if (running.size > 0) {
    const runners = stocks.filter(s => running.has(s.id));
    activityValue.innerHTML = `<span class="spinner"></span> Running ${running.size}`;
    // Show the live step of each running stock, e.g. "AAPL · Computing quant signals 3/4"
    activitySub.textContent = runners.map(s => {
      const lbl = s.analysisStepLabel ? ` · ${s.analysisStepLabel}${s.analysisStep ? ' ' + s.analysisStep + '/' + (s.analysisTotalSteps||4) : ''}` : '';
      return s.ticker + lbl;
    }).join('  |  ');
  } else {
    const failed = stocks.filter(s => s.analysisStatus === 'FAILED').map(s => s.ticker);
    activityValue.textContent = failed.length ? `${failed.length} failed` : 'Idle';
    activitySub.textContent   = failed.length ? failed.join(', ') : 'No runs in progress';
  }

  // Signals tile (counts from latest completed analyses)
  let buy = 0, hold = 0, sell = 0, analysed = 0;
  stocks.forEach(s => {
    const rec = s.latestAnalysis?.recommendation;
    if (!rec) return;
    analysed++;
    if (rec === 'BUY') buy++;
    else if (rec === 'SELL') sell++;
    else hold++;
  });
  document.getElementById('signalCounts').innerHTML =
    `<span class="badge badge-buy">${buy} BUY</span>` +
    `<span class="badge badge-hold">${hold} HOLD</span>` +
    `<span class="badge badge-sell">${sell} SELL</span>`;
  document.getElementById('signalsSub').textContent =
    analysed ? `${analysed} of ${stocks.length} analysed` : 'No completed analyses yet';

  // Last updated tile (most recent run across all stocks, any status)
  const times = stocks.map(s => s.analysisRunAt).filter(Boolean).map(t => new Date(t).getTime());
  const lastEl = document.getElementById('lastRunValue');
  const lastSub = document.getElementById('lastRunSub');
  if (times.length) {
    const latest = Math.max(...times);
    lastEl.textContent  = relTime(new Date(latest).toISOString());
    lastSub.textContent = new Date(latest).toLocaleString();
  } else {
    lastEl.textContent  = 'Never';
    lastSub.textContent = 'Run an analysis to populate';
  }
}

// ── Alert Drawer ───────────────────────────────────────────────────────
async function loadAlertCount() {
  try {
    const data = await get('/alerts/unread-count');
    const count = data.count || 0;
    const badge = document.getElementById('alertBadge');
    badge.textContent = count > 99 ? '99+' : count;
    badge.classList.toggle('hidden', count === 0);
  } catch {}
}

async function openAlertDrawer() {
  document.getElementById('alertDrawer').classList.remove('hidden');
  document.getElementById('drawerOverlay').classList.remove('hidden');
  await loadAlertDrawer();
}

function closeAlertDrawer() {
  document.getElementById('alertDrawer').classList.add('hidden');
  document.getElementById('drawerOverlay').classList.add('hidden');
}

async function loadAlertDrawer() {
  try {
    const alerts = await get('/alerts');
    const list = document.getElementById('alertList');
    if (!alerts.length) {
      list.innerHTML = '<div class="empty">No alerts yet</div>';
      return;
    }
    list.innerHTML = alerts.map(a => {
      const isBuy  = a.message?.includes('→ BUY');
      const isSell = a.message?.includes('→ SELL');
      const cls = a.status === 'UNREAD'
          ? (isBuy ? 'unread buy-alert' : isSell ? 'unread sell-alert' : 'unread')
          : '';
      return `<div class="alert-item ${cls}">
        <div class="alert-msg">${escHtml(a.message || '')}</div>
        <div class="alert-time">${a.firedAt ? relTime(a.firedAt) : ''}</div>
      </div>`;
    }).join('');
  } catch (e) {
    showToast('Could not load alerts', 'error');
  }
}

async function markAllRead() {
  try {
    await post('/alerts/mark-read', {});
    await loadAlertCount();
    await loadAlertDrawer();
  } catch {}
}

// ── Alert Rules Modal ──────────────────────────────────────────────────
async function openAlertModal() {
  if (!currentStockId) { showToast('Open a stock analysis first', 'error'); return; }
  document.getElementById('alertModal').classList.remove('hidden');
  document.getElementById('modalOverlay').classList.remove('hidden');
  const ticker = document.getElementById('analysisPanelTitle').textContent.split(' ')[0];
  document.getElementById('alertModalTitle').textContent = `🔔 Alert Rules – ${ticker}`;
  await loadAlertRules();
}

function closeAlertModal() {
  document.getElementById('alertModal').classList.add('hidden');
  document.getElementById('modalOverlay').classList.add('hidden');
}

function onAlertTypeChange() {
  const type = document.getElementById('alertType').value;
  const showThreshold = ['PRICE_ABOVE', 'PRICE_BELOW', 'PRICE_CHANGE_PCT'].includes(type);
  const showTarget = type === 'RECOMMENDATION_CHANGE';
  document.getElementById('alertThreshold').style.display = showThreshold ? 'block' : 'none';
  document.getElementById('alertTarget').style.display     = showTarget   ? 'block' : 'none';
}

async function loadAlertRules() {
  try {
    const rules = await get(`/alerts/rules/stock/${currentStockId}`);
    const container = document.getElementById('alertRulesList');
    if (!rules.length) {
      container.innerHTML = '<div class="empty" style="padding:12px">No rules yet</div>';
      return;
    }
    container.innerHTML = rules.map(r => {
      let desc = r.type.replace(/_/g, ' ');
      if (r.threshold)           desc += ` $${r.threshold}`;
      if (r.targetRecommendation) desc += ` → ${r.targetRecommendation}`;
      return `<div class="rule-item">
        <span>${escHtml(desc)}</span>
        <button class="btn btn-icon" onclick="deleteRule(${r.id})" title="Delete">🗑</button>
      </div>`;
    }).join('');
  } catch {}
}

async function addAlertRule() {
  const type      = document.getElementById('alertType').value;
  const threshold = document.getElementById('alertThreshold').value;
  const target    = document.getElementById('alertTarget').value;

  if (['PRICE_ABOVE','PRICE_BELOW','PRICE_CHANGE_PCT'].includes(type) && !threshold) {
    showToast('Enter a threshold value', 'error'); return;
  }

  try {
    await post('/alerts/rules', {
      stockId: currentStockId,
      type,
      threshold: threshold ? parseFloat(threshold) : null,
      targetRecommendation: target || null
    });
    showToast('Alert rule added', 'success');
    await loadAlertRules();
  } catch (e) {
    showToast('Error: ' + e.message, 'error');
  }
}

async function deleteRule(id) {
  await del(`/alerts/rules/${id}`);
  await loadAlertRules();
}
