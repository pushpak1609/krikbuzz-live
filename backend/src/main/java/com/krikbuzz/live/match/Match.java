package com.krikbuzz.live.match;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "matches")
public class Match {

    @Id
    @Column(nullable = false, columnDefinition = "TEXT")
    private String id;

    @Column(name = "current_cycle", nullable = false)
    private int currentCycle = 1;

    @Column(name = "team_one", nullable = false, columnDefinition = "TEXT")
    private String teamOne = "Mumbai Strikers";

    @Column(name = "team_two", nullable = false, columnDefinition = "TEXT")
    private String teamTwo = "Bangalore Royals";

    @Column(name = "total_overs", nullable = false)
    private int totalOvers = 20;

    @Column(name = "last_seq", nullable = false)
    private int lastSeq = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Match() {
    }

    public Match(String id, int currentCycle, String teamOne, String teamTwo, int totalOvers) {
        this.id = id;
        this.currentCycle = currentCycle;
        this.teamOne = teamOne;
        this.teamTwo = teamTwo;
        this.totalOvers = totalOvers;
        this.lastSeq = 0;
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public String getId() {
        return id;
    }

    public int getCurrentCycle() {
        return currentCycle;
    }

    public void setCurrentCycle(int currentCycle) {
        this.currentCycle = currentCycle;
    }

    public String getTeamOne() {
        return teamOne;
    }

    public String getTeamTwo() {
        return teamTwo;
    }

    public int getTotalOvers() {
        return totalOvers;
    }

    public int getLastSeq() {
        return lastSeq;
    }

    public void setLastSeq(int lastSeq) {
        this.lastSeq = lastSeq;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
