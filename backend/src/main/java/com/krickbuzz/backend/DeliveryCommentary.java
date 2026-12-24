package com.krickbuzz.backend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Renders only facts recorded for a delivery. */
final class DeliveryCommentary {
    private DeliveryCommentary() {}

    static Map<String, Object> enrich(Map<String, Object> ball) {
        var result = new LinkedHashMap<>(ball);
        result.put("automated_commentary", describe(
                number(ball, "batter_id"), number(ball, "bat_runs"), number(ball, "wide_runs"),
                number(ball, "no_ball_runs"), number(ball, "bye_runs"), number(ball, "leg_bye_runs"),
                Boolean.TRUE.equals(ball.get("is_wicket"))));
        return result;
    }

    private static int number(Map<String, Object> ball, String field) {
        return ((Number) ball.get(field)).intValue();
    }

    static String describe(int batter, int runs, int wides, int noBalls, int byes, int legByes, boolean wicket) {
        var parts = new ArrayList<String>();
        if (runs > 0) parts.add("Batter " + batter + " scores " + runs + (runs == 1 ? " run." : " runs."));
        addExtra(parts, wides, "wide");
        addExtra(parts, noBalls, "no-ball extra");
        addExtra(parts, byes, "bye");
        addExtra(parts, legByes, "leg-bye");
        if (wicket) parts.add("A wicket falls.");
        return parts.isEmpty() ? "Dot ball for batter " + batter + "." : String.join(" ", parts);
    }

    private static void addExtra(List<String> parts, int count, String kind) {
        if (count > 0) parts.add(count + " " + kind + (count == 1 ? "." : "s."));
    }
}
