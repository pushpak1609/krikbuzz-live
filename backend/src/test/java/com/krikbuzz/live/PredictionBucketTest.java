package com.krikbuzz.live;

import com.krikbuzz.live.prediction.PredictionBucket;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PredictionBucketTest {

    @Test
    void mapsRunsToBucketsCorrectly() {
        assertThat(PredictionBucket.forRuns(0)).isEqualTo(PredictionBucket.LOW);
        assertThat(PredictionBucket.forRuns(5)).isEqualTo(PredictionBucket.LOW);
        assertThat(PredictionBucket.forRuns(6)).isEqualTo(PredictionBucket.MEDIUM);
        assertThat(PredictionBucket.forRuns(10)).isEqualTo(PredictionBucket.MEDIUM);
        assertThat(PredictionBucket.forRuns(11)).isEqualTo(PredictionBucket.HIGH);
        assertThat(PredictionBucket.forRuns(24)).isEqualTo(PredictionBucket.HIGH);
    }

    @Test
    void scoresExactAndNeighbouringBucketsProperly() {
        // Exact matches -> 10
        assertThat(PredictionBucket.LOW.scoreAgainst(PredictionBucket.LOW)).isEqualTo(10);
        assertThat(PredictionBucket.MEDIUM.scoreAgainst(PredictionBucket.MEDIUM)).isEqualTo(10);
        assertThat(PredictionBucket.HIGH.scoreAgainst(PredictionBucket.HIGH)).isEqualTo(10);

        // Neighbouring ("next") matches -> 3
        assertThat(PredictionBucket.LOW.scoreAgainst(PredictionBucket.MEDIUM)).isEqualTo(3);
        assertThat(PredictionBucket.MEDIUM.scoreAgainst(PredictionBucket.LOW)).isEqualTo(3);
        assertThat(PredictionBucket.MEDIUM.scoreAgainst(PredictionBucket.HIGH)).isEqualTo(3);
        assertThat(PredictionBucket.HIGH.scoreAgainst(PredictionBucket.MEDIUM)).isEqualTo(3);

        // Opposite ends (distance 2) -> 0
        assertThat(PredictionBucket.LOW.scoreAgainst(PredictionBucket.HIGH)).isEqualTo(0);
        assertThat(PredictionBucket.HIGH.scoreAgainst(PredictionBucket.LOW)).isEqualTo(0);
    }

    @Test
    void parsesValidLabelsAndRejectsInvalidOnes() {
        assertThat(PredictionBucket.fromLabel("0-5")).isEqualTo(PredictionBucket.LOW);
        assertThat(PredictionBucket.fromLabel("6-10")).isEqualTo(PredictionBucket.MEDIUM);
        assertThat(PredictionBucket.fromLabel("11+")).isEqualTo(PredictionBucket.HIGH);

        assertThatThrownBy(() -> PredictionBucket.fromLabel("0-6"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PredictionBucket.fromLabel("10+"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PredictionBucket.fromLabel(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PredictionBucket.fromLabel(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
