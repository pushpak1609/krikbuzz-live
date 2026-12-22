package com.krikbuzz.live.match;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface BallRepository extends JpaRepository<Ball, Long> {

    List<Ball> findByMatchIdAndSeqGreaterThanOrderBySeqAsc(String matchId, int since);

    List<Ball> findByMatchIdAndCycleOrderBySeqAsc(String matchId, int cycle);

    @Query("SELECT COALESCE(MAX(b.seq), 0) FROM Ball b WHERE b.matchId = :matchId")
    int findMaxSeqByMatchId(@Param("matchId") String matchId);

    @Modifying
    @Query("DELETE FROM Ball b WHERE b.matchId = :matchId AND b.cycle < :minCycleToKeep")
    int deleteOldCycles(@Param("matchId") String matchId, @Param("minCycleToKeep") int minCycleToKeep);
}
