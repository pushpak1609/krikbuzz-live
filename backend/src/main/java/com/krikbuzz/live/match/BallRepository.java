package com.krikbuzz.live.match;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface BallRepository extends JpaRepository<Ball, Long> {

    List<Ball> findByMatchIdAndSeqGreaterThanOrderBySeqAsc(String matchId, int since);

    List<Ball> findByMatchIdAndCycleOrderBySeqAsc(String matchId, int cycle);

    @Query("SELECT DISTINCT b.cycle FROM Ball b WHERE b.matchId = :matchId ORDER BY b.cycle DESC")
    List<Integer> findDistinctCyclesByMatchIdOrderByCycleDesc(@Param("matchId") String matchId);

    @Query("SELECT COALESCE(MAX(b.seq), 0) FROM Ball b WHERE b.matchId = :matchId")
    int findMaxSeqByMatchId(@Param("matchId") String matchId);

    @Query("SELECT COALESCE(SUM(b.runsScored + b.extras), 0) FROM Ball b "
            + "WHERE b.matchId = :matchId AND b.cycle = :cycle AND b.innings = :innings AND b.overNo = :overNo")
    int sumRunsForOver(
            @Param("matchId") String matchId,
            @Param("cycle") int cycle,
            @Param("innings") int innings,
            @Param("overNo") int overNo
    );

    @Modifying
    @Query("UPDATE Ball b SET b.commentary = :commentary WHERE b.matchId = :matchId AND b.seq = :seq")
    int updateCommentary(
            @Param("matchId") String matchId,
            @Param("seq") int seq,
            @Param("commentary") String commentary
    );

    @Modifying
    @Query("DELETE FROM Ball b WHERE b.matchId = :matchId AND b.cycle < :minCycleToKeep")
    int deleteOldCycles(@Param("matchId") String matchId, @Param("minCycleToKeep") int minCycleToKeep);
}
