package com.krickbuzz.backend;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "demo.simulator.enabled", havingValue = "true", matchIfMissing = true)
class DemoScheduler {

    private final MatchService matches;

    DemoScheduler(MatchService matches) {
        this.matches = matches;
    }

    @Scheduled(initialDelay = 2500, fixedRate = 2500)
    void tick() {
        matches.simulate("demo");
    }
}
