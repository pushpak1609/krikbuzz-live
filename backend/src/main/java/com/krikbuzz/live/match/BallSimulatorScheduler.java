package com.krikbuzz.live.match;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@Order(2)
@ConditionalOnProperty(prefix = "app.simulator", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BallSimulatorScheduler implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BallSimulatorScheduler.class);

    private final BallSimulatorService simulatorService;
    private final AppSimulatorProperties properties;

    public BallSimulatorScheduler(BallSimulatorService simulatorService, AppSimulatorProperties properties) {
        this.simulatorService = simulatorService;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            int pruned = simulatorService.pruneOldCycles(properties.matchId());
            if (pruned > 0) {
                log.info("Startup cleanup pruned {} old deliveries for match '{}'", pruned, properties.matchId());
            }
            log.info("Ball simulator started for match '{}' (interval={}ms, retainCycles={})",
                    properties.matchId(), properties.intervalMs(), properties.retainCycles());
        } catch (Exception ex) {
            log.error("Failed startup cleanup for match '{}'", properties.matchId(), ex);
        }
    }

    @Scheduled(
            fixedRateString = "${app.simulator.interval-ms:2500}",
            initialDelayString = "${app.simulator.interval-ms:2500}"
    )
    public void tick() {
        try {
            simulatorService.simulateNextBall(properties.matchId());
        } catch (Exception ex) {
            log.error("Error generating simulated delivery for match '{}'", properties.matchId(), ex);
        }
    }
}
