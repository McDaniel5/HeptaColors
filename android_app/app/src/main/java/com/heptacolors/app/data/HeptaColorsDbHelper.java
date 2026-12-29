package com.heptacolors.app.data;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.heptacolors.app.model.LevelInfo;
import com.heptacolors.app.model.ScoreRecord;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Local offline-first SQLite database mirroring the existing hepta_colors.db schema
 * from backends/config/database.js. Stores and retrieves Android records strictly
 * using platform = 'android' so they never mix with webapp scores.
 */
public class HeptaColorsDbHelper extends SQLiteOpenHelper {
    public static final String DB_NAME = "hepta_colors.db";
    public static final int DB_VERSION = 1;
    public static final String PLATFORM_ANDROID = "android";

    private static final String TABLE_USERS = "users";
    private static final String TABLE_LEVELS = "levels";
    private static final String TABLE_SCORES = "scores";

    private static HeptaColorsDbHelper instance;

    public static synchronized HeptaColorsDbHelper getInstance(Context context) {
        if (instance == null) {
            instance = new HeptaColorsDbHelper(context.getApplicationContext());
        }
        return instance;
    }

    private HeptaColorsDbHelper(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE IF NOT EXISTS " + TABLE_USERS + " ("
                        + "user_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + "name TEXT NOT NULL, "
                        + "email TEXT UNIQUE NOT NULL, "
                        + "password_hash TEXT NOT NULL"
                        + ")"
        );

        db.execSQL(
                "CREATE TABLE IF NOT EXISTS " + TABLE_LEVELS + " ("
                        + "level_id INTEGER PRIMARY KEY, "
                        + "name TEXT NOT NULL UNIQUE, "
                        + "num_sides INTEGER NOT NULL, "
                        + "time_limit INTEGER NOT NULL"
                        + ")"
        );

        db.execSQL(
                "CREATE TABLE IF NOT EXISTS " + TABLE_SCORES + " ("
                        + "score_id INTEGER PRIMARY KEY AUTOINCREMENT, "
                        + "user_id INTEGER NOT NULL DEFAULT 0, "
                        + "user_name TEXT NOT NULL, "
                        + "level_id INTEGER NOT NULL, "
                        + "points INTEGER NOT NULL, "
                        + "time_sec REAL NOT NULL, "
                        + "platform TEXT NOT NULL CHECK(platform IN ('webapp', 'android')), "
                        + "created_at TEXT NOT NULL, "
                        + "synced INTEGER NOT NULL DEFAULT 0, "
                        + "FOREIGN KEY (level_id) REFERENCES " + TABLE_LEVELS + "(level_id)"
                        + ")"
        );

        for (LevelInfo lvl : LevelInfo.allLevels()) {
            ContentValues cv = new ContentValues();
            cv.put("level_id", lvl.levelId);
            cv.put("name", lvl.name);
            cv.put("num_sides", lvl.numSides);
            cv.put("time_limit", lvl.timeLimit);
            db.insertWithOnConflict(TABLE_LEVELS, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
        }
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Preserve player records on future schema migrations
    }

    public long insertScore(int userId, String userName, int levelId, int points, double timeSec, boolean synced) {
        SQLiteDatabase db = getWritableDatabase();
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());

        ContentValues cv = new ContentValues();
        cv.put("user_id", userId);
        cv.put("user_name", userName == null || userName.trim().isEmpty() ? "Offline Player" : userName.trim());
        cv.put("level_id", levelId);
        cv.put("points", Math.max(0, points));
        cv.put("time_sec", Math.max(0, timeSec));
        cv.put("platform", PLATFORM_ANDROID);
        cv.put("created_at", now);
        cv.put("synced", synced ? 1 : 0);

        return db.insert(TABLE_SCORES, null, cv);
    }

    public void markScoreSynced(long scoreId) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("synced", 1);
        db.update(TABLE_SCORES, cv, "score_id = ?", new String[]{String.valueOf(scoreId)});
    }

    public List<ScoreRecord> getUnsyncedScores() {
        List<ScoreRecord> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT s.score_id, s.user_id, s.user_name, s.level_id, l.name, l.num_sides, "
                + "s.points, s.time_sec, s.platform, s.created_at, s.synced "
                + "FROM " + TABLE_SCORES + " s "
                + "JOIN " + TABLE_LEVELS + " l ON s.level_id = l.level_id "
                + "WHERE s.platform = 'android' AND s.synced = 0 "
                + "ORDER BY s.score_id ASC";
        try (Cursor c = db.rawQuery(sql, null)) {
            while (c.moveToNext()) {
                list.add(readScore(c));
            }
        }
        return list;
    }

    public Map<Integer, List<ScoreRecord>> getUserScoresGroupedByLevel(String userName) {
        Map<Integer, List<ScoreRecord>> grouped = new LinkedHashMap<>();
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT s.score_id, s.user_id, s.user_name, s.level_id, l.name, l.num_sides, "
                + "s.points, s.time_sec, s.platform, s.created_at, s.synced "
                + "FROM " + TABLE_SCORES + " s "
                + "JOIN " + TABLE_LEVELS + " l ON s.level_id = l.level_id "
                + "WHERE s.platform = 'android' AND LOWER(s.user_name) = LOWER(?) "
                + "ORDER BY s.level_id ASC, s.points DESC, s.time_sec ASC";
        try (Cursor c = db.rawQuery(sql, new String[]{userName})) {
            while (c.moveToNext()) {
                ScoreRecord rec = readScore(c);
                grouped.computeIfAbsent(rec.levelId, k -> new ArrayList<>()).add(rec);
            }
        }
        return grouped;
    }

    public List<ScoreRecord> getLeaderboardForLevel(int levelId, int limit) {
        List<ScoreRecord> list = new ArrayList<>();
        SQLiteDatabase db = getReadableDatabase();
        String sql = "SELECT s.score_id, s.user_id, s.user_name, s.level_id, l.name, l.num_sides, "
                + "s.points, s.time_sec, s.platform, s.created_at, s.synced "
                + "FROM " + TABLE_SCORES + " s "
                + "JOIN " + TABLE_LEVELS + " l ON s.level_id = l.level_id "
                + "WHERE s.platform = 'android' AND s.level_id = ? "
                + "ORDER BY s.points DESC, s.time_sec ASC "
                + "LIMIT ?";
        try (Cursor c = db.rawQuery(sql, new String[]{String.valueOf(levelId), String.valueOf(Math.max(1, Math.min(100, limit)))})) {
            while (c.moveToNext()) {
                list.add(readScore(c));
            }
        }
        return list;
    }

    private ScoreRecord readScore(Cursor c) {
        return new ScoreRecord(
                c.getLong(0),
                c.getInt(1),
                c.getString(2),
                c.getInt(3),
                c.getString(4),
                c.getInt(5),
                c.getInt(6),
                c.getDouble(7),
                c.getString(8),
                c.getString(9),
                c.getInt(10) == 1
        );
    }
}
