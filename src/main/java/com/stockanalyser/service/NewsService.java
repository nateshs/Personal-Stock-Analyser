package com.stockanalyser.service;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetches recent news articles for a ticker symbol using Google News RSS.
 * Free, no API key required.
 */
@Service
@Slf4j
public class NewsService {

    private static final int MAX_HEADLINES = 10;

    /**
     * Returns up to 10 recent news headlines for the given ticker.
     */
    public List<String> fetchHeadlines(String ticker) {
        List<String> headlines = new ArrayList<>();
        try {
            // Primary: search for "<TICKER> stock"
            headlines.addAll(fetchFromGoogleNews(ticker + " stock"));
        } catch (Exception e) {
            log.warn("Google News fetch failed for {}: {}", ticker, e.getMessage());
        }

        // If we got very few results, also try company name search
        if (headlines.size() < 3) {
            try {
                headlines.addAll(fetchFromGoogleNews(ticker + " earnings"));
            } catch (Exception ex) {
                log.debug("Secondary Google News fetch failed: {}", ex.getMessage());
            }
        }

        return headlines.stream().distinct().limit(MAX_HEADLINES).toList();
    }

    private List<String> fetchFromGoogleNews(String query) throws Exception {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String rssUrl = "https://news.google.com/rss/search?q=" + encoded
                + "&hl=en-US&gl=US&ceid=US:en";

        List<String> results = new ArrayList<>();
        URL url = new URL(rssUrl);
        try (XmlReader reader = new XmlReader(url)) {
            SyndFeed feed = new SyndFeedInput().build(reader);
            List<SyndEntry> entries = feed.getEntries();
            for (int i = 0; i < Math.min(entries.size(), MAX_HEADLINES); i++) {
                SyndEntry entry = entries.get(i);
                String title = entry.getTitle();
                String link  = entry.getLink();
                if (title != null && !title.isBlank()) {
                    results.add(title + " | " + (link != null ? link : ""));
                }
            }
        }
        return results;
    }
}
