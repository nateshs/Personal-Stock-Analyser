package com.stockanalyser.service;

import com.stockanalyser.dto.QuantSignalsDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * Pure-Java quantitative signal engine.
 * No LLM involvement — deterministic, backtestable, reproducible.
 *
 * Signals computed:
 *   Technical : MA50/200, Golden/Death Cross, RSI(14), Momentum 1/3/6M,
 *               Realized Volatility, 52W range position
 *   Earnings  : Beat rate, avg EPS surprise, EPS trend
 *   Composite : Weighted score -100 → +100, mapped to signal label
 */
@Service
@Slf4j
public class QuantitativeSignalService {

    // Weights must sum to 1.0
    private static final double W_TECHNICAL   = 0.30;
    private static final double W_EARNINGS    = 0.25;
    private static final double W_FUNDAMENTAL = 0.25;
    private static final double W_SENTIMENT   = 0.20;

    /**
     * Main entry point: compute all quant signals and return a populated DTO.
     *
     * @param closes       daily closing prices oldest→newest (up to 252 points)
     * @param yahooData    map from YahooFinanceService.fetchAll()
     * @param earningsJson parsed list of quarter maps (epsActual, epsEstimate, surprisePct)
     * @param sentimentScore FinBERT composite score -100→+100
     * @param positiveH    count of positive headlines
     * @param negativeH    count of negative headlines
     * @param neutralH     count of neutral headlines
     * @param sentimentFromModel true if FinBERT was used, false if keyword fallback
     */
    public QuantSignalsDto compute(
            double[] closes,
            Map<String, Object> yahooData,
            List<Map<String, Object>> earningsHistory,
            int sentimentScore,
            int positiveH, int negativeH, int neutralH,
            boolean sentimentFromModel) {

        QuantSignalsDto.QuantSignalsDtoBuilder b = QuantSignalsDto.builder();

        // ── Technical signals ─────────────────────────────────────────────────
        int n = closes.length;
        double currentPrice = n > 0 ? closes[n - 1] : 0.0;

        Double ma50  = movingAverage(closes, 50);
        Double ma200 = movingAverage(closes, 200);
        b.ma50(round2(ma50)).ma200(round2(ma200));

        boolean goldenCross = (ma50 != null && ma200 != null) && ma50 > ma200;
        b.goldenCross(goldenCross);

        Double priceVsMa50 = (ma50 != null && ma50 > 0)
                ? (currentPrice - ma50) / ma50 * 100.0 : null;
        b.priceVsMa50Pct(round2(priceVsMa50));

        Double rsi = n >= 15 ? rsi14(closes) : null;
        b.rsi14(round2(rsi));

        Double mom1m  = momentum(closes, 21);
        Double mom3m  = momentum(closes, 63);
        Double mom6m  = momentum(closes, 126);
        b.momentum1m(round2(pct(mom1m))).momentum3m(round2(pct(mom3m))).momentum6m(round2(pct(mom6m)));

        Double realizedVol = n >= 21 ? realizedVol(closes) : null;
        b.realizedVolPct(round2(realizedVol));

        // 52-week range position (where is price within the 52W high/low band)
        Double w52High = toDouble(yahooData.get("weekHigh52"));
        Double w52Low  = toDouble(yahooData.get("weekLow52"));
        Double rangePos = null;
        if (w52High != null && w52Low != null && (w52High - w52Low) > 0) {
            rangePos = (currentPrice - w52Low) / (w52High - w52Low) * 100.0;
        }
        b.weekRangePositionPct(round2(rangePos));

        // Technical score components (each -1.0 → +1.0)
        double trendComp   = (ma50 != null && ma200 != null) ? (goldenCross ? 1.0 : -1.0) : 0.0;
        double ma50Comp    = (priceVsMa50 != null) ? clamp(priceVsMa50 / 10.0, -1.0, 1.0) : 0.0;
        double rsiComp     = (rsi != null) ? clamp((rsi - 50.0) / 30.0, -1.0, 1.0) : 0.0;
        double mom3mComp   = (mom3m != null) ? clamp(mom3m / 0.15, -1.0, 1.0) : 0.0;
        double mom6mComp   = (mom6m != null) ? clamp(mom6m / 0.25, -1.0, 1.0) : 0.0;
        double techRaw = (trendComp * 0.30) + (ma50Comp * 0.20) + (rsiComp * 0.20)
                       + (mom3mComp * 0.15) + (mom6mComp * 0.15);
        int technicalScore = (int) Math.round(techRaw * 100.0);
        b.technicalScore(clampInt(technicalScore, -100, 100));

        // ── Earnings signals ──────────────────────────────────────────────────
        double beatRate = 0.5;
        double avgSurprise = 0.0;
        boolean epsTrending = false;

        if (earningsHistory != null && !earningsHistory.isEmpty()) {
            long beats = earningsHistory.stream().filter(q -> {
                Double actual = toDouble(q.get("epsActual"));
                Double est    = toDouble(q.get("epsEstimate"));
                return actual != null && est != null && actual > est;
            }).count();
            beatRate = (double) beats / earningsHistory.size();
            b.earningsBeatRate(round2(beatRate));

            double sumSurprise = 0; int surpCount = 0;
            for (var q : earningsHistory) {
                Double sp = toDouble(q.get("surprisePct"));
                if (sp != null) { sumSurprise += sp * 100; surpCount++; }
            }
            avgSurprise = surpCount > 0 ? sumSurprise / surpCount : 0;
            b.avgEpsSurprisePct(round2(avgSurprise));

            epsTrending = isEpsGrowing(earningsHistory);
            b.epsTrending(epsTrending);
        } else {
            b.earningsBeatRate(null).avgEpsSurprisePct(null).epsTrending(null);
        }

        double beatComp    = clamp((beatRate - 0.5) * 4.0, -1.0, 1.0);   // 50% beat → 0
        double surpriseComp = clamp(avgSurprise / 10.0, -1.0, 1.0);       // 10% surprise → +1
        double trendComp2  = epsTrending ? 0.5 : -0.5;
        double earningsRaw = (beatComp * 0.50) + (surpriseComp * 0.30) + (trendComp2 * 0.20);
        b.earningsScore(clampInt((int) Math.round(earningsRaw * 100), -100, 100));

        // ── Fundamental score ─────────────────────────────────────────────────
        Double profitMargin  = toDouble(yahooData.get("profitMargin"));
        Double revenueGrowth = toDouble(yahooData.get("revenueGrowth"));
        Double peRatio       = toDouble(yahooData.get("peRatio"));
        Double eps           = toDouble(yahooData.get("eps"));
        Double beta          = toDouble(yahooData.get("beta"));

        double marginComp  = (profitMargin != null) ? clamp(profitMargin / 0.20, -1.0, 1.0) : 0.0;
        double growthComp  = (revenueGrowth != null) ? clamp(revenueGrowth / 0.15, -1.0, 1.0) : 0.0;
        // PEG-like: good if P/E < 25 and EPS > 0
        double peComp = 0.0;
        if (peRatio != null && peRatio > 0 && eps != null && eps > 0) {
            peComp = clamp((30.0 - peRatio) / 20.0, -1.0, 1.0);
        }
        double fundRaw = (marginComp * 0.35) + (growthComp * 0.40) + (peComp * 0.25);
        b.fundamentalScore(clampInt((int) Math.round(fundRaw * 100), -100, 100));

        // ── Sentiment score (already computed by SentimentService) ─────────────
        b.sentimentScore(clampInt(sentimentScore, -100, 100));
        b.positiveHeadlines(positiveH).negativeHeadlines(negativeH).neutralHeadlines(neutralH);
        b.sentimentFromModel(sentimentFromModel);

        // ── Composite score & signal ──────────────────────────────────────────
        int techS  = clampInt(technicalScore, -100, 100);
        int earnS  = clampInt((int) Math.round(earningsRaw * 100), -100, 100);
        int fundS  = clampInt((int) Math.round(fundRaw * 100), -100, 100);
        int sentS  = clampInt(sentimentScore, -100, 100);

        int composite = (int) Math.round(
                techS  * W_TECHNICAL +
                earnS  * W_EARNINGS  +
                fundS  * W_FUNDAMENTAL +
                sentS  * W_SENTIMENT);
        composite = clampInt(composite, -100, 100);
        b.compositeScore(composite);
        b.quantSignal(toSignalLabel(composite));

        QuantSignalsDto result = b.build();
        log.info("Quant signals → tech={} earn={} fund={} sent={} composite={} signal={}",
                techS, earnS, fundS, sentS, composite, result.getQuantSignal());
        return result;
    }

    // ── Technical math ────────────────────────────────────────────────────────

    /** Simple moving average of the last {@code period} closes. */
    private Double movingAverage(double[] closes, int period) {
        int n = closes.length;
        if (n < period) return null;
        double sum = 0;
        for (int i = n - period; i < n; i++) sum += closes[i];
        return sum / period;
    }

    /** RSI-14 using Wilder's smoothing (standard definition). */
    private double rsi14(double[] closes) {
        int period = 14;
        double avgGain = 0, avgLoss = 0;
        int n = closes.length;
        // Seed with simple average of first 14 changes
        for (int i = n - period; i < n; i++) {
            double change = closes[i] - closes[i - 1];
            if (change > 0) avgGain += change;
            else            avgLoss += Math.abs(change);
        }
        avgGain /= period;
        avgLoss /= period;
        if (avgLoss == 0) return 100.0;
        double rs = avgGain / avgLoss;
        return 100.0 - (100.0 / (1.0 + rs));
    }

    /** Return over the last {@code tradingDays} periods (fraction, not %). */
    private Double momentum(double[] closes, int tradingDays) {
        int n = closes.length;
        if (n <= tradingDays) return null;
        double start = closes[n - 1 - tradingDays];
        if (start == 0) return null;
        return (closes[n - 1] - start) / start;
    }

    /** Annualized realized volatility from daily log-returns (last 21 days minimum). */
    private double realizedVol(double[] closes) {
        int n = closes.length;
        int window = Math.min(n - 1, 63); // use up to 3 months
        double[] logReturns = new double[window];
        for (int i = 0; i < window; i++) {
            double prev = closes[n - window - 1 + i];
            double curr = closes[n - window + i];
            logReturns[i] = prev > 0 ? Math.log(curr / prev) : 0;
        }
        double mean = 0;
        for (double r : logReturns) mean += r;
        mean /= logReturns.length;
        double variance = 0;
        for (double r : logReturns) variance += (r - mean) * (r - mean);
        variance /= (logReturns.length - 1);
        return Math.sqrt(variance * 252) * 100.0; // annualized %
    }

    /** Returns true if EPS has grown in at least 2 of the last 3 sequential quarters. */
    private boolean isEpsGrowing(List<Map<String, Object>> quarters) {
        if (quarters.size() < 2) return false;
        // Quarters come in descending order (newest first) from Yahoo
        int growthCount = 0;
        for (int i = 0; i < Math.min(quarters.size() - 1, 3); i++) {
            Double curr = toDouble(quarters.get(i).get("epsActual"));
            Double prev = toDouble(quarters.get(i + 1).get("epsActual"));
            if (curr != null && prev != null && curr > prev) growthCount++;
        }
        return growthCount >= 2;
    }

    // ── Signal label ──────────────────────────────────────────────────────────

    private String toSignalLabel(int score) {
        if (score >= 50)  return "STRONG_BUY";
        if (score >= 20)  return "BUY";
        if (score >= -20) return "HOLD";
        if (score >= -50) return "SELL";
        return "STRONG_SELL";
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private Double toDouble(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(v.toString()); } catch (Exception e) { return null; }
    }

    private double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private int clampInt(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private Double pct(Double v) {
        return v == null ? null : v * 100.0;
    }

    private Double round2(Double v) {
        return v == null ? null : Math.round(v * 100.0) / 100.0;
    }
}
