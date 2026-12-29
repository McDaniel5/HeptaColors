package com.heptacolors.app.ui;

import android.graphics.Color;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import com.heptacolors.app.R;
import com.heptacolors.app.data.ScoreRepository;
import com.heptacolors.app.model.LevelInfo;
import com.heptacolors.app.model.ScoreRecord;
import com.heptacolors.app.model.UserSession;

import java.util.List;
import java.util.Locale;

/**
 * Displays the single-level Android leaderboard (platform = 'android')
 * from local SQLite when offline, or GET /api/scores/android when connected.
 */
public class LeaderboardActivity extends BaseActivity {
    private Spinner spinnerLevel;
    private EditText etLimit;
    private TextView tvStatus;
    private LinearLayout container;
    private ScoreRepository repo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_leaderboard);
        bindNavbar(R.id.navList);

        spinnerLevel = findViewById(R.id.spinnerLevel);
        etLimit = findViewById(R.id.etLimit);
        tvStatus = findViewById(R.id.tvLeaderStatus);
        container = findViewById(R.id.leaderboardContainer);
        repo = new ScoreRepository(this);

        ArrayAdapter<LevelInfo> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, LevelInfo.allLevels());
        spinnerLevel.setAdapter(adapter);
        spinnerLevel.setSelection(6); // Default Zen Mode (Nonagon)

        findViewById(R.id.btnLoadLeaderboard).setOnClickListener(v -> loadLeaderboard());
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
        loadLeaderboard();
    }

    @Override
    protected void onAuthChanged() {
        loadLeaderboard();
    }

    private void loadLeaderboard() {
        LevelInfo level = (LevelInfo) spinnerLevel.getSelectedItem();
        if (level == null) return;
        int limit = 25;
        try {
            limit = Math.max(1, Math.min(100, Integer.parseInt(etLimit.getText().toString().trim())));
        } catch (Exception ignored) {
        }
        UserSession active = session.getSession();
        tvStatus.setText(active != null
                ? "Signed in as " + active.name + " #" + active.userId + " · hepta_colors.db (platform = android)"
                : "Offline ready (" + session.getEffectivePlayerName() + ") · hepta_colors.db (platform = android)");

        final int fLimit = limit;
        container.removeAllViews();
        new Thread(() -> {
            List<ScoreRecord> rows = repo.loadLeaderboard(level.levelId, fLimit, active != null);
            runOnUiThread(() -> renderRows(level, rows));
        }).start();
    }

    private void renderRows(LevelInfo level, List<ScoreRecord> rows) {
        container.removeAllViews();
        if (rows.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No android scores found for " + level.name + ".");
            empty.setTextColor(Color.parseColor("#A1A1AA"));
            empty.setTextSize(14f);
            container.addView(empty);
            return;
        }

        int rank = 1;
        for (ScoreRecord r : rows) {
            TextView tv = new TextView(this);
            tv.setText(String.format(Locale.US, "#%d  %s #%d  ·  %d pts  ·  %.0fs  ·  %s",
                    rank++, r.userName, r.userId, r.points, r.timeSec, r.createdAt));
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(13f);
            tv.setBackgroundColor(rank % 2 == 0 ? Color.parseColor("#6618181B") : Color.parseColor("#4427272A"));
            tv.setPadding(16, 14, 16, 14);
            container.addView(tv);
        }
    }
}
