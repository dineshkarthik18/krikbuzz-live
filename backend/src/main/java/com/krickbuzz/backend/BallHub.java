package com.krickbuzz.backend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.ObjectMapper;

@Component
@EnableWebSocket
class BallHub extends TextWebSocketHandler implements WebSocketConfigurer {
    private static final Logger log = LoggerFactory.getLogger(BallHub.class);
    static final int QUEUE_LIMIT = 64;
    private static final CloseStatus SLOW = new CloseStatus(1013, "Slow client; reconnect with last seq");

    private final ConcurrentHashMap<String, Subscriber> sessions = new ConcurrentHashMap<>();
    private final BallHistory history;
    private final ObjectMapper json;

    BallHub(BallHistory history, ObjectMapper json) {
        this.history = history;
        this.json = json;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/ws");
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        Subscriber client;
        try {
            var params = UriComponentsBuilder.fromUri(session.getUri()).build(true).getQueryParams();
            String id = params.getFirst("matchId");
            long since = Long.parseLong(params.getFirst("since"));
            if (id == null || id.isBlank() || since < 0) throw new IllegalArgumentException();
            client = new Subscriber(session, UriUtils.decode(id, StandardCharsets.UTF_8), since);
        } catch (IllegalArgumentException invalid) {
            session.close(CloseStatus.BAD_DATA.withReason("Expected matchId and nonnegative since"));
            return;
        }

        // Publish the queue before the worker reads MAX(seq). Commits can now overlap replay.
        sessions.put(session.getId(), client);
        client.worker.start();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void committed(BallEvent event) {
        long observedAt = System.currentTimeMillis();
        broadcast(event.matchId(), encode(event, observedAt));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void chatCommitted(ChatMessage message) {
        broadcast(message.matchId(), new Notice(new TextMessage(json.writeValueAsString(message))));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void commentaryCommitted(CommentaryJobs.Published message) {
        broadcast(message.matchId(), new Notice(new TextMessage(json.writeValueAsString(message))));
    }

    private void broadcast(String matchId, Outbound frame) {
        for (var client : sessions.values()) {
            if (client.matchId.equals(matchId) && !client.live.offer(frame)) {
                client.stop(SLOW);
            }
        }
    }

    private Frame encode(BallEvent event, Long observedAt) {
        var message = new LinkedHashMap<>(event.row());
        message.put("type", "ball");
        // Historical rows have no trustworthy commit timestamp.
        if (observedAt != null) message.put("commitObservedAtMs", observedAt);
        // Queue both messages together so a notice cannot overtake the closing ball.
        TextMessage notice = event.leaderboardChanged()
                ? new TextMessage(json.writeValueAsString(Map.of("type", "leaderboard",
                        "match_id", event.matchId(), "after_seq", event.seq()))) : null;
        return new Frame(event.seq(), new TextMessage(json.writeValueAsString(message)), notice);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var client = sessions.get(session.getId());
        if (client != null) client.stop(null);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        var client = sessions.get(session.getId());
        if (client != null) client.stop(CloseStatus.SERVER_ERROR);
    }

    @PreDestroy
    void shutdown() {
        sessions.values().forEach(client -> client.stop(CloseStatus.GOING_AWAY));
    }

    private sealed interface Outbound permits Frame, Notice {}
    private record Frame(long seq, TextMessage message, TextMessage notice) implements Outbound {}
    private record Notice(TextMessage message) implements Outbound {}

    private final class Subscriber {
        private final WebSocketSession socket;
        private final String matchId;
        private final ArrayBlockingQueue<Outbound> live = new ArrayBlockingQueue<>(QUEUE_LIMIT);
        private final Thread worker = Thread.ofVirtual().name("ball-ws").unstarted(this::stream);
        private long cursor;

        Subscriber(WebSocketSession socket, String matchId, long since) {
            this.socket = socket;
            this.matchId = matchId;
            this.cursor = since;
        }

        private void stream() {
            try {
                long lastNotice = cursor;
                replayThrough(history.upperBound(matchId));
                // The same consumer drains buffered frames, then waits for live ones.
                // There is no separate "queue empty -> subscribe" window.
                while (!worker.isInterrupted()) {
                    Outbound item = live.take();
                    if (item instanceof Notice notice) {
                        // Chat and commentary never change the delivery replay cursor.
                        socket.sendMessage(notice.message());
                        continue;
                    }
                    Frame next = (Frame) item;
                    if (next.seq() > cursor) {
                        // Two after-commit callbacks can arrive out of order after releasing the lock.
                        if (next.seq() > cursor + 1) replayThrough(next.seq() - 1);
                        send(next);
                    }
                    // A ball may already have been replayed. Its live notice has a separate cursor.
                    if (next.notice() != null && next.seq() > lastNotice) {
                        socket.sendMessage(next.notice());
                        lastNotice = next.seq();
                    }
                }
            } catch (InterruptedException closed) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException failure) {
                log.warn("Ball stream {} failed", socket.getId(), failure);
                stop(CloseStatus.SERVER_ERROR);
            }
        }

        private void replayThrough(long upper) throws IOException, InterruptedException {
            while (cursor < upper) {
                var page = history.page(matchId, cursor, upper);
                if (page.isEmpty()) break;
                for (var ball : page) send(encode(ball, null));
            }
        }

        private void send(Frame frame) throws IOException, InterruptedException {
            if (worker.isInterrupted()) throw new InterruptedException();
            if (frame.seq() <= cursor) return;
            socket.sendMessage(frame.message());
            cursor = frame.seq();
        }

        private void stop(CloseStatus status) {
            if (!sessions.remove(socket.getId(), this)) return;
            worker.interrupt();
            // Even a socket close can block. Never do it on the commit thread.
            if (status != null) Thread.startVirtualThread(() -> {
                try {
                    socket.close(status);
                } catch (IOException alreadyClosed) {
                    log.debug("Could not close socket {}", socket.getId(), alreadyClosed);
                }
            });
        }
    }
}
