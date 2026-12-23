package com.krickbuzz.backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class AiSettings {
    final String key;
    final String model;
    final long requestLimit;
    private final boolean approved;
    @Value("${krickbuzz.ai.test-offline:false}")
    private boolean offline;

    AiSettings(@Value("${OPENAI_API_KEY:}") String key,
               @Value("${KRICKBUZZ_AI_MODEL:gpt-4.1-mini}") String model,
               @Value("${KRICKBUZZ_AI_WORKER_ENABLED:false}") boolean workerEnabled,
               @Value("${KRICKBUZZ_AI_BUDGET_APPROVED:false}") boolean approved,
               @Value("${KRICKBUZZ_AI_MAX_REQUESTS:0}") long requestLimit) {
        this.key = key;
        this.model = model;
        this.requestLimit = requestLimit;
        this.approved = workerEnabled && approved;
    }

    boolean enabled() {
        return !offline && approved && requestLimit > 0 && !key.isBlank() && !model.isBlank();
    }
}
