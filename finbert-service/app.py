"""
FinBERT Sentiment Microservice
Runs ProsusAI/finbert to score financial news headlines.

Model: ProsusAI/finbert (fine-tuned BERT on financial text)
Output labels: positive / negative / neutral

Usage:
  POST /sentiment   {"texts": ["Apple beats Q3 earnings", ...]}
  GET  /health
"""

import os
import logging
from typing import List
from contextlib import asynccontextmanager

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel

logging.basicConfig(level=logging.INFO)
logger = logging.getLogger(__name__)

# Global pipeline — loaded once at startup
nlp = None


@asynccontextmanager
async def lifespan(app: FastAPI):
    """Load FinBERT model at startup."""
    global nlp
    logger.info("Loading ProsusAI/finbert model…")
    from transformers import pipeline
    nlp = pipeline(
        "text-classification",
        model="ProsusAI/finbert",
        tokenizer="ProsusAI/finbert",
        max_length=512,
        truncation=True,
        device=-1,          # CPU; change to 0 for GPU
    )
    logger.info("FinBERT model loaded ✓")
    yield
    # cleanup (none needed)


app = FastAPI(title="FinBERT Sentiment Service", lifespan=lifespan)


# ── Request / Response models ────────────────────────────────────────────────

class SentimentRequest(BaseModel):
    texts: List[str]


class SentimentItem(BaseModel):
    text: str
    label: str          # positive | negative | neutral
    score: float        # confidence 0–1
    normalized: float   # -1 (neg) to +1 (pos)


class SentimentResponse(BaseModel):
    results: List[SentimentItem]
    composite_score: int    # weighted average -100 → +100
    positive_count: int
    negative_count: int
    neutral_count:  int


# ── Endpoints ────────────────────────────────────────────────────────────────

@app.get("/health")
def health():
    return {"status": "ok", "model_loaded": nlp is not None}


@app.post("/sentiment", response_model=SentimentResponse)
def get_sentiment(req: SentimentRequest):
    if not req.texts:
        raise HTTPException(status_code=400, detail="texts list is empty")

    if nlp is None:
        raise HTTPException(status_code=503, detail="Model not loaded yet")

    # Batch inference — truncate very long headlines
    texts = [t[:512] for t in req.texts]
    raw = nlp(texts)

    items = []
    pos_count = neg_count = neu_count = 0
    weighted_sum = 0.0

    for text, pred in zip(texts, raw):
        label = pred["label"].lower()   # positive / negative / neutral
        conf  = pred["score"]

        if label == "positive":
            norm = conf          # 0 → +1
            pos_count += 1
        elif label == "negative":
            norm = -conf         # 0 → -1
            neg_count += 1
        else:
            norm = 0.0           # neutral
            neu_count += 1

        weighted_sum += norm
        items.append(SentimentItem(
            text=text,
            label=label,
            score=round(conf, 4),
            normalized=round(norm, 4),
        ))

    # Composite: average normalized score → scale to -100/+100
    total = len(items)
    avg_norm = weighted_sum / total if total > 0 else 0.0
    composite = int(round(avg_norm * 100))

    return SentimentResponse(
        results=items,
        composite_score=composite,
        positive_count=pos_count,
        negative_count=neg_count,
        neutral_count=neu_count,
    )


if __name__ == "__main__":
    import uvicorn
    port = int(os.environ.get("PORT", 5001))
    uvicorn.run(app, host="0.0.0.0", port=port, log_level="info")
