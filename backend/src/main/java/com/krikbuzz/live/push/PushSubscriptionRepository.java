package com.krikbuzz.live.push;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    Optional<PushSubscription> findByEndpoint(String endpoint);

    long countByMatchId(String matchId);

    @Query("""
            SELECT s FROM PushSubscription s
            WHERE s.matchId = :matchId
              AND s.id > :afterId
            ORDER BY s.id ASC
            """)
    List<PushSubscription> findBatchByMatchIdAfterId(
            @Param("matchId") String matchId,
            @Param("afterId") long afterId,
            Pageable pageable
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE PushSubscription s
            SET s.lastNotifiedAt = :now, s.updatedAt = :now
            WHERE s.id = :id
              AND (s.lastNotifiedAt IS NULL OR s.lastNotifiedAt <= :cutoff)
            """)
    int claimNotificationSlot(
            @Param("id") Long id,
            @Param("now") Instant now,
            @Param("cutoff") Instant cutoff
    );

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM PushSubscription s WHERE s.matchId = :matchId AND s.endpoint = :endpoint")
    int deleteByMatchIdAndEndpoint(@Param("matchId") String matchId, @Param("endpoint") String endpoint);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM PushSubscription s WHERE s.id = :id")
    int deleteBySubscriptionId(@Param("id") Long id);
}
