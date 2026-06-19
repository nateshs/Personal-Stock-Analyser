# CLAUDE.md — Personal Stock Analyser

This file gives Claude instant context about the project so no re-explaining is needed.

## What this project is

A **Java Spring Boot** web application that monitors a personal stock watchlist. It runs an **agentic pipeline** (LangGraph4j) hourly (6:30 AM – 12:30 PM PT, weekdays) that:
1. Fetches price + fundamentals + 1-year daily prices from Yahoo Finance (unofficial API, free)
2. Fetches news headlines from Google News RSS (free)
3. Computes quantitative signals in pure Java (MA, RSI, momentum, earnings quality)
4. Scores news sentiment using **FinBERT** (a BERT text classifier — NOT an LLM) or keyword fallback
5. Sends the pre-computed scorecard to **Claude** (LLM) for synthesis + option strategy explanation
6. Persists results and fires **alert rules** (price thresholds, signal changes)

**Key design principle:** Models score. Claude explains. The BUY/SELL/HOLD signal is anchored to the composite quant score (-100→+100) — Claude cannot change it.

## Tech stack

- **Java 21**, Spring Boot 3.3.5, Spring Data JPA, Spring Scheduler
- **LangGraph4j 1.8.19** — agent graph framework
- **Anthropic Claude** via `anthropic-java` 2.35.0 — synthesis only
- **FinBERT** (ProsusAI/finbert) — BERT encoder-only text classifier for news sentiment, runs as a FastAPI Python microservice
- **Yahoo Finance** unofficial API — price, fundamentals, earnings, 1-year history
- **Google News RSS** + ROME library — news headlines
- **H2** (local dev, file-backed) / **PostgreSQL** (prod/Docker)
- Frontend: plain HTML5 + CSS + Vanilla JS, served by Spring Boot

## Project layout

```
src/main/java/com/stockanalyser/
  agent/
    StockAnalysisGraph.java      ← LangGraph4j 4-node pipeline (the core)
    StockAnalysisState.java      ← State schema (all keys must be declared here)
  service/
    YahooFinanceService.java     ← fetchAll() + fetchHistoricalClosingPrices()
    NewsService.java             ← Google News RSS via ROME
    QuantitativeSignalService.java ← MA/RSI/momentum/earnings math, returns QuantSignalsDto
    SentimentService.java        ← calls FinBERT HTTP or keyword fallback
    AnalysisService.java         ← orchestrates agent, persists StockAnalysis entity
    AlertService.java            ← evaluates alert rules after each run
    SchedulerService.java        ← cron: 0 30 6-12 * * MON-FRI, zone=America/Los_Angeles
    StockService.java            ← CRUD + entity→DTO mapping
  controller/
    StockController.java         ← /api/stocks CRUD
    AnalysisController.java      ← /api/analysis (run + read)
    AlertController.java         ← /api/alerts (rules + fired alerts)
  model/                         ← JPA entities: Stock, StockAnalysis, AlertRule, Alert
  repository/                    ← Spring Data JPA repos
  dto/
    QuantSignalsDto.java         ← Serializable (required by LangGraph4j state cloning)
    AnalysisDto.java, StockDto.java
finbert-service/
  app.py                         ← FastAPI endpoint POST /sentiment
  Dockerfile
src/main/resources/
  application.yml                ← H2 local / PostgreSQL prod profile
  static/index.html, css/, js/  ← single-page frontend
```

## LangGraph4j agent node flow

```
fetchStockData → fetchNews → computeSignals → analyzeWithClaude
```

- `StockAnalysisState.SCHEMA` must declare every key that nodes read/write.
- All state values must be **Serializable** (LangGraph4j clones state between nodes via Java serialization).
- `Channels.base((a, b) -> b, () -> null)` = last-write-wins channel for scalar fields.
- `Channels.appender(ArrayList::new)` = append-only for `newsHeadlines` list.

## How to run locally

```bash
# Prerequisites: Java 21+, Maven 3.9+ (SchedulerService uses virtual threads)
export ANTHROPIC_API_KEY=sk-ant-api03-...
mvn spring-boot:run
# App at http://localhost:8080
# H2 console at http://localhost:8080/h2-console (URL: jdbc:h2:file:./data/stockdb, user: sa)
```

FinBERT is **disabled by default** locally — keyword sentiment fallback runs automatically.

## How to run with Docker (all 3 services)

```bash
cp .env.example .env       # add ANTHROPIC_API_KEY
docker-compose up --build  # downloads FinBERT weights ~438MB on first build
# App at http://localhost:8080, FinBERT at http://localhost:5001
```

## Triggering analysis manually

```bash
# Single stock (id=1)
curl -X POST http://localhost:8080/api/analysis/stock/1/run

# All active stocks
curl -X POST http://localhost:8080/api/analysis/run-all
```

## Key configuration (application.yml)

| Property | Default | Notes |
|---|---|---|
| `anthropic.api-key` | env `ANTHROPIC_API_KEY` | Required |
| `anthropic.model` | `claude-sonnet-4-6` | Change to haiku for cheaper calls |
| `finbert.service.url` | `http://localhost:5001` | Override to `http://finbert-service:5001` in Docker |
| `finbert.service.enabled` | `false` | Set `true` when FinBERT service is running |

## Common things to change

- **Add a new quant signal:** Add math to `QuantitativeSignalService.compute()`, add state key to `StockAnalysisState.SCHEMA`, reference it in `StockAnalysisGraph.buildClaudePrompt()`
- **Add a node to the pipeline:** Add to `StockAnalysisGraph.buildGraph()` with `.addNode()` and `.addEdge()`
- **Change Claude model:** Update `anthropic.model` in `application.yml`
- **Add a new alert type:** Add case to `AlertService.fireIfTriggered()` and the select in `index.html`
- **Use real options data:** Fetch Yahoo Finance `/v7/finance/options/{symbol}` in a new node

## Known issues / gotchas

1. **LangGraph4j `Channels.base()`** — the `Reducer<T>` lambda is `(current, next) -> next`. If LangGraph4j upgrades and changes the `Reducer` interface signature, this will break.
2. **Yahoo Finance unofficial API** — may return 429 or change response shape without notice. Both `query1` and `query2` URLs are tried.
3. **FinBERT is not an LLM** — it is a BERT encoder-only text classifier. Cannot generate text. Do not describe it as an LLM in code, docs, or comments.
4. **H2 file path** — `./data/stockdb` is relative to the working directory when running with Maven. The `data/` folder is gitignored.
5. **EPS trend** compares sequential quarters, not YoY. This can be misleading for seasonal businesses.
