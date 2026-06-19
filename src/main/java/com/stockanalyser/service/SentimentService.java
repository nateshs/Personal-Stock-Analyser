package com.stockanalyser.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.*;

/**
 * Calls the FinBERT Python microservice to score news headlines.
 *
 * Falls back to a keyword-based heuristic if the service is unreachable,
 * so the pipeline keeps working without the ML service running locally.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SentimentService {

    @Value("${finbert.service.url:http://finbert-service:5001}")
    private String finbertUrl;

    @Value("${finbert.service.enabled:true}")
    private boolean finbertEnabled;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;

    // ── Positive / negative word lists for keyword fallback ───────────────────
    private static final Set<String> POSITIVE_WORDS = Set.of(
            "beat", "beats", "record", "surge", "surges", "rally", "rallies",
            "upgrade", "upgraded", "buy", "outperform", "strong", "growth",
            "profit", "profits", "gain", "gains", "rise", "rises", "bull",
            "bullish", "positive", "exceed", "exceeds", "upside", "boost",
            "boosted", "revenue", "expansion", "partnership", "acquisition",
            "dividend", "buyback", "innovation", "launch", "breakthrough"
    );
    private static final Set<String> NEGATIVE_WORDS = Set.of(
            "miss", "misses", "decline", "declines", "fall", "falls", "drop",
            "drops", "downgrade", "downgraded", "sell", "underperform", "weak",
            "loss", "losses", "cut", "cuts", "layoff", "layoffs", "recall",
            "investigation", "lawsuit", "fine", "penalty", "bear", "bearish",
            "negative", "concern", "concerns", "risk", "risks", "warning",
            "disappointing", "worse", "fraud", "scandal", "debt", "default"
    );

    public static class SentimentResult {
        public final int compositeScore;     // -100 → +100
        public final int positiveCount;
        public final int negativeCount;
        public final int neutralCount;
        public final boolean fromModel;

        public SentimentResult(int compositeScore, int pos, int neg, int neu, boolean fromModel) {
            this.compositeScore = compositeScore;
            this.positiveCount  = pos;
            this.negativeCount  = neg;
            this.neutralCount   = neu;
            this.fromModel      = fromModel;
        }
    }

    /**
     * Score a list of headlines. Returns composite -100..+100 and label counts.
     */
    public SentimentResult score(List<String> headlines) {
        if (headlines == null || headlines.isEmpty()) {
            return new SentimentResult(0, 0, 0, 0, false);
        }

        if (finbertEnabled) {
            try {
                return callFinbert(headlines);
            } catch (Exception e) {
                log.warn("FinBERT service unavailable ({}), using keyword fallback.", e.getMessage());
            }
        }

        return keywordFallback(headlines);
    }

    // ── FinBERT call ──────────────────────────────────────────────────────────

    private SentimentResult callFinbert(List<String> headlines) throws Exception {
        String url = finbertUrl + "/sentiment";

        Map<String, Object> body = Map.of("texts", headlines);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);

        ResponseEntity<String> response = restTemplate.exchange(
                url, HttpMethod.POST, request, String.class);

        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new RuntimeException("Non-2xx from FinBERT: " + response.getStatusCode());
        }

        JsonNode json = objectMapper.readTree(response.getBody());
        int composite = json.path("composite_score").asInt(0);
        int pos = json.path("positive_count").asInt(0);
        int neg = json.path("negative_count").asInt(0);
        int neu = json.path("neutral_count").asInt(0);

        log.info("FinBERT sentiment: composite={} pos={} neg={} neu={}", composite, pos, neg, neu);
        return new SentimentResult(composite, pos, neg, neu, true);
    }

    // ── Keyword fallback ──────────────────────────────────────────────────────

    private SentimentResult keywordFallback(List<String> headlines) {
        int pos = 0, neg = 0, neu = 0;
        for (String headline : headlines) {
            String lower = headline.toLowerCase();
            String[] words = lower.split("\\W+");
            int posHits = 0, negHits = 0;
            for (String w : words) {
                if (POSITIVE_WORDS.contains(w)) posHits++;
                if (NEGATIVE_WORDS.contains(w)) negHits++;
            }
            if (posHits > negHits) pos++;
            else if (negHits > posHits) neg++;
            else neu++;
        }
        int total = headlines.size();
        // Normalize: (pos - neg) / total * 100
        int composite = total > 0 ? (int) Math.round((double)(pos - neg) / total * 100.0) : 0;
        log.info("Keyword sentiment fallback: composite={} pos={} neg={} neu={}", composite, pos, neg, neu);
        return new SentimentResult(composite, pos, neg, neu, false);
    }
}
