package com.heptacolors.app.data;

import android.content.Context;

import com.heptacolors.app.model.ScoreRecord;
import com.heptacolors.app.model.UserSession;
import com.heptacolors.app.network.ApiClient;

import java.util.List;
import java.util.Map;

/**
 * Coordinates offline SQLite storage (hepta_colors.db, platform = 'android')
 * with optional remote sync to /api/scores/android.
 */
public class ScoreRepository {
    private final HeptaColorsDbHelper db;
    private final SessionManager session;
    private final ApiClient api;

    public ScoreRepository(Context context) {
        this.db = HeptaColorsDbHelper.getInstance(context);
        this.session = new SessionManager(context);
        this.api = new ApiClient(this.session);
    }

    /**
     * Always saves immediately into local Android SQLite so scores work offline.
     * Attempts background upload to POST /api/scores with platform="android".
     */
    public void recordScore(int levelId, int points, double timeSec, Runnable onDone) {
        String name = session.getEffectivePlayerName();
        int userId = session.getEffectiveUserId();
        long localId = db.insertScore(userId, name, levelId, points, timeSec, false);

        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) {
            if (onDone != null) onDone.run();
            return;
        }

        new Thread(() -> {
            try {
                boolean ok = api.submitAndroidScore(levelId, points, timeSec);
                if (ok && localId > 0) {
                    db.markScoreSynced(localId);
                }
            } catch (Exception ignored) {
                // Remains queued with synced=0 in local SQLite for later sync
            }
            if (onDone != null) onDone.run();
        }).start();
    }

    public int syncPendingScores() {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) return 0;

        int syncedCount = 0;
        for (ScoreRecord rec : db.getUnsyncedScores()) {
            try {
                if (api.submitAndroidScore(rec.levelId, rec.points, rec.timeSec)) {
                    db.markScoreSynced(rec.scoreId);
                    syncedCount++;
                }
            } catch (Exception ignored) {
                break;
            }
        }
        return syncedCount;
    }

    public Map<Integer, List<ScoreRecord>> loadPersonalScores(boolean preferRemote) {
        UserSession active = session.getSession();
        if (preferRemote && active != null && active.isOnlineAuthenticated()) {
            try {
                return api.fetchAndroidUserScores(active.userId);
            } catch (Exception ignored) {
                // Graceful offline fallback
            }
        }
        return db.getUserScoresGroupedByLevel(session.getEffectivePlayerName());
    }

    public List<ScoreRecord> loadLeaderboard(int levelId, int limit, boolean preferRemote) {
        UserSession active = session.getSession();
        if (preferRemote && active != null && active.isOnlineAuthenticated()) {
            try {
                return api.fetchAndroidLeaderboard(levelId, limit);
            } catch (Exception ignored) {
                // Graceful offline fallback
            }
        }
        return db.getLeaderboardForLevel(levelId, limit);
    }
}
