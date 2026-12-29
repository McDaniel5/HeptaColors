package com.heptacolors.app.model;

import java.util.Arrays;
import java.util.List;

/**
 * Mirrors the exact 10 seeded levels from backends/config/database.js.
 */
public class LevelInfo {
    public final int levelId;
    public final String name;
    public final int numSides;
    public final int timeLimit;

    public LevelInfo(int levelId, String name, int numSides, int timeLimit) {
        this.levelId = levelId;
        this.name = name;
        this.numSides = numSides;
        this.timeLimit = timeLimit;
    }

    @Override
    public String toString() {
        return name;
    }

    public static List<LevelInfo> allLevels() {
        return Arrays.asList(
                new LevelInfo(1, "Zen Mode (Triangle)", 3, 180),
                new LevelInfo(2, "Zen Mode (Square)", 4, 180),
                new LevelInfo(3, "Zen Mode (Pentagon)", 5, 180),
                new LevelInfo(4, "Zen Mode (Hexagon)", 6, 180),
                new LevelInfo(5, "Zen Mode (Heptagon)", 7, 180),
                new LevelInfo(6, "Zen Mode (Octagon)", 8, 180),
                new LevelInfo(7, "Zen Mode (Nonagon)", 9, 180),
                new LevelInfo(8, "Arcade Level 1 (Heptagon)", 7, 120),
                new LevelInfo(9, "Arcade Level 2 (Pentagon)", 5, 120),
                new LevelInfo(10, "Arcade Level 3 (Triangle)", 3, 120)
        );
    }

    public static LevelInfo findById(int levelId) {
        for (LevelInfo info : allLevels()) {
            if (info.levelId == levelId) return info;
        }
        return allLevels().get(0);
    }
}
