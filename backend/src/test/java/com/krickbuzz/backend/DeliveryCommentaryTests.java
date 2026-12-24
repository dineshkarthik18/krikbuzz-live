package com.krickbuzz.backend;

import java.util.Map;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryCommentaryTests {
    @Test
    void rendersStoredRunsAndExtrasIndividually() {
        assertThat(DeliveryCommentary.describe(2, 4, 0, 1, 2, 1, false))
                .isEqualTo("Batter 2 scores 4 runs. 1 no-ball extra. 2 byes. 1 leg-bye.");
        assertThat(DeliveryCommentary.describe(1, 0, 2, 0, 0, 0, false)).isEqualTo("2 wides.");
    }

    @Test
    void distinguishesDotsAndWicketsWithoutGuessingTheDismissal() {
        assertThat(DeliveryCommentary.describe(4, 0, 0, 0, 0, 0, false)).isEqualTo("Dot ball for batter 4.");
        assertThat(DeliveryCommentary.describe(4, 0, 0, 0, 0, 0, true)).isEqualTo("A wicket falls.");
        assertThat(DeliveryCommentary.describe(4, 1, 0, 0, 0, 0, false)).isEqualTo("Batter 4 scores 1 run.");
    }

    @Test
    void enrichesThePayloadWithoutMutatingTheStoredFacts() {
        Map<String, Object> ball = Map.of("seq", 14L, "batter_id", 2, "bat_runs", 0,
                "wide_runs", 0, "no_ball_runs", 1, "bye_runs", 0, "leg_bye_runs", 0, "is_wicket", false);
        assertThat(DeliveryCommentary.enrich(ball))
                .containsAllEntriesOf(ball).containsEntry("automated_commentary", "1 no-ball extra.");
        assertThat(ball).doesNotContainKey("automated_commentary");
    }
}
