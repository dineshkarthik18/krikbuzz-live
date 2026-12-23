package com.krickbuzz.backend;

@FunctionalInterface
interface ModerationProvider {
    enum Decision { ALLOW, BLOCK, UNAVAILABLE }

    Decision moderate(String text);
}
