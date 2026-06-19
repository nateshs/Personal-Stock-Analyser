package com.stockanalyser.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "stocks")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Stock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Stock ticker symbol, e.g. AAPL, TSLA */
    @Column(nullable = false, unique = true)
    @NotBlank
    @Size(max = 10)
    private String ticker;

    /** Optional display name override; populated from Yahoo Finance if left blank */
    @Column(length = 200)
    private String companyName;

    @Column(length = 100)
    private String sector;

    /** Personal notes / rationale for watching this stock */
    @Column(length = 500)
    private String notes;

    /** Soft-delete / pause monitoring without removing history */
    @Builder.Default
    private boolean active = true;

    @CreationTimestamp
    @Column(updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    @OneToMany(mappedBy = "stock", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    @Builder.Default
    private List<StockAnalysis> analyses = new ArrayList<>();
}
