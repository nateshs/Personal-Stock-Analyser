package com.stockanalyser.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/**
 * Stores the result of one agent analysis run for a given stock.
 * One stock can have many analyses (one per scheduler run).
 */
@Entity
@Table(name = "stock_analyses")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class StockAnalysis {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // EAGER: every read path maps StockAnalysis → AnalysisDto, which needs
    // stock.ticker/companyName. With LAZY the stock is an uninitialized proxy
    // bound to a closed session by the time toAnalysisDto() runs →
    // LazyInitializationException. The DTO always needs the parent stock.
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "stock_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Stock stock;

    // ── Price snapshot ──────────────────────────────────────────────────────
    private Double currentPrice;
    private Double priceChange;       // absolute $ change
    private Double priceChangePct;    // % change
    private Long volume;

    // ── Key fundamentals ────────────────────────────────────────────────────
    private Double marketCap;
    private Double peRatio;
    private Double eps;               // trailing twelve months
    private Double weekHigh52;
    private Double weekLow52;
    private Double beta;
    private Double profitMargin;
    private Double revenueGrowth;
    private Double debtToEquity;

    // ── AI output ───────────────────────────────────────────────────────────
    /** BUY / SELL / HOLD */
    @Column(length = 10)
    private String recommendation;

    /** LOW / MEDIUM / HIGH */
    @Column(length = 10)
    private String riskLevel;

    /** Claude's full written analysis */
    @Column(columnDefinition = "TEXT")
    private String analysisText;

    /** Suggested option strategies (if applicable) */
    @Column(columnDefinition = "TEXT")
    private String optionStrategies;

    // ── Supporting data stored as JSON strings ───────────────────────────────
    /** Recent Google News headlines (JSON array) */
    @Column(columnDefinition = "TEXT")
    private String newsHeadlines;

    /** Last 4 quarters earnings data (JSON array) */
    @Column(columnDefinition = "TEXT")
    private String earningsData;

    /** ISO date of next earnings release, e.g. 2025-07-31 */
    @Column(length = 20)
    private String nextEarningsDate;

    // ── Metadata ─────────────────────────────────────────────────────────────
    /** Full QuantSignalsDto serialized as JSON — scores, RSI, MA, etc. */
    @Column(columnDefinition = "TEXT")
    private String quantSignalsJson;

    /** Key risks from Claude */
    @Column(columnDefinition = "TEXT")
    private String keyRisks;

    /** COMPLETED | FAILED */
    @Column(length = 20)
    private String status;

    @Column(length = 1000)
    private String errorMessage;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime analyzedAt;
}
