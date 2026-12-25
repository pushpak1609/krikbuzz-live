package com.krikbuzz.live.prediction;

import java.util.Arrays;
import java.util.List;

/**
 * Run-total buckets for an over.
 * Ordered as: "0-5" (index 0), "6-10" (index 1), "11+" (index 2).
 * "Next" bucket means neighbouring bucket (|indexA - indexB| == 1).
 */
public enum PredictionBucket {
    LOW("0-5", 0),
    MEDIUM("6-10", 1),
    HIGH("11+", 2);

    public static final int EXACT_POINTS = 10;
    public static final int NEIGHBOUR_POINTS = 3;
    public static final int MISS_POINTS = 0;

    private final String label;
    private final int order;

    PredictionBucket(String label, int order) {
        this.label = label;
        this.order = order;
    }

    public String label() {
        return label;
    }

    public int order() {
        return order;
    }

    public static PredictionBucket fromLabel(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("bucket must be one of: 0-5, 6-10, 11+");
        }
        return Arrays.stream(values())
                .filter(b -> b.label.equals(raw))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("bucket must be one of: 0-5, 6-10, 11+"));
    }

    public static PredictionBucket forRuns(int totalRuns) {
        if (totalRuns <= 5) {
            return LOW;
        }
        if (totalRuns <= 10) {
            return MEDIUM;
        }
        return HIGH;
    }

    public int scoreAgainst(PredictionBucket actual) {
        int distance = Math.abs(this.order - actual.order);
        if (distance == 0) {
            return EXACT_POINTS;
        }
        if (distance == 1) {
            return NEIGHBOUR_POINTS;
        }
        return MISS_POINTS;
    }

    public static List<String> labels() {
        return List.of(LOW.label, MEDIUM.label, HIGH.label);
    }
}
