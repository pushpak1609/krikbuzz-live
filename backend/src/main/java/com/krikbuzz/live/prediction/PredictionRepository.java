package com.krikbuzz.live.prediction;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface PredictionRepository extends JpaRepository<Prediction, Long> {

    boolean existsByMatchIdAndCycleAndInningsAndOverNoAndPointsIsNull(
            String matchId,
            int cycle,
            int innings,
            int overNo
    );

    List<Prediction> findByMatchIdAndCycleAndUserIdOrderByInningsDescOverNoDesc(
            String matchId,
            int cycle,
            Long userId
    );

    List<Prediction> findByMatchIdAndUserIdOrderByCycleDescInningsDescOverNoDesc(
            String matchId,
            Long userId
    );

    List<Prediction> findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc(
            String matchId,
            int cycle,
            int innings,
            int overNo
    );

    @Modifying
    @Query("""
            UPDATE Prediction p
            SET p.points = :points,
                p.actualRuns = :actualRuns,
                p.actualBucket = :actualBucket,
                p.scoredAt = :scoredAt
            WHERE p.matchId = :matchId
              AND p.cycle = :cycle
              AND p.innings = :innings
              AND p.overNo = :overNo
              AND p.bucket = :bucket
              AND p.points IS NULL
            """)
    int scoreBucket(
            @Param("matchId") String matchId,
            @Param("cycle") int cycle,
            @Param("innings") int innings,
            @Param("overNo") int overNo,
            @Param("bucket") String bucket,
            @Param("points") int points,
            @Param("actualRuns") int actualRuns,
            @Param("actualBucket") String actualBucket,
            @Param("scoredAt") Instant scoredAt
    );

    @Query("""
            SELECT p.userId AS userId,
                   u.name AS name,
                   COALESCE(SUM(p.points), 0) AS points,
                   COUNT(p.id) AS predictionsScored,
                   SUM(CASE WHEN p.points = 10 THEN 1 ELSE 0 END) AS exactHits,
                   SUM(CASE WHEN p.points = 3 THEN 1 ELSE 0 END) AS neighbourHits
            FROM Prediction p
            JOIN User u ON u.id = p.userId
            WHERE p.matchId = :matchId
              AND p.points IS NOT NULL
            GROUP BY p.userId, u.name
            ORDER BY COALESCE(SUM(p.points), 0) DESC,
                     SUM(CASE WHEN p.points = 10 THEN 1 ELSE 0 END) DESC,
                     p.userId ASC
            """)
    List<LeaderboardRow> findLeaderboardForMatch(@Param("matchId") String matchId);

    @Query("""
            SELECT p.userId AS userId,
                   u.name AS name,
                   COALESCE(SUM(p.points), 0) AS points,
                   COUNT(p.id) AS predictionsScored,
                   SUM(CASE WHEN p.points = 10 THEN 1 ELSE 0 END) AS exactHits,
                   SUM(CASE WHEN p.points = 3 THEN 1 ELSE 0 END) AS neighbourHits
            FROM Prediction p
            JOIN User u ON u.id = p.userId
            WHERE p.matchId = :matchId
              AND p.cycle = :cycle
              AND p.points IS NOT NULL
            GROUP BY p.userId, u.name
            ORDER BY COALESCE(SUM(p.points), 0) DESC,
                     SUM(CASE WHEN p.points = 10 THEN 1 ELSE 0 END) DESC,
                     p.userId ASC
            """)
    List<LeaderboardRow> findLeaderboardForMatchAndCycle(
            @Param("matchId") String matchId,
            @Param("cycle") int cycle
    );

    interface LeaderboardRow {
        Long getUserId();

        String getName();

        long getPoints();

        long getPredictionsScored();

        long getExactHits();

        long getNeighbourHits();
    }
}
