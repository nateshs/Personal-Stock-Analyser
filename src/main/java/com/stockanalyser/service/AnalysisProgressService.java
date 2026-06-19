package com.stockanalyser.service;

import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory live progress for in-flight analyses, keyed by ticker.
 *
 * The agent pipeline runs synchronously on a (virtual) thread, so there is no
 * natural place for the UI to observe which node is executing. Each node reports
 * its step here; {@link StockService} folds the current step into the stock DTO
 * the dashboard already polls, giving a live "Step 3/4 · Computing signals" view.
 */
@Service
public class AnalysisProgressService {

    /** Total nodes in StockAnalysisGraph (fetchData → news → signals → Claude). */
    public static final int TOTAL_STEPS = 4;

    public record Step(int index, String label) {}

    private final Map<String, Step> current = new ConcurrentHashMap<>();

    /** Record that {@code ticker} has reached step {@code index} ("label"). */
    public void update(String ticker, int index, String label) {
        if (ticker != null) current.put(ticker.toUpperCase(), new Step(index, label));
    }

    /** Drop progress once the analysis finishes (success or failure). */
    public void clear(String ticker) {
        if (ticker != null) current.remove(ticker.toUpperCase());
    }

    /** Current step for a ticker, or null if no run is in flight. */
    public Step get(String ticker) {
        return ticker == null ? null : current.get(ticker.toUpperCase());
    }
}
