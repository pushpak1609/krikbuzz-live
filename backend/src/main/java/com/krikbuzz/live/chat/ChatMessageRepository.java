package com.krikbuzz.live.chat;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

    List<ChatMessage> findByMatchIdOrderByCreatedAtDescIdDesc(String matchId, Pageable pageable);

    List<ChatMessage> findByMatchIdAndIdGreaterThanOrderByIdAsc(String matchId, Long afterId);

    @Query("SELECT COALESCE(MAX(c.id), 0) FROM ChatMessage c WHERE c.matchId = :matchId")
    long findMaxIdByMatchId(@Param("matchId") String matchId);
}
