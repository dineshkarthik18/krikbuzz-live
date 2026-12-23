package com.krickbuzz.backend;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class CommentaryWorker {
    private static final Logger log = LoggerFactory.getLogger(CommentaryWorker.class);
    private final java.util.concurrent.ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("commentary").factory());
    private final AiSettings settings;
    private final CommentaryJobs jobs;
    private final GenerationService generation;

    CommentaryWorker(AiSettings settings, CommentaryJobs jobs, GenerationService generation) {
        this.settings = settings;
        this.jobs = jobs;
        this.generation = generation;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (settings.enabled()) executor.scheduleWithFixedDelay(this::poll, 0, 500, TimeUnit.MILLISECONDS);
    }

    private void poll() {
        try {
            jobs.nextMatch().ifPresent(this::process);
        } catch (RuntimeException error) {
            // A database outage leaves committed work recoverable via its marker or lease.
            log.warn("Commentary poll failed ({})", error.getClass().getSimpleName());
        }
    }

    void process(String matchId) {
        if (!settings.enabled()) return;
        jobs.claim(matchId).ifPresent(batch -> {
            try {
                var lines = generation.generate(batch.facts());
                jobs.complete(batch, lines);
            } catch (GenerationProvider.Failure failure) {
                jobs.failed(batch, failure.getMessage());
            }
        });
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
