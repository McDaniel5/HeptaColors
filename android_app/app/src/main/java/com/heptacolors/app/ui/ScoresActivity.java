package com.heptacolors.app.ui;

import android.graphics.Color;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.heptacolors.app.R;
import com.heptacolors.app.data.ScoreRepository;
import com.heptacolors.app.model.LevelInfo;
import com.heptacolors.app.model.ScoreRecord;
import com.heptacolors.app.model.UserSession;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Displays personal scores grouped by level from hepta_colors.db (platform = 'android')
 * or GET /api/scores/android/{user} when connected.
 */
public class ScoresActivity extends BaseActivity {
    private TextView tvStatus;
    private LinearLayout scoresContainer;
    private ScoreRepository repo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_scores);
        bindNavbar(R.id.navScores);

        tvStatus = findViewById(R.id.tvScoresStatus);
        scoresContainer = findViewById(R.id.scoresContainer);
        repo = new ScoreRepository(this);

        findViewById(R.id.btnLoadScores).setOnClickListener(v -> loadScores());
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncAuthUi();
        loadScores();
    }

    @Override
    protected void onAuthChanged() {
        loadScores();
    }

    private void loadScores() {
        UserSession active = session.getSession();
        String playerName = session.getEffectivePlayerName();
        tvStatus.setText(active != null
                ? "Signed in as " + active.name + " #" + active.userId + " · hepta_colors.db (platform = android)"
                : "Offline ready (" + playerName + ") · hepta_colors.db (platform = android)");

        scoresContainer.removeAllViews();
        new Thread(() -> {
            Map<Integer, List<ScoreRecord>> grouped = repo.loadPersonalScores(active != null);
            runOnUiThread(() -> renderGroupedScores(grouped, playerName));
        }).start();
    }

    private void renderGroupedScores(Map<Integer, List<ScoreRecord>> grouped, String playerName) {
        scoresContainer.removeAllViews();
        if (grouped.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No android scores recorded yet for " + playerName + ". Finish a Zen or Arcade level to record one!");
            empty.setTextColor(Color.parseColor("#A1A1AA"));
            empty.setTextSize(14f);
            scoresContainer.addView(empty);
            return;
        }

        for (Map.Entry<Integer, List<ScoreRecord>> entry : grouped.entrySet()) {
            LevelInfo info = LevelInfo.findById(entry.getKey());
            TextView header = new TextView(this);
            header.setText(String.format(Locale.US, "%s (ID: %d, %d sides)", info.name, info.levelId, info.numSides));
            header.setTextColor(Color.parseColor("#00FFE1"));
            header.setTextSize(15f);
            header.setPadding(0, 18, 0, 8);
            scoresContainer.addView(header);

            for (ScoreRecord r : entry.getValue()) {
                TextView row = new TextView(this);
                String syncLabel = r.synced ? "synced" : "offline";
                row.setText(String.format(Locale.US, "%d pts  ·  %.0fs  ·  %s  (%s)", r.points, r.timeSec, r.createdAt, syncLabel));
                row.setTextColor(Color.WHITE);
                row.setTextSize(13f);
                row.setBackgroundColor(Color.parseColor("#6618181B"));
                row.setPadding(16, 12, 16, 12);
                scoresContainer.addView(row);
            }
        }
    }
}
