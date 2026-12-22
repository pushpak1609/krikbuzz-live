package com.krikbuzz.live.match;

import java.util.List;

public final class CricketTeamLineups {

    public static final List<String> TEAM_ONE_BATTERS = List.of(
            "Rohan Sharma",
            "Aarav Mehta",
            "Dev Patel",
            "Surya Verma",
            "Ishan Nair",
            "Hardik Joshi",
            "Kunal Desai",
            "Jasprit Gill",
            "Arjun Kulkarni",
            "Nikhil Rao",
            "Siddharth Kapoor"
    );

    public static final List<String> TEAM_ONE_BOWLERS = List.of(
            "Jasprit Gill",
            "Arjun Kulkarni",
            "Hardik Joshi",
            "Nikhil Rao",
            "Siddharth Kapoor"
    );

    public static final List<String> TEAM_TWO_BATTERS = List.of(
            "Virat Menon",
            "Faf Singh",
            "Glenn Thakur",
            "Rajat Iyer",
            "Dinesh Bhat",
            "Mahipal Reddy",
            "Shreyas Gowda",
            "Kiran Rao",
            "Varun Shetty",
            "Mohammed Das",
            "Akash Choudhary"
    );

    public static final List<String> TEAM_TWO_BOWLERS = List.of(
            "Mohammed Das",
            "Varun Shetty",
            "Kiran Rao",
            "Akash Choudhary",
            "Glenn Thakur"
    );

    private CricketTeamLineups() {
    }

    public static List<String> battersForInnings(int innings) {
        return innings == 1 ? TEAM_ONE_BATTERS : TEAM_TWO_BATTERS;
    }

    public static List<String> bowlersForInnings(int innings) {
        return innings == 1 ? TEAM_TWO_BOWLERS : TEAM_ONE_BOWLERS;
    }
}
