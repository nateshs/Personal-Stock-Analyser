# Personal Stock Analyser

An **agentic**, AI-assisted stock monitoring system that combines deterministic quantitative models with a Large Language Model for synthesis and explanation.

> **Design principle:** Models score. Claude explains. Every BUY/SELL/HOLD signal is derived from quantitative math — the LLM cannot override it.

---

## Table of Contents

1. [Architecture](#architecture)
2. [Why Hybrid ML + LLM?](#why-hybrid-ml--llm)
3. [Quantitative Signals Explained](#quantitative-signals-explained)
4. [Tech Stack](#tech-stack)
5. [Quick Start — Local](#quick-start--local)
6. [Quick Start — Docker (with FinBERT)](#quick-start--docker-with-finbert)
7. [AWS Deployment](#aws-deployment)
8. [API Reference](#api-reference)
9. [Alert Rules](#alert-rules)
10. [Configuration Reference](#configuration-reference)
11. [Project Structure](#project-structure)
12. [Extending the System](#extending-the-system)
13. [Known Limitations](#known-limitations)

---

## Architecture

```
┌─────────────────────────────────────────────────────────────────────┐
│                         Browser UI (HTML5/CSS/JS)                    │
│  Watchlist CRUD │ Analysis Dashboard │ Alert Center │ Quant Scorecard │
└───────────────────────────────┬────────────────────────────────────┘
                                │ REST  /api/*
┌───────────────────────────────▼────────────────────────────────────┐
│                    Spring Boot 3 Application                        │
│                                                                     │
│  StockController   AnalysisController   AlertController            │
│         │                  │                   │                    │
│  StockService    AnalysisService         AlertService              │
│                       │                                            │
│              ┌────────▼──────────────────────┐                    │
│              │    LangGraph4j Agent Graph     │                    │
│              │                               │                    │
│              │  Node 1: fetchStockData ──────┼──► Yahoo Finance   │
│              │      │                        │    (price, P/E,    │
│              │  Node 2: fetchNews ───────────┼──► Google News RSS │
│              │      │                        │    (10 headlines)  │
│              │  Node 3: computeSignals ──────┼──► QuantService    │
│              │      │                        │    + FinBERT HTTP  │
│              │  Node 4: analyzeWithClaude ───┼──► Anthropic API   │
│              │                               │    (synthesis only)│
│              └───────────────────────────────┘                    │
│                                                                     │
│  SchedulerService  (cron: 6:30–12:30 PT, hourly, MON–FRI)        │
│  H2 (local) / PostgreSQL (prod)                                    │
└─────────────────────────────────────────────────────────────────────┘
                           │ HTTP POST /sentiment
┌──────────────────────────▼────────────────────────────────────────┐
│            FinBERT Microservice (Python / FastAPI)                 │
│            ProsusAI/finbert — financial sentiment model            │
│            Input: news headlines  Output: pos/neg/neu + score     │
└────────────────────────────────────────────────────────────────────┘
```

### LangGraph4j node flow

```
START
  │
  ▼
fetchStockData   ← Yahoo Finance: current price, fundamentals, 4Q earnings,
  │                               1-year daily closing prices
  ▼
fetchNews        ← Google News RSS: up to 10 recent headlines
  │
  ▼
computeSignals   ← QuantitativeSignalService (pure Java math):
  │                 MA50/200, RSI(14), momentum 1/3/6M, realized vol,
  │                 earnings beat rate, EPS trend, fundamental score
  │               + SentimentService → FinBERT microservice (or keyword fallback)
  │               → outputs QuantSignalsDto with composite score -100→+100
  ▼
analyzeWithClaude ← Anthropic Claude:
  │                  Receives pre-computed scorecard (not raw numbers)
  │                  Produces: narrative analysis, option strategies, key risks
  │                  CANNOT change the recommendation — that's anchored to score
  ▼
END
```

---

## Why Hybrid ML + LLM?

### The problem with pure LLM for stocks

| Task | LLM quality | Why |
|---|---|---|
| Predict price direction | ❌ Poor | No statistical edge; hallucinates confidence |
| Assess moving averages | ❌ Wrong tool | Should be math |
| RSI / momentum signals | ❌ Wrong tool | Deterministic calculation |
| Earnings beat rate | ❌ Wrong tool | Simple arithmetic |
| Options pricing / IV | ❌ Wrong tool | Black-Scholes is math |
| Explain what signals mean | ✅ Excellent | Natural language synthesis |
| Summarize news sentiment | ✅ Good | Language understanding |
| Generate option strategy narrative | ✅ Good | Creative reasoning over inputs |

### The problem with pure traditional ML

| Task | Traditional ML quality | Why |
|---|---|---|
| Technical indicator calculation | ✅ Exact | Pure math |
| Backtestable signals | ✅ Yes | Reproducible |
| News text understanding | ❌ Limited | Needs large language model |
| Human-readable explanation | ❌ Not its job | Needs generation |
| Contextual reasoning (earnings + macro) | ❌ Weak | Narrow models |

### This system's approach

```
Quant models compute  →  LLM explains
(reproducible, fast)     (contextual, readable)
```

- The **composite score** (-100 to +100) is derived entirely from math.
- The **BUY/SELL/HOLD** label is a direct function of the score — Claude sees it as a fact.
- Claude's job: *"Here are the scores and here is why they matter for this specific stock right now."*
- Claude adds: option strategy ideas, risk narrative, news context — things that need language reasoning.

---

## Quantitative Signals Explained

### Technical Score (30% of composite)

| Signal | Calculation | Weight |
|---|---|---|
| MA trend | MA50 > MA200 (golden cross) = +1.0; death cross = -1.0 | 30% |
| Price vs MA50 | (price − MA50) / MA50, clamped ±1 at ±10% | 20% |
| RSI(14) | (RSI − 50) / 30, clamped ±1 at RSI 20/80 | 20% |
| 3M momentum | Return / 0.15, clamped ±1 at ±15% | 15% |
| 6M momentum | Return / 0.25, clamped ±1 at ±25% | 15% |

**RSI interpretation:**
- < 30: Oversold (mean-reversion opportunity, scored positive)
- 30–70: Normal range
- > 70: Overbought (momentum risk, scored slightly negative)

**Golden/Death Cross:** When the 50-day MA crosses above the 200-day MA (golden cross), it signals a medium-term uptrend. The reverse (death cross) signals a downtrend. This is one of the most widely-followed technical signals.

### Earnings Score (25% of composite)

| Signal | Calculation | Weight |
|---|---|---|
| Beat rate | (beats/4 − 0.5) × 4, clamped ±1 | 50% |
| Avg EPS surprise | surprise% / 10, clamped ±1 at ±10% | 30% |
| EPS trend | +0.5 if growing 2 of last 3 quarters; −0.5 if not | 20% |

A company beating estimates 4/4 quarters with growing EPS is about as reliable a signal as fundamentals provide.

### Fundamental Score (25% of composite)

| Signal | Calculation | Weight |
|---|---|---|
| Profit margin | margin / 0.20, clamped ±1 at ±20% | 35% |
| Revenue growth | growth / 0.15, clamped ±1 at ±15% | 40% |
| P/E valuation | (30 − PE) / 20, clamped ±1 (cheap < 30, expensive > 30) | 25% |

### Sentiment Score (20% of composite)

**What FinBERT is — and is not:**

FinBERT is **not an LLM**. It is a **BERT-based text classifier** — an encoder-only Transformer (~110M parameters) fine-tuned on ~10,000 labelled financial news articles. It reads text and outputs a label + confidence score. It cannot generate text, cannot reason, and cannot explain its output.

```
Transformer model families
├── Encoder-only  (BERT family) ← FinBERT lives here
│   Purpose: understand and classify text
│   Can do:  sentiment, named-entity recognition, classification
│   Cannot:  generate new text
│
└── Decoder-only  (GPT/Claude family) ← LLMs live here
    Purpose: generate text token by token
    Can do:  writing, reasoning, explanation, code
    Cannot:  be as fast/cheap as a classifier for simple labelling
```

For the single task of "is this headline positive, negative, or neutral?" FinBERT is the right tool: it runs in ~200ms on CPU, costs nothing per call, and is deterministic (same input → same output every time). An LLM could do the same classification but would be 10–50× slower and cost money on every run.

**With FinBERT (default in Docker):**
Each headline is scored independently. Output labels: `positive`, `negative`, `neutral` with a confidence 0–1. The composite sentiment score = average of normalized scores (`+conf` for positive, `−conf` for negative, `0` for neutral) × 100.

**Keyword fallback (default local dev — no Docker required):**
Counts financial-domain positive words (beat, surge, upgrade, profit…) vs negative words (miss, decline, layoff, fraud…) per headline. Score = (pos − neg) / total × 100. Less accurate but zero dependencies.

### Composite Score and Signal Labels

```
Score range   Signal
──────────────────────
+50 to +100   STRONG_BUY
+20 to +49    BUY
-20 to +19    HOLD
-50 to -19    SELL
-100 to -49   STRONG_SELL
```

### Risk Level

Derived from realized volatility and beta — not from Claude:
- **LOW**: annualized vol < 20% AND beta < 1.0
- **MEDIUM**: vol 20–40% OR beta 1.0–1.5
- **HIGH**: vol > 40% OR beta > 1.5

---

## Tech Stack

| Layer | Technology |
|---|---|
| Backend | Java 21, Spring Boot 3.3, Spring Data JPA, Spring Scheduler |
| Agent framework | LangGraph4j 1.8.19 |
| LLM (synthesis + explanation) | Anthropic Claude Sonnet 4.6 (via `anthropic-java` 2.35.0) |
| Text classifier (sentiment) | ProsusAI/FinBERT — BERT encoder-only, **not an LLM** (via FastAPI microservice) |
| Stock data | Yahoo Finance unofficial API (free, no key) |
| News data | Google News RSS (free, no key) |
| RSS parsing | ROME 2.1.0 |
| Database (local) | H2 file-backed |
| Database (prod) | PostgreSQL 16 |
| Frontend | HTML5, CSS3, Vanilla JS (no framework) |
| Build | Maven 3.9 |
| Containerization | Docker, Docker Compose |
| Cloud target | AWS ECS / EC2 |

---

## Quick Start — Local

**Prerequisites:** Java 21+, Maven 3.9+, Anthropic API key

```bash
# 1. Clone the repo
cd Personal-Stock-Analyser

# 2. Set your API key
export ANTHROPIC_API_KEY=sk-ant-api03-...

# 3. Run (H2 database, keyword sentiment fallback — no Docker needed)
mvn spring-boot:run

# 4. Open the app
open http://localhost:8080

# H2 console (inspect database)
open http://localhost:8080/h2-console
# JDBC URL: jdbc:h2:file:./data/stockdb   User: sa   Password: (empty)
```

The scheduler won't fire during off-hours. To trigger analysis immediately:
```bash
curl -X POST http://localhost:8080/api/analysis/run-all
```

---

## Quick Start — Docker (with FinBERT)

```bash
# 1. Create .env file
cp .env.example .env
# Edit .env — add your ANTHROPIC_API_KEY

# 2. Build and start all services
# Note: first build downloads FinBERT weights (~438 MB) — takes a few minutes
docker-compose up --build

# 3. Open the app
open http://localhost:8080

# Check FinBERT health
curl http://localhost:5001/health

# Test FinBERT directly
curl -X POST http://localhost:5001/sentiment \
  -H "Content-Type: application/json" \
  -d '{"texts": ["Apple beats earnings expectations", "Microsoft announces layoffs"]}'
```

**Service startup order:** PostgreSQL → FinBERT (model load ~30s) → Spring Boot app

---

## AWS Deployment

### Option A: EC2 (simplest)

```bash
# On EC2 instance (t3.medium or larger — FinBERT needs ~2GB RAM)
sudo yum install docker git -y
sudo systemctl start docker
sudo usermod -aG docker ec2-user

git clone <your-repo>
cd Personal-Stock-Analyser

cat > .env << EOF
ANTHROPIC_API_KEY=sk-ant-...
DB_PASS=<strong-password>
EOF

docker-compose up -d --build
```

Open port 8080 in your security group. Use an ALB + HTTPS for production.

### Option B: ECS Fargate

1. Push images to ECR:
```bash
aws ecr create-repository --repository-name stock-analyser
aws ecr create-repository --repository-name finbert-service

docker build -t stock-analyser .
docker build -t finbert-service ./finbert-service

# Tag and push (replace ACCOUNT_ID and REGION)
docker tag stock-analyser:latest $ACCOUNT_ID.dkr.ecr.$REGION.amazonaws.com/stock-analyser:latest
docker push $ACCOUNT_ID.dkr.ecr.$REGION.amazonaws.com/stock-analyser:latest
```

2. Create ECS task definition with both containers and environment variables.
3. Use RDS PostgreSQL for the database in production.
4. Store `ANTHROPIC_API_KEY` in AWS Secrets Manager and inject via ECS task IAM role.

**Recommended instance size:** t3.medium (2 vCPU, 4 GB) minimum for FinBERT.  
FinBERT on CPU takes ~200ms per batch of 10 headlines — acceptable for hourly runs.

---

## API Reference

### Stocks (Watchlist CRUD)

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/stocks` | List all stocks with latest analysis summary |
| `GET` | `/api/stocks/active` | List only active (monitored) stocks |
| `GET` | `/api/stocks/{id}` | Get one stock |
| `POST` | `/api/stocks` | Add stock to watchlist |
| `PUT` | `/api/stocks/{id}` | Update metadata (notes, sector) |
| `DELETE` | `/api/stocks/{id}` | Remove stock |
| `PATCH` | `/api/stocks/{id}/toggle` | Pause / resume monitoring |

**POST /api/stocks body:**
```json
{
  "ticker": "AAPL",
  "sector": "Technology",
  "notes": "Core holding"
}
```

### Analysis

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/analysis` | 50 most recent analyses (all stocks) |
| `GET` | `/api/analysis/stock/{id}` | All analyses for one stock |
| `GET` | `/api/analysis/stock/{id}/latest` | Most recent completed analysis |
| `POST` | `/api/analysis/stock/{id}/run` | Trigger analysis now (synchronous) |
| `POST` | `/api/analysis/run-all` | Trigger all active stocks (async) |
| `GET` | `/api/analysis/schedule` | Next scheduled run, cadence, and countdown (drives the dashboard status bar) |

**Live run status:** `GET /api/stocks` includes `analysisStatus` (RUNNING / COMPLETED / FAILED) and, while a run is in flight, the live pipeline step (`analysisStep`, `analysisStepLabel`, `analysisTotalSteps`) so the UI can show "Step 3/4 · Computing quant signals".

**Analysis response includes:**
```json
{
  "ticker": "AAPL",
  "recommendation": "BUY",
  "riskLevel": "MEDIUM",
  "analysisText": "...",
  "optionStrategies": "...",
  "keyRisks": "...",
  "quantSignalsJson": "{\"compositeScore\": 38, \"technicalScore\": 45, ...}",
  "currentPrice": 195.20,
  "peRatio": 28.5,
  ...
}
```

### Alerts

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/alerts` | Last 100 fired alerts |
| `GET` | `/api/alerts/unread` | Unread alerts only |
| `GET` | `/api/alerts/unread-count` | `{"count": 3}` |
| `POST` | `/api/alerts/mark-read` | Mark all as read |
| `GET` | `/api/alerts/rules/stock/{id}` | Alert rules for a stock |
| `POST` | `/api/alerts/rules` | Create alert rule |
| `DELETE` | `/api/alerts/rules/{id}` | Delete rule |

**POST /api/alerts/rules body examples:**
```json
// Fire when signal changes to BUY
{"stockId": 1, "type": "RECOMMENDATION_CHANGE", "targetRecommendation": "BUY"}

// Fire when price crosses above $200
{"stockId": 1, "type": "PRICE_ABOVE", "threshold": 200.0}

// Fire when price drops below $150
{"stockId": 1, "type": "PRICE_BELOW", "threshold": 150.0}

// Fire when daily move exceeds 3%
{"stockId": 1, "type": "PRICE_CHANGE_PCT", "threshold": 3.0}
```

---

## Alert Rules

Four rule types are supported:

| Type | Fires when |
|---|---|
| `RECOMMENDATION_CHANGE` | The AI signal changes (e.g. HOLD → BUY). Optionally filter by target signal. |
| `PRICE_ABOVE` | Price crosses above a threshold for the first time (not on every run). |
| `PRICE_BELOW` | Price drops below a threshold for the first time. |
| `PRICE_CHANGE_PCT` | The daily percentage move (up or down) exceeds the threshold. |

Alerts are evaluated after every analysis run, including manual triggers.

---

## Configuration Reference

| Property | Default | Description |
|---|---|---|
| `anthropic.api-key` | `$ANTHROPIC_API_KEY` | Anthropic API key |
| `anthropic.model` | `claude-sonnet-4-6` | Claude model. Use `claude-haiku-4-5-20251001` for cheaper/faster calls |
| `finbert.service.url` | `http://localhost:5001` | FinBERT microservice URL |
| `finbert.service.enabled` | `false` | Enable FinBERT (true in Docker, false for local dev) |
| `yahoo.min-request-interval-ms` | `1000` | Lower bound of the randomized gap between Yahoo requests |
| `yahoo.max-request-interval-ms` | `3000` | Upper bound of the randomized gap (jitter avoids a predictable cadence → fewer 429s) |
| `yahoo.max-fetch-retries` | `8` | On a 429, back off exponentially (5s→10s→…→60s cap) and retry up to this many times before giving up |
| `server.port` | `8080` | HTTP port |
| `spring.datasource.url` | H2 file | Database URL |

**Scheduler timing** (hardcoded in `SchedulerService.java`):
```
Cron: 0 30 6-12 * * MON-FRI
Zone: America/Los_Angeles
Fires: 6:30, 7:30, 8:30, 9:30, 10:30, 11:30, 12:30 PT
```

**Claude model cost guide:**
- `claude-sonnet-4-6`: Best quality, ~$0.015 per analysis (recommended)
- `claude-haiku-4-5-20251001`: 10× cheaper, slightly less nuanced options analysis
- With 10 stocks × 7 runs/day = 70 analyses/day ≈ $1.05/day with Sonnet

---

## Project Structure

```
Personal-Stock-Analyser/
├── src/main/java/com/stockanalyser/
│   ├── StockAnalyserApplication.java       # Main class + @EnableScheduling
│   ├── agent/
│   │   ├── StockAnalysisGraph.java         # LangGraph4j 4-node pipeline
│   │   └── StockAnalysisState.java         # Shared state schema
│   ├── config/
│   │   └── AppConfig.java                  # RestTemplate, ObjectMapper beans
│   ├── controller/
│   │   ├── AlertController.java            # Alert CRUD + rule management
│   │   ├── AnalysisController.java         # Trigger + read analyses
│   │   └── StockController.java            # Watchlist CRUD
│   ├── dto/
│   │   ├── AnalysisDto.java                # Analysis API response
│   │   ├── QuantSignalsDto.java            # All quant signals + scores
│   │   └── StockDto.java                   # Stock API request/response
│   ├── model/
│   │   ├── Alert.java                      # Fired alert entity
│   │   ├── AlertRule.java                  # Alert rule entity
│   │   ├── Stock.java                      # Watchlist entity
│   │   └── StockAnalysis.java             # Analysis result entity
│   ├── repository/                         # Spring Data JPA repos
│   └── service/
│       ├── AlertService.java               # Rule evaluation + alert persistence
│       ├── AnalysisProgressService.java    # In-memory live pipeline progress (per-ticker step)
│       ├── AnalysisService.java            # Orchestrates agent, persists result
│       ├── NewsService.java                # Google News RSS parser (ROME)
│       ├── QuantitativeSignalService.java  # MA, RSI, momentum, earnings math
│       ├── SchedulerService.java           # Cron trigger (6:30–12:30 PT)
│       ├── SentimentService.java           # FinBERT caller + keyword fallback
│       ├── StockService.java               # Watchlist CRUD + mapping
│       └── YahooFinanceService.java        # Price, fundamentals, history
├── src/main/resources/
│   ├── application.yml
│   └── static/
│       ├── index.html
│       ├── css/style.css
│       └── js/app.js
├── finbert-service/
│   ├── app.py                              # FastAPI sentiment endpoint
│   ├── requirements.txt
│   └── Dockerfile
├── Dockerfile                              # Spring Boot image
├── docker-compose.yml                      # All 3 services
└── .env.example
```

---

## Extending the System

### Add a new data source

1. Create a service in `com.stockanalyser.service` that fetches data and returns a `Map<String, Object>`.
2. Add the relevant keys to `StockAnalysisState.SCHEMA` (use `Channels.base((a,b)->b)` — the reducer-only overload; do **not** pass a `() -> null` default supplier, as LangGraph4j builds the initial state via `Collectors.toMap`, which throws an NPE on null default values).
3. Add a new node to `StockAnalysisGraph.buildGraph()` and wire it with `addEdge`.
4. Reference the new state keys in `buildClaudePrompt()`.

### Use a different sentiment model

Replace `finbert-service/app.py`. The Java `SentimentService` expects:
```json
{
  "composite_score": -45,
  "positive_count": 2,
  "negative_count": 7,
  "neutral_count": 1
}
```
Any model that produces this JSON shape will work.

### Swap the LLM

Change `anthropic.model` in `application.yml` to any Claude model string. To use a different provider entirely (OpenAI, etc.), replace the Anthropic SDK calls in `StockAnalysisGraph.analyzeWithClaudeNode()` — the surrounding pipeline and prompt remain the same.

### Add options data (IV, put/call ratio)

Yahoo Finance options endpoint:
```
GET https://query1.finance.yahoo.com/v7/finance/options/{symbol}
```
Returns the full options chain. Add an `fetchOptionsData` node between `fetchNews` and `computeSignals` to populate IV rank, put/call ratio, and max-pain strike into state.

### Add backtesting

`QuantitativeSignalService.compute()` is a pure function (no I/O, no state). You can replay historical data through it and measure hypothetical returns:

```java
// Feed historical closes up to day T, get signal for day T
// Record actual return from T to T+5
// Repeat across 2 years of data
// Measure: hit rate, avg return, Sharpe ratio
```

---

## Known Limitations

**Yahoo Finance unofficial API:**
The Yahoo Finance API used here is unofficial, requires a session **cookie + crumb** handshake (performed and cached automatically), and rate-limits aggressively. The client mitigates this with: a randomized 1–3s gap between requests (serialized across threads), and exponential backoff with retry on a 429 (it waits the limit out rather than failing). If all retries are exhausted, the run is marked **FAILED** with a clear message rather than persisting an empty analysis. The endpoints may still change shape without notice. Paid alternatives: Polygon.io ($29/mo), Alpha Vantage (free tier), Tiingo.

**FinBERT on CPU:**
FinBERT takes ~200ms per batch on CPU. With 10 stocks and 10 headlines each, that's ~2 seconds per scheduled run. On a t3.medium this is acceptable. If you have a GPU-equipped instance, set `device=0` in `finbert-service/app.py` for 10× speedup.

**The LLM is still the weakest link for precision:**
Claude's option strategy suggestions (strikes, expiry) are educated estimates, not Black-Scholes outputs. Always verify with actual IV and options chain data before trading.

**Quant signals are not a trading system:**
The composite score is a signal summary, not alpha. It captures widely-known factors (momentum, quality, value) that are broadly priced in by the market. Treat it as a structured checklist, not a guaranteed edge.

**No portfolio management:**
The system analyses stocks in isolation. Correlation, position sizing, and portfolio-level risk are not modelled.
