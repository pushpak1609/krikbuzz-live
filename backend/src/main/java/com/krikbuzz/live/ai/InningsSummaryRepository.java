package com.krikbuzz.live.ai;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface InningsSummaryRepository extends JpaRepository<InningsSummary, Long> {

    Optional<InningsSummary> findByMatchIdAndCycleAndInnings(String matchId, int cycle, int innings);

    boolean existsByMatchIdAndCycleAndInnings(String matchId, int cycle, int innings);

    List<InningsSummary> findByMatchIdAndCycleOrderByInningsDesc(String matchId, int cycle);

    List<InningsSummary> findTop2ByMatchIdOrderByCycleDescInningsDesc(String matchId);
}
