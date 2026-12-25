package com.krikbuzz.live;

import com.krikbuzz.live.ai.PlayerNameGrounder;
import com.krikbuzz.live.match.CricketTeamLineups;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PlayerNameGrounderTest {

    private static BallResponse ballWith(String batter, String nonStriker, String bowler, String dismissed) {
        return new BallResponse(
                10, 1, 1, 1, 4, "1.4",
                batter, nonStriker, bowler,
                0, 0, null, true, dismissed != null, dismissed != null ? "STUMPED" : null, dismissed,
                "template", Instant.now()
        );
    }

    @Test
    void rejectsMisspelledPlayerNamesIncludingSiddhharthAndTranspositions() {
        BallResponse ball = ballWith("Siddharth Kapoor", "Rohan Sharma", "Akash Choudhary", "Siddharth Kapoor");

        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Siddhharth Kapoor drives it straight to cover.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Sidharth Kapoor is out stumped off Akash Choudhary.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Siddhart defends solidly.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Sihddarth plays and misses.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Siddharrth steps down the track.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Shrama watches it sail through.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Choudary loops one outside off.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Rohann's shot finds the gap!", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "lowercase siddhharth still caught.", ball)).isTrue();
    }

    @Test
    void rejectsCapitalizedTyposOfShortFourAndThreeLetterNames() {
        BallResponse ball = ballWith("Dinesh Bhat", "Nikhil Rao", "Jasprit Gill", null);

        assertThat(PlayerNameGrounder.hasMisspelledPlayerName("Bhatt swings hard!", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName("Glil keeps it tight.", ball)).isTrue();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName("Raoo backs up quickly.", ball)).isTrue();
    }

    @Test
    void acceptsExactNamesPossessivesAndNormalCricketVocabulary() {
        BallResponse ball = ballWith("Siddharth Kapoor", "Dinesh Bhat", "Jasprit Gill", "Siddharth Kapoor");

        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Sharp glovework from the wicketkeeper, Siddharth Kapoor is stumped off Jasprit Gill!", ball))
                .isFalse();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "What a beat! That stayed low past Dinesh Bhat.", ball)).isFalse();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Will Jasprit Gill strike again? Siddharth's stay ends.", ball)).isFalse();
        assertThat(PlayerNameGrounder.hasMisspelledPlayerName(
                "Good green seam movement and clean swing.", ball)).isFalse();
    }

    @Test
    void hasNoFalsePositivesForAllLineupNamesUsedCorrectly() {
        Set<String> allPlayers = new LinkedHashSet<>();
        allPlayers.addAll(CricketTeamLineups.TEAM_ONE_BATTERS);
        allPlayers.addAll(CricketTeamLineups.TEAM_TWO_BATTERS);

        List<String> lines = List.of(
                "Dot ball, tight line outside off with no room.",
                "What a shot! Placed cleanly into the gap for a boundary.",
                "That beat the outside edge and the keeper collects safely.",
                "Will he swing across the line? Good pace and steady bounce.",
                "Sharp work behind the stumps by the wicketkeeper off the bowler."
        );
        for (String line : lines) {
            assertThat(PlayerNameGrounder.hasMisspelledPlayerName(line, allPlayers))
                    .as("Line should not be flagged: %s", line)
                    .isFalse();
        }
    }
}
