package com.heptacolors.app.model;

/**
 * Score entry stored exclusively under platform = "android" in local SQLite
 * and synced with the backend /api/scores/android endpoints.
 */
public class ScoreRecord {
    public final long scoreId;
    public final int userId;
    public final String userName;
    public final int levelId;
    public final String levelMode;
    public final int numSides;
    public final int points;
    public final double timeSec;
    public final String platform;
    public final String createdAt;
    public final boolean synced;

    public ScoreRecord(
            long scoreId,
            int userId,
            String userName,
            int levelId,
            String levelMode,
            int numSides,
            int points,
            double timeSec,
            String platform,
            String createdAt,
            boolean synced
    ) {
        this.scoreId = scoreId;
        this.userId = userId;
        this.userName = userName;
        this.levelId = levelId;
        this.levelMode = levelMode;
        this.numSides = numSides;
        this.points = points;
        this.timeSec = timeSec;
        this.platform = platform;
        this.createdAt = createdAt;
        this.synced = synced;
    }
}
