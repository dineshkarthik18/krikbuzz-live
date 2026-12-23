package com.krickbuzz.backend;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/matches/{matchId}")
class MatchAiController {
    private final MatchQuestions questions;
    private final CommentaryJobs jobs;
    private final AiSettings settings;
    private final ObjectReader reader;

    private final RequestLimits limits;

    MatchAiController(MatchQuestions questions, CommentaryJobs jobs, AiSettings settings, ObjectMapper json,
                      RequestLimits limits) {
        this.limits = limits;
        this.questions = questions;
        this.jobs = jobs;
        this.settings = settings;
        this.reader = json.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping(value = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, String> ask(@PathVariable("matchId") String matchId, HttpServletRequest request,
                            HttpServletResponse response) throws IOException {
        limits.checkAsk(request.getUserPrincipal().getName(), response);
        byte[] bytes = request.getInputStream().readNBytes(2049);
        if (bytes.length <= 2048) {
            try {
                JsonNode body = reader.readValue(bytes);
                if (body.size() == 1 && body.path("question").isString()) {
                    String question = body.get("question").asString().strip();
                    if (!question.isEmpty() && question.length() <= 200) {
                        return Map.of("answer", questions.answer(matchId, question));
                    }
                }
            } catch (JacksonException malformed) {
                // Do not reflect fan input in parsing errors.
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected only a question of 1 to 200 characters");
    }

    @GetMapping("/commentary")
    Map<String, Object> commentary(@PathVariable("matchId") String matchId,
                                   @RequestParam(name = "since", defaultValue = "0") long since) {
        if (since < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a nonnegative since");
        return Map.of("enabled", settings.enabled(), "commentary", jobs.read(matchId, since));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail problem(ResponseStatusException error) {
        return error.getBody();
    }
}
