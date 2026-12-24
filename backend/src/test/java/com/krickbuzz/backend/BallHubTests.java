package com.krickbuzz.backend;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BallHubTests {
    @Autowired BallHub hub;
    @Autowired ObjectMapper json;
    @Autowired MatchService matches;
    @Autowired MatchController controller;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactions;

    @Test
    void commit44WhileReplaying41Through43() throws Exception {
        // The replay worker needs committed rows on another connection. Own a private
        // match for this test and remove only its fixtures, never the demo's history.
        String id = "ws-fixture-" + UUID.randomUUID();
        var fan = new Fan(id, 40, true);
        transactions.executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO matches VALUES (?, 'A', 'B')", id);
            jdbc.update("""
                    INSERT INTO balls (match_id, seq, demo_cycle, innings, over_no, ball_no,
                                       batter_id, non_striker_id)
                    SELECT ?, n, 1, 1, (n-1)/6, (n-1)%6+1, 1, 2 FROM generate_series(1,43) n
                    """, id);
        });
        try {
            hub.afterConnectionEstablished(fan.socket);
            fan.awaitBlockedSend(); // Upper bound is 43. The socket has not finished sending 41.
            transactions.executeWithoutResult(tx -> {
                matches.append(id, new Delivery(4, 0, 0, false));
                tx.setRollbackOnly();
            });
            matches.append(id, new Delivery(0, 1, 0, false)); // Committed 44 is a wide.
            fan.release.countDown();
            var replayed = fan.next();
            assertThat(replayed.get("seq").asLong()).isEqualTo(41);
            assertThat(replayed.get("automated_commentary").asString()).isEqualTo("Dot ball for batter 1.");
            fan.expect(42, 43);
            var fourth = fan.next();
            assertThat(fourth.get("seq").asLong()).isEqualTo(44);
            assertThat(fourth.get("wide_runs").asInt()).isOne();
            assertThat(fourth.get("automated_commentary").asString()).isEqualTo("1 wide.");
            assertThat(fourth.get("is_legal").asBoolean()).isFalse();
            assertThat(fourth.has("commitObservedAtMs")).isTrue();
            assertThat(json.valueToTree(controller.getBalls(id, 43)).path("balls").get(0)
                    .path("automated_commentary").asString()).isEqualTo("1 wide.");
            matches.append(id, new Delivery(1, 0, 0, false));
            fan.expect(45);
            assertThat(fan.maxConcurrent.get()).isOne();
        } finally {
            fan.release.countDown();
            hub.afterConnectionClosed(fan.socket, CloseStatus.NORMAL);
            transactions.executeWithoutResult(tx -> {
                jdbc.update("DELETE FROM balls WHERE match_id = ?", id);
                jdbc.update("DELETE FROM matches WHERE id = ?", id);
            });
        }
    }

    @Test
    void registrationPrecedesBoundAndOverlappingFramesAreDeduplicated() throws Exception {
        var history = mock(BallHistory.class);
        var local = new BallHub(history, json);
        var fan = new Fan("red", 40, false);
        when(history.upperBound("red")).thenAnswer(call -> {
            local.committed(ball("red", 44)); // Included in both replay and queue.
            local.committed(ball("blue", 45)); // Must not advance red's cursor.
            local.committed(ball("red", 45)); // Already buffered when upperBound returns.
            return 44L;
        });
        when(history.page("red", 40, 44)).thenReturn(List.of(ball("red", 41), ball("red", 42)));
        when(history.page("red", 42, 44)).thenReturn(List.of(ball("red", 43), ball("red", 44)));
        try {
            local.afterConnectionEstablished(fan.socket);
            fan.expect(41, 42, 43, 44, 45);
            local.committed(ball("red", 44));
            local.committed(ball("red", 46));
            fan.expect(46);
        } finally {
            local.shutdown();
        }
    }

    @Test
    void replayedClosingBallStillGetsOneLiveLeaderboardNotice() throws Exception {
        var history = mock(BallHistory.class);
        var local = new BallHub(history, json);
        var fan = new Fan("red", 43, false);
        var closing = new BallEvent(ball("red", 44).row(), true);
        when(history.upperBound("red")).thenAnswer(call -> {
            local.committed(closing);
            local.committed(closing);
            local.committed(new BallEvent(ball("blue", 45).row(), true));
            local.committed(ball("red", 45));
            return 44L;
        });
        when(history.page("red", 43, 44)).thenReturn(List.of(ball("red", 44)));
        try {
            local.afterConnectionEstablished(fan.socket);
            fan.expect(44);
            assertThat(fan.frames.poll(5, TimeUnit.SECONDS)).isEqualTo(json.readTree("""
                    {"type":"leaderboard","match_id":"red","after_seq":44}
                    """));
            fan.expect(45);
        } finally {
            local.shutdown();
        }
    }

    @Test
    void stalledFanIsDisconnectedWithoutBlockingOtherFans() throws Exception {
        var local = new BallHub(mock(BallHistory.class), json);
        var slow = new Fan("red", 0, true);
        var fast = new Fan("red", 0, false);
        try {
            local.afterConnectionEstablished(slow.socket);
            local.afterConnectionEstablished(fast.socket);
            local.committed(ball("red", 1));
            slow.awaitBlockedSend();
            fast.expect(1);
            for (int seq = 2; seq <= BallHub.QUEUE_LIMIT + 3; seq++) {
                local.committed(ball("red", seq));
                fast.expect(seq);
            }
            assertThat(slow.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1013);
            assertThat(fast.closed).isEmpty();
        } finally {
            slow.release.countDown();
            local.shutdown();
        }
    }

    private BallEvent ball(String id, long seq) {
        return new BallEvent(Map.of("match_id", id, "seq", seq));
    }

    private class Fan {
        final WebSocketSession socket = mock(WebSocketSession.class);
        final CountDownLatch sending = new CountDownLatch(1);
        final CountDownLatch release;
        final LinkedBlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();
        final AtomicInteger concurrent = new AtomicInteger();
        final AtomicInteger maxConcurrent = new AtomicInteger();
        final String matchId;

        Fan(String matchId, long since, boolean block) throws Exception {
            this.matchId = matchId;
            release = new CountDownLatch(block ? 1 : 0);
            when(socket.getId()).thenReturn(UUID.randomUUID().toString());
            when(socket.getUri()).thenReturn(URI.create("ws://localhost/ws?matchId=" + matchId + "&since=" + since));
            doAnswer(call -> {
                maxConcurrent.accumulateAndGet(concurrent.incrementAndGet(), Math::max);
                try {
                    sending.countDown();
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Send blocked too long");
                    TextMessage frame = call.getArgument(0);
                    frames.add(json.readTree(frame.getPayload()));
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                } finally {
                    concurrent.decrementAndGet();
                }
                return null;
            }).when(socket).sendMessage(any());
            doAnswer(call -> {
                closed.add(call.getArgument(0));
                return null;
            }).when(socket).close(any());
        }

        void awaitBlockedSend() throws InterruptedException {
            assertThat(sending.await(5, TimeUnit.SECONDS)).isTrue();
        }

        JsonNode next() throws InterruptedException {
            var message = frames.poll(5, TimeUnit.SECONDS);
            assertThat(message).isNotNull();
            assertThat(message.get("type").asString()).isEqualTo("ball");
            assertThat(message.get("match_id").asString()).isEqualTo(matchId);
            assertThat(message.get("seq").isIntegralNumber()).isTrue();
            return message;
        }

        void expect(long... expected) throws InterruptedException {
            for (long seq : expected) assertThat(next().get("seq").asLong()).isEqualTo(seq);
        }
    }
}
