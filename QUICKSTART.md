# Personal Stock Analyser – Quick Start

## Requirements
- Java 17+
- Maven 3.9+
- An [Anthropic API key](https://console.anthropic.com/)

## Local run (H2 database, no Docker needed)

```bash
# 1. Set your API key
export ANTHROPIC_API_KEY=sk-ant-...

# 2. Build and run
mvn spring-boot:run

# 3. Open the app
open http://localhost:8080
```

## Docker (with PostgreSQL)

```bash
# 1. Copy and edit the env file
cp .env.example .env
# Edit .env: add ANTHROPIC_API_KEY=sk-ant-...

# 2. Build and start
docker-compose up --build

# 3. Open the app
open http://localhost:8080
```

## AWS deployment

```bash
# Build the image
docker build -t stock-analyser .

# Push to ECR and deploy on ECS / EC2
# Set environment variables: ANTHROPIC_API_KEY, DB_HOST, DB_PASS, etc.
# Expose port 8080 via ALB or security group
```

## How it works

1. Add stocks to your watchlist via the UI
2. The agent runs **every hour from 6:30 AM – 12:30 PM PT** on weekdays
3. Each run:
   - Fetches price, fundamentals, and 4-quarter earnings from **Yahoo Finance**
   - Fetches up to 10 recent headlines from **Google News RSS**
   - Sends all data to **Claude** via a **LangGraph4j** agent graph
   - Claude returns a **BUY / SELL / HOLD** signal + risk level + options strategy
4. Results are stored in the database and shown in the UI
5. **Alerts** fire when signals change or price crosses your thresholds

## API endpoints

| Method | Path | Description |
|--------|------|-------------|
| GET | /api/stocks | List watchlist |
| POST | /api/stocks | Add stock |
| PUT | /api/stocks/{id} | Update stock |
| DELETE | /api/stocks/{id} | Remove stock |
| PATCH | /api/stocks/{id}/toggle | Pause/resume |
| POST | /api/analysis/stock/{id}/run | Run analysis now |
| POST | /api/analysis/run-all | Run all stocks now |
| GET | /api/alerts | Recent alerts |
| POST | /api/alerts/rules | Create alert rule |

## Configuration (application.yml)

| Key | Default | Description |
|-----|---------|-------------|
| `anthropic.api-key` | env `ANTHROPIC_API_KEY` | Your Claude API key |
| `anthropic.model` | `claude-sonnet-4-6` | Claude model to use |
| `server.port` | `8080` | HTTP port |
