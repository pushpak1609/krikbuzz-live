package com.krikbuzz.live.match;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Order(1)
public class DemoMatchSeeder implements ApplicationRunner {

    static final String DEMO_MATCH_ID = "demo";
    static final String DEFAULT_TEAM_ONE = "Mumbai Strikers";
    static final String DEFAULT_TEAM_TWO = "Bangalore Royals";
    static final int DEFAULT_TOTAL_OVERS = 20;

    private final MatchRepository matchRepository;

    public DemoMatchSeeder(MatchRepository matchRepository) {
        this.matchRepository = matchRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!matchRepository.existsById(DEMO_MATCH_ID)) {
            matchRepository.save(new Match(
                    DEMO_MATCH_ID,
                    1,
                    DEFAULT_TEAM_ONE,
                    DEFAULT_TEAM_TWO,
                    DEFAULT_TOTAL_OVERS
            ));
        }
    }
}
