package com.krickbuzz.backend;

import java.util.List;

interface GenerationProvider {
    record Fact(long seq, String fact) {}
    record Line(long seq, String line) {}

    // Only server-constructed cricket facts cross this boundary.
    List<Line> generate(List<Fact> facts);

    class Failure extends RuntimeException {
        Failure(String code) {
            super(code);
        }
    }
}
