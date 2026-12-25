package com.krikbuzz.live.ai;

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
        name = "innings_summaries",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_innings_summaries_match_cycle_innings",
                columnNames = {"match_id", "cycle", "innings"}
        )
)
public class InningsSummary {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "match_id", nullable = false, columnDefinition = "TEXT")
    private String matchId;

    @Column(nullable = false)
    private int cycle;

    @Column(nullable = false)
    private int innings;

    @Column(name = "batting_team", nullable = false, columnDefinition = "TEXT")
    private String battingTeam;

    @Column(name = "bowling_team", nullable = false, columnDefinition = "TEXT")
    private String bowlingTeam;

    @Column(nullable = false)
    private int runs;

    @Column(nullable = false)
    private int wickets;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String overs;

    @Column(name = "summary_text", nullable = false, columnDefinition = "TEXT")
    private String summaryText;

    @Column(name = "highlight_one", nullable = false, columnDefinition = "TEXT")
    private String highlightOne;

    @Column(name = "highlight_two", nullable = false, columnDefinition = "TEXT")
    private String highlightTwo;

    @Column(name = "highlight_three", nullable = false, columnDefinition = "TEXT")
    private String highlightThree;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String source;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected InningsSummary() {
    }

    public InningsSummary(
            String matchId,
            int cycle,
            int innings,
            String battingTeam,
            String bowlingTeam,
            int runs,
            int wickets,
            String overs,
            String summaryText,
            String highlightOne,
            String highlightTwo,
            String highlightThree,
            String source
    ) {
        this.matchId = matchId;
        this.cycle = cycle;
        this.innings = innings;
        this.battingTeam = battingTeam;
        this.bowlingTeam = bowlingTeam;
        this.runs = runs;
        this.wickets = wickets;
        this.overs = overs;
        this.summaryText = summaryText;
        this.highlightOne = highlightOne;
        this.highlightTwo = highlightTwo;
        this.highlightThree = highlightThree;
        this.source = source;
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

    public String getMatchId() {
        return matchId;
    }

    public int getCycle() {
        return cycle;
    }

    public int getInnings() {
        return innings;
    }

    public String getBattingTeam() {
        return battingTeam;
    }

    public String getBowlingTeam() {
        return bowlingTeam;
    }

    public int getRuns() {
        return runs;
    }

    public int getWickets() {
        return wickets;
    }

    public String getOvers() {
        return overs;
    }

    public String getSummaryText() {
        return summaryText;
    }

    public String getHighlightOne() {
        return highlightOne;
    }

    public String getHighlightTwo() {
        return highlightTwo;
    }

    public String getHighlightThree() {
        return highlightThree;
    }

    public String getSource() {
        return source;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
