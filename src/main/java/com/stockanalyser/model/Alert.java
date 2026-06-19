package com.stockanalyser.model;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/** A fired alert instance – persisted so the UI can display a history */
@Entity
@Table(name = "alerts")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Alert {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "stock_id", nullable = false)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private Stock stock;

    @Column(nullable = false, length = 30)
    private String type;

    /** Short human-readable message, e.g. "AAPL changed to BUY" */
    @Column(nullable = false, length = 500)
    private String message;

    /** UNREAD | READ */
    @Builder.Default
    @Column(length = 10)
    private String status = "UNREAD";

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime firedAt;
}
