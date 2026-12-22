package com.krickbuzz.backend;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/matches/{matchId}")
class PredictionController {
    private static final Set<String> BUCKETS = Set.of("0-5", "6-10", "11+");
    private final MatchService matches;
    private final Predictions predictions;
    private final ObjectReader input;

    PredictionController(MatchService matches, Predictions predictions, ObjectMapper json) {
        this.matches = matches;
        this.predictions = predictions;
        // Keep strict input handling local to predictions. Do not coerce strings to integers.
        this.input = json.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping(value = "/predictions", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> submit(@PathVariable("matchId") String matchId, Principal principal,
                               @RequestBody byte[] body) {
        JsonNode request;
        try {
            request = input.readValue(body);
        } catch (JacksonException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid prediction JSON");
        }
        if (!request.isObject() || request.size() != 3
                || !request.path("innings").isInt() || !request.path("over").isInt()
                || !request.path("bucket").isString()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Expected exactly innings (integer), over (integer) and bucket (string)");
        }
        int innings = request.get("innings").asInt();
        int over = request.get("over").asInt();
        String bucket = request.get("bucket").asString();
        if (innings < 1 || innings > 2 || over < 0 || over > 19 || !BUCKETS.contains(bucket)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Use innings 1 or 2, over 0-19 and bucket 0-5, 6-10 or 11+");
        }
        var target = matches.predict(matchId, UUID.fromString(principal.getName()), innings, over, bucket);
        return Map.of("match_id", matchId, "demo_cycle", target.cycle(), "innings", innings,
                "over", over, "bucket", bucket, "status", "pending");
    }

    @GetMapping("/leaderboard")
    List<Predictions.Entry> leaderboard(@PathVariable("matchId") String matchId) {
        return predictions.leaderboard(matchId);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail problem(ResponseStatusException error) {
        return error.getBody();
    }
}
