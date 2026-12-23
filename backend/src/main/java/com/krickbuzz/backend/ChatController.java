package com.krickbuzz.backend;

import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@RestController
@RequestMapping("/api/matches/{matchId}/chat")
class ChatController {
    private static final int MAX_BODY_BYTES = 8192;
    private final ChatStore store;
    private final ModerationProvider moderation;
    private final ObjectReader input;

    ChatController(ChatStore store, ModerationProvider moderation, ObjectMapper json) {
        this.store = store;
        this.moderation = moderation;
        this.input = json.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    ChatMessage submit(@PathVariable("matchId") String matchId, Principal principal,
                       HttpServletRequest request) throws IOException {
        UUID fan = UUID.fromString(principal.getName());
        store.reserveAttempt(matchId, fan);
        String text = readText(request);
        var decision = moderation.moderate(text);
        if (decision == ModerationProvider.Decision.BLOCK) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Message rejected by moderation");
        }
        if (decision != ModerationProvider.Decision.ALLOW) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Chat moderation unavailable");
        }
        return store.save(matchId, fan, text);
    }

    @GetMapping
    Map<String, List<ChatMessage>> recent(@PathVariable("matchId") String matchId,
                                        @RequestParam(name = "limit", defaultValue = "50") int limit) {
        if (limit < 1 || limit > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a limit between 1 and 100");
        }
        return Map.of("messages", store.recent(matchId, limit));
    }

    private String readText(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Chat body exceeds 8192 bytes");
        }
        try {
            JsonNode data = input.readValue(body);
            if (data.isObject() && data.size() == 1 && data.path("text").isString()) {
                String text = data.get("text").asString().strip();
                if (text.codePointCount(0, text.length()) <= 500
                        && text.codePoints().noneMatch(c -> c == 0 || Character.getType(c) == Character.SURROGATE)
                        && text.codePoints().anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c)
                                && !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT)) {
                    return text;
                }
            }
        } catch (JacksonException malformed) {
            // Return a fixed error, never the parser's copy of the unmoderated body.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected only text with 1 to 500 characters");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail problem(ResponseStatusException error) {
        return error.getBody();
    }
}
