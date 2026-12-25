package com.krikbuzz.live.ai;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Ensures any already-finished innings missing a persisted summary row
 * (e.g. after a restart or deployment mid-match) is generated once on startup.
 */
@Component
@Order(3)
public class InningsSummaryBackfillRunner implements ApplicationRunner {

    private final InningsSummaryService inningsSummaryService;

    public InningsSummaryBackfillRunner(InningsSummaryService inningsSummaryService) {
        this.inningsSummaryService = inningsSummaryService;
    }

    @Override
    public void run(ApplicationArguments args) {
        inningsSummaryService.backfillMissingSummariesAsync();
    }
}
