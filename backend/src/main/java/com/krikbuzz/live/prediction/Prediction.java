package com.krikbuzz.live.prediction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

@Entity
@Table(
        name = "predictions",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_predictions_user_match_cycle_innings_over",
                columnNames = {"user_id", "match_id", "cycle", "innings", "over_no"}
        )
)
public class Prediction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "match_id", nullable = false, columnDefinition = "TEXT")
    private String matchId;

    @Column(nullable = false)
    private int cycle;

    @Column(nullable = false)
    private int innings;

    @Column(name = "over_no", nullable = false)
    private int overNo;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String bucket;

    @Column
    private Integer points;

    @Column(name = "actual_runs")
    private Integer actualRuns;

    @Column(name = "actual_bucket", columnDefinition = "TEXT")
    private String actualBucket;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "scored_at")
    private Instant scoredAt;

    protected Prediction() {
    }

    public Prediction(Long userId, String matchId, int cycle, int innings, int overNo, String bucket) {
        this.userId = userId;
        this.matchId = matchId;
        this.cycle = cycle;
        this.innings = innings;
        this.overNo = overNo;
        this.bucket = bucket;
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public String getMatchId() {
        return matchId;
    }

    public int getCycle() {
        return cycle;
    }

    public int getInnings() {
        return innings;
    }

    public int getOverNo() {
        return overNo;
    }

    public String getBucket() {
        return bucket;
    }

    public Integer getPoints() {
        return points;
    }

    public Integer getActualRuns() {
        return actualRuns;
    }

    public String getActualBucket() {
        return actualBucket;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getScoredAt() {
        return scoredAt;
    }
}
