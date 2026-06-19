package com.stockanalyser.dto;

import lombok.Builder;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * All quantitative signals computed before Claude sees the data.
 * Scores are in the range -100 (most bearish) to +100 (most bullish).
 *
 * Must implement Serializable because LangGraph4j's ObjectStreamStateSerializer
 * clones state between nodes using Java object serialization.
 */
@Data
@Builder
public class QuantSignalsDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // ── Technical indicators ──────────────────────────────────────────────────
    /** 50-day simple moving average */
    private Double ma50;
    /** 200-day simple moving average */
    private Double ma200;
    /** true = golden cross (MA50 > MA200), false = death cross */
    private Boolean goldenCross;
    /** (currentPrice - MA50) / MA50 * 100 — how far above/below MA50 */
    private Double priceVsMa50Pct;
    /** RSI over 14 periods (0–100) */
    private Double rsi14;
    /** 1-month price return (%) */
    private Double momentum1m;
    /** 3-month price return (%) */
    private Double momentum3m;
    /** 6-month price return (%) */
    private Double momentum6m;
    /** Annualized realized volatility (%) from daily log-returns */
    private Double realizedVolPct;
    /** Current price position in 52-week range 0–100% */
    private Double weekRangePositionPct;

    // ── Earnings quality ──────────────────────────────────────────────────────
    /** % of last 4 quarters where EPS beat consensus estimate */
    private Double earningsBeatRate;
    /** Average EPS surprise across last 4 quarters (%) */
    private Double avgEpsSurprisePct;
    /** true if EPS has grown sequentially across the last 3 reported quarters */
    private Boolean epsTrending;

    // ── Composite scores ──────────────────────────────────────────────────────
    /** Weighted technical score: trend + RSI + momentum (-100 → +100) */
    private int technicalScore;
    /** Earnings quality score: beat rate + EPS trend (-100 → +100) */
    private int earningsScore;
    /** Fundamental score: growth + margins + valuation (-100 → +100) */
    private int fundamentalScore;
    /** FinBERT news sentiment score (-100 → +100) */
    private int sentimentScore;
    /** Composite final score (weighted average of above) (-100 → +100) */
    private int compositeScore;
    /** Signal derived from compositeScore: STRONG_BUY / BUY / HOLD / SELL / STRONG_SELL */
    private String quantSignal;

    // ── Sentiment breakdown ───────────────────────────────────────────────────
    private int positiveHeadlines;
    private int negativeHeadlines;
    private int neutralHeadlines;
    /** Whether sentiment came from FinBERT (true) or keyword fallback (false) */
    private boolean sentimentFromModel;
}
