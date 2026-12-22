package com.krikbuzz.live.match;

public record DeliveryOutcome(
        int runs,
        int extras,
        String extraType,
        boolean wicket,
        String wicketType,
        boolean dismissedNonStriker,
        String commentary
) {
    public boolean isLegal() {
        return !"WIDE".equals(extraType) && !"NO_BALL".equals(extraType);
    }

    public static DeliveryOutcome legalRuns(int runs, String commentary) {
        return new DeliveryOutcome(runs, 0, null, false, null, false, commentary);
    }

    public static DeliveryOutcome wide(int extras, String commentary) {
        return new DeliveryOutcome(0, extras, "WIDE", false, null, false, commentary);
    }

    public static DeliveryOutcome noBall(int batterRuns, int extraRuns, String commentary) {
        return new DeliveryOutcome(batterRuns, extraRuns, "NO_BALL", false, null, false, commentary);
    }

    public static DeliveryOutcome bye(int extras, String commentary) {
        return new DeliveryOutcome(0, extras, "BYE", false, null, false, commentary);
    }

    public static DeliveryOutcome legBye(int extras, String commentary) {
        return new DeliveryOutcome(0, extras, "LEG_BYE", false, null, false, commentary);
    }

    public static DeliveryOutcome wicket(String wicketType, String commentary) {
        return new DeliveryOutcome(0, 0, null, true, wicketType, false, commentary);
    }

    public static DeliveryOutcome runOut(int runsCompleted, boolean dismissedNonStriker, String commentary) {
        return new DeliveryOutcome(runsCompleted, 0, null, true, "RUN_OUT", dismissedNonStriker, commentary);
    }

    public static DeliveryOutcome runOutOnNoBall(int batterRuns, boolean dismissedNonStriker, String commentary) {
        return new DeliveryOutcome(batterRuns, 1, "NO_BALL", true, "RUN_OUT", dismissedNonStriker, commentary);
    }
}
