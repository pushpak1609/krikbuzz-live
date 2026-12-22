package com.krikbuzz.live.match;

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
        name = "balls",
        uniqueConstraints = @UniqueConstraint(name = "uq_balls_match_seq", columnNames = {"match_id", "seq"})
)
public class Ball {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "match_id", nullable = false, columnDefinition = "TEXT")
    private String matchId;

    @Column(nullable = false)
    private int seq;

    @Column(nullable = false)
    private int cycle;

    @Column(nullable = false)
    private int innings;

    @Column(name = "over_no", nullable = false)
    private int overNo;

    @Column(name = "ball_in_over", nullable = false)
    private int ballInOver;

    @Column(name = "runs_scored", nullable = false)
    private int runsScored;

    @Column(nullable = false)
    private int extras;

    @Column(name = "extra_type", columnDefinition = "TEXT")
    private String extraType;

    @Column(name = "is_legal_ball", nullable = false)
    private boolean legalBall = true;

    @Column(name = "is_wicket", nullable = false)
    private boolean wicket;

    @Column(name = "wicket_type", columnDefinition = "TEXT")
    private String wicketType;

    @Column(columnDefinition = "TEXT")
    private String batsman;

    @Column(name = "non_striker", columnDefinition = "TEXT")
    private String nonStriker;

    @Column(columnDefinition = "TEXT")
    private String bowler;

    @Column(name = "dismissed_player", columnDefinition = "TEXT")
    private String dismissedPlayer;

    @Column(columnDefinition = "TEXT")
    private String commentary;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Ball() {
    }

    public Ball(
            String matchId,
            int seq,
            int cycle,
            int innings,
            int overNo,
            int ballInOver,
            int runsScored,
            int extras,
            String extraType,
            boolean legalBall,
            boolean wicket,
            String wicketType,
            String batsman,
            String nonStriker,
            String bowler,
            String dismissedPlayer,
            String commentary
    ) {
        this.matchId = matchId;
        this.seq = seq;
        this.cycle = cycle;
        this.innings = innings;
        this.overNo = overNo;
        this.ballInOver = ballInOver;
        this.runsScored = runsScored;
        this.extras = extras;
        this.extraType = extraType;
        this.legalBall = legalBall;
        this.wicket = wicket;
        this.wicketType = wicketType;
        this.batsman = batsman;
        this.nonStriker = nonStriker;
        this.bowler = bowler;
        this.dismissedPlayer = dismissedPlayer;
        this.commentary = commentary;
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

    public int getSeq() {
        return seq;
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

    public int getBallInOver() {
        return ballInOver;
    }

    public int getRunsScored() {
        return runsScored;
    }

    public int getExtras() {
        return extras;
    }

    public String getExtraType() {
        return extraType;
    }

    public boolean isLegalBall() {
        return legalBall;
    }

    public boolean isWicket() {
        return wicket;
    }

    public String getWicketType() {
        return wicketType;
    }

    public String getBatsman() {
        return batsman;
    }

    public String getNonStriker() {
        return nonStriker;
    }

    public String getBowler() {
        return bowler;
    }

    public String getDismissedPlayer() {
        return dismissedPlayer;
    }

    public String getCommentary() {
        return commentary;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
