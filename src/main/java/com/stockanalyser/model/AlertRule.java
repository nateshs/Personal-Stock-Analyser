package com.stockanalyser.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/**
 * An alert rule tied to a watched stock.
 * Types: RECOMMENDATION_CHANGE, PRICE_ABOVE, PRICE_BELOW, PRICE_CHANGE_PCT
 */
@Entity
@Table(name = "alert_rules")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AlertRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "stock_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Stock stock;

    /**
     * RECOMMENDATION_CHANGE – fire when BUY/SELL/HOLD changes
     * PRICE_ABOVE           – fire when price > threshold
     * PRICE_BELOW           – fire when price < threshold
     * PRICE_CHANGE_PCT      – fire when |% change| > threshold (e.g. 3.0 for 3%)
     */
    @Column(nullable = false, length = 30)
    private String type;

    /** Numeric threshold (used by PRICE_* types) */
    private Double threshold;

    /** BUY | SELL | HOLD – used by RECOMMENDATION_CHANGE to filter which transition triggers */
    @Column(length = 10)
    private String targetRecommendation;

    /** Whether this rule is active */
    @Builder.Default
    private boolean active = true;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;
}
