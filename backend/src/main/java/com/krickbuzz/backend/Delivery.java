package com.krickbuzz.backend;

import java.util.concurrent.ThreadLocalRandom;

record Delivery(int batRuns, int wideRuns, int noBallRuns, boolean wicket) {
    static Delivery random() {
        // Weight ordinary dots and singles more heavily than extras or boundaries.
        return switch (ThreadLocalRandom.current().nextInt(20)) {
            case 0 -> new Delivery(0, 1, 0, false);
            case 1 -> new Delivery(0, 0, 1, false);
            case 2 -> new Delivery(0, 0, 0, true);
            case 3 -> new Delivery(6, 0, 0, false);
            case 4, 5 -> new Delivery(4, 0, 0, false);
            case 6, 7 -> new Delivery(2, 0, 0, false);
            case 8, 9, 10, 11, 12 -> new Delivery(0, 0, 0, false);
            default -> new Delivery(1, 0, 0, false);
        };
    }
}
