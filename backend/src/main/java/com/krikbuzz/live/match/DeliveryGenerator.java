package com.krikbuzz.live.match;

import java.util.Random;

/**
 * Generates realistic T20 ball outcomes including dots, singles, doubles, triples,
 * fours, sixes, wides, no-balls, byes, leg-byes, and wickets.
 */
public class DeliveryGenerator {

    private final Random random;

    public DeliveryGenerator() {
        this(new Random());
    }

    public DeliveryGenerator(Random random) {
        this.random = random;
    }

    public DeliveryOutcome nextOutcome(String batter, String nonStriker, String bowler) {
        int roll = random.nextInt(100);

        // Extras (~8%)
        if (roll < 3) {
            int wides = random.nextInt(10) == 0 ? 2 : 1;
            String text = wides == 1
                    ? "Wide ball down the leg side from " + bowler + "."
                    : "Wide and batters sneak an extra run!";
            return DeliveryOutcome.wide(wides, text);
        }
        if (roll < 5) {
            int nbBatRuns = switch (random.nextInt(5)) {
                case 0 -> 4;
                case 1 -> 1;
                case 2 -> 6;
                default -> 0;
            };
            String text = nbBatRuns == 0
                    ? "No-ball! " + bowler + " oversteps."
                    : "No-ball and " + batter + " cashes in for " + nbBatRuns + "!";
            return DeliveryOutcome.noBall(nbBatRuns, 1, text);
        }
        if (roll < 6) {
            int byes = random.nextInt(4) == 0 ? 2 : 1;
            return DeliveryOutcome.bye(byes, "Beats everyone, " + byes + " bye" + (byes > 1 ? "s" : "") + ".");
        }
        if (roll < 8) {
            int legByes = random.nextInt(4) == 0 ? 2 : 1;
            return DeliveryOutcome.legBye(legByes, "Off the pads, " + legByes + " leg bye" + (legByes > 1 ? "s" : "") + ".");
        }

        // Wickets (~6%)
        if (roll < 14) {
            return switch (random.nextInt(5)) {
                case 0 -> DeliveryOutcome.wicket("BOWLED", "WICKET! " + bowler + " cleans up " + batter + "!");
                case 1 -> DeliveryOutcome.wicket("CAUGHT", "WICKET! " + batter + " holes out off " + bowler + "!");
                case 2 -> DeliveryOutcome.wicket("LBW", "WICKET! Plumb in front, " + batter + " departs LBW.");
                case 3 -> DeliveryOutcome.wicket("STUMPED", "WICKET! Sharp glovework, " + batter + " is stumped!");
                default -> {
                    boolean outNonStriker = random.nextBoolean();
                    int completed = random.nextBoolean() ? 1 : 0;
                    String outName = outNonStriker ? nonStriker : batter;
                    yield DeliveryOutcome.runOut(
                            completed,
                            outNonStriker,
                            "WICKET! Direct hit — " + outName + " is run out!"
                    );
                }
            };
        }

        // Scoring shots (~86%)
        if (roll < 36) {
            return DeliveryOutcome.legalRuns(0, "Dot ball. Good line from " + bowler + ".");
        }
        if (roll < 68) {
            return DeliveryOutcome.legalRuns(1, batter + " rotates strike with a single.");
        }
        if (roll < 79) {
            return DeliveryOutcome.legalRuns(2, "Placed into the gap, they come back for two.");
        }
        if (roll < 81) {
            return DeliveryOutcome.legalRuns(3, "Superb timing into the deep, three runs taken.");
        }
        if (roll < 93) {
            return DeliveryOutcome.legalRuns(4, "FOUR! " + batter + " cracks it to the boundary.");
        }
        return DeliveryOutcome.legalRuns(6, "SIX! Huge strike by " + batter + " over the ropes!");
    }
}
