package com.krickbuzz.backend;

import java.math.BigDecimal;
import java.math.RoundingMode;

import com.fasterxml.jackson.annotation.JsonProperty;

record Scoreboard(@JsonProperty("match_id") String matchId, long seq,
                  @JsonProperty("demo_cycle") int demoCycle, int innings,
                  int runs, int wickets, @JsonProperty("legal_balls") int legalBalls) {

    @JsonProperty("overs")
    public String overs() {
        return legalBalls / 6 + "." + legalBalls % 6;
    }

    @JsonProperty("run_rate")
    public BigDecimal runRate() {
        if (legalBalls == 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(runs * 6L)
                .divide(BigDecimal.valueOf(legalBalls), 2, RoundingMode.HALF_UP);
    }
}
