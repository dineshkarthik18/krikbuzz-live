package com.krickbuzz.backend;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

record ChatMessage(long id, @JsonProperty("match_id") String matchId,
                   @JsonProperty("user_id") UUID userId, String name, String text,
                   @JsonProperty("created_at") Instant createdAt) {
    @JsonProperty("type")
    public String type() {
        return "chat";
    }
}
