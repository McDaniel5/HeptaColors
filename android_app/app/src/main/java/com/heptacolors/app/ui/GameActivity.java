package com.heptacolors.app.ui;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.heptacolors.app.R;
import com.heptacolors.app.data.ScoreRepository;
import com.heptacolors.app.data.SessionManager;
import com.heptacolors.app.game.FullScreenGameView;
import com.heptacolors.app.game.SoundManager;
import com.heptacolors.app.network.ApiClient;
import com.heptacolors.app.network.CompetitiveSocketClient;

import org.json.JSONObject;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Hosts the full-screen edge-to-edge HeptaColors canvas in sticky immersive mode.
 */
public class GameActivity extends AppCompatActivity implements FullScreenGameView.GameListener, SensorEventListener {
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_SIDES = "sides";
    public static final String EXTRA_ARCADE_LEVEL = "arcade_level";
    public static final String EXTRA_ROOM_CODE = "room_code";

    private FullScreenGameView gameView;
    private View pauseOverlay;
    private View gameOverOverlay;
    private View snapshotBar;
    private View dpadContainer;
    private Button btnTouchMode;
    private Button btnToggleDpad;
    private Button btnGameOverRestart;
    private TextView tvGameOverTitle;
    private TextView tvGameOverReason;
    private TextView tvScoreSavedNote;

    private SessionManager session;
    private ScoreRepository scoreRepo;
    private SoundManager soundManager;
    private SensorManager sensorManager;
    private Sensor accelerometer;
    private CompetitiveSocketClient socketClient;

    private String mode;
    private int sides;
    private int arcadeLevel;
    private boolean padLeft, padRight, padUp, padDown;
    private View activeOverlayBeforeSnapshot = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_game);
        enterImmersiveMode();

        session = new SessionManager(this);
        scoreRepo = new ScoreRepository(this);
        soundManager = new SoundManager(this);

        mode = getIntent().getStringExtra(EXTRA_MODE);
        if (mode == null) mode = FullScreenGameView.MODE_ZEN;
        sides = getIntent().getIntExtra(EXTRA_SIDES, 7);
        arcadeLevel = getIntent().getIntExtra(EXTRA_ARCADE_LEVEL, 1);

        // Remove all SFX in Zen mode
        soundManager.setMuted(session.isMuted() || FullScreenGameView.MODE_ZEN.equals(mode));

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        }

        gameView = findViewById(R.id.gameView);
        pauseOverlay = findViewById(R.id.pauseOverlay);
        gameOverOverlay = findViewById(R.id.gameOverOverlay);
        snapshotBar = findViewById(R.id.snapshotBar);
        dpadContainer = findViewById(R.id.dpadContainer);
        btnTouchMode = findViewById(R.id.btnTouchMode);
        btnToggleDpad = findViewById(R.id.btnToggleDpad);
        btnGameOverRestart = findViewById(R.id.btnGameOverRestart);
        tvGameOverTitle = findViewById(R.id.tvGameOverTitle);
        tvGameOverReason = findViewById(R.id.tvGameOverReason);
        tvScoreSavedNote = findViewById(R.id.tvScoreSavedNote);

        gameView.configure(mode, sides, arcadeLevel, session.getTouchMode(), soundManager, this);
        ViewCompat.setOnApplyWindowInsetsListener(gameView, (v, insets) -> {
            Insets cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            gameView.setSafeInsets(cutout.left, cutout.top, cutout.right, cutout.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(gameView);
        applyDpadVisibility(session.isShowDpad());
        syncTouchModeLabel();

        if (FullScreenGameView.MODE_COMPETITIVE_ONLINE.equals(mode)) {
            btnGameOverRestart.setVisibility(View.GONE);
            String roomCode = getIntent().getStringExtra(EXTRA_ROOM_CODE);
            if (roomCode != null && !roomCode.isEmpty()) {
                gameView.setWaitingRoomCode(roomCode);
            }
            socketClient = new CompetitiveSocketClient(new ApiClient(session), new CompetitiveSocketClient.Listener() {
                @Override
                public void onMessage(JSONObject msg) {
                    String type = msg.optString("type", "");
                    JSONObject cfg = msg.optJSONObject("config");
                    if ("room_created".equals(type)) {
                        String code = msg.optString("code", "");
                        gameView.applyMatchConfig(cfg);
                        gameView.setOnlineSocket(socketClient, "blue");
                        gameView.setWaitingRoomCode(code);
                        gameView.setOpponentJoined(false);
                        runOnUiThread(() -> Toast.makeText(GameActivity.this, "Room code: " + code + " — waiting for opponent", Toast.LENGTH_LONG).show());
                    } else if ("match_start".equals(type)) {
                        String role = msg.optString("role", "blue");
                        String code = msg.optString("code", "");
                        gameView.applyMatchConfig(cfg);
                        if (!code.isEmpty()) gameView.setWaitingRoomCode(code);
                        gameView.setOnlineSocket(socketClient, role);
                        gameView.setOpponentJoined(true);
                        runOnUiThread(() -> Toast.makeText(GameActivity.this, "Opponent joined! Playing as " + role.toUpperCase(Locale.US), Toast.LENGTH_SHORT).show());
                    } else if ("error".equals(type)) {
                        String errMsg = msg.optString("message", "Room error");
                        runOnUiThread(() -> {
                            if (!isFinishing()) {
                                Toast.makeText(GameActivity.this, errMsg, Toast.LENGTH_LONG).show();
                                if (!gameView.isOpponentJoined()) finish();
                            }
                        });
                    } else {
                        gameView.handleRemoteMessage(msg);
                    }
                }

                @Override
                public void onDisconnected(String reason) {
                    gameView.setOpponentJoined(false);
                    runOnUiThread(() -> {
                        if (!isFinishing()) {
                            Toast.makeText(GameActivity.this, "Online server unavailable — " + reason, Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            });
            socketClient.connect(roomCode, sides);
        }

        setupOverlays();
        setupDpadButtons();
    }

    private void playUiClick() {
        if (!FullScreenGameView.MODE_ZEN.equals(mode) && soundManager != null) {
            soundManager.play("click");
        }
    }

    private void enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (controller != null) {
            controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsetsCompat.Type.systemBars());
        }
    }

    private void setupOverlays() {
        findViewById(R.id.btnResume).setOnClickListener(v -> {
            playUiClick();
            gameView.setPaused(false);
            pauseOverlay.setVisibility(View.GONE);
        });

        findViewById(R.id.btnRestart).setOnClickListener(v -> restartGame());
        btnGameOverRestart.setOnClickListener(v -> restartGame());

        findViewById(R.id.btnMainMenu).setOnClickListener(v -> finish());
        findViewById(R.id.btnGameOverExit).setOnClickListener(v -> finish());

        btnTouchMode.setOnClickListener(v -> {
            String next = "tilt".equals(session.getTouchMode()) ? "swipe" : "tilt";
            session.setTouchMode(next);
            gameView.setTouchMode(next);
            syncTouchModeLabel();
        });

        btnToggleDpad.setOnClickListener(v -> {
            boolean next = !session.isShowDpad();
            session.setShowDpad(next);
            applyDpadVisibility(next);
        });

        findViewById(R.id.btnSnapshotPause).setOnClickListener(v -> takeSnapshot(pauseOverlay));
        findViewById(R.id.btnSnapshotOver).setOnClickListener(v -> takeSnapshot(gameOverOverlay));
        findViewById(R.id.btnRestoreAfterSnapshot).setOnClickListener(v -> {
            snapshotBar.setVisibility(View.GONE);
            if (activeOverlayBeforeSnapshot != null) {
                activeOverlayBeforeSnapshot.setVisibility(View.VISIBLE);
                activeOverlayBeforeSnapshot = null;
            }
        });
    }

    private void setupDpadButtons() {
        bindPadButton(R.id.btnPadLeft, 0);
        bindPadButton(R.id.btnPadRight, 1);
        bindPadButton(R.id.btnPadUp, 2);
        bindPadButton(R.id.btnPadDown, 3);
    }

    private void bindPadButton(int id, int dir) {
        View btn = findViewById(id);
        btn.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            boolean down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE;
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_OUTSIDE) {
                down = false;
            }
            v.setPressed(down);
            if (dir == 0) padLeft = down;
            else if (dir == 1) padRight = down;
            else if (dir == 2) padUp = down;
            else padDown = down;
            gameView.setDpadState(padLeft, padRight, padUp, padDown);
            return true;
        });
    }

    private void applyDpadVisibility(boolean show) {
        dpadContainer.setVisibility(show ? View.VISIBLE : View.GONE);
        btnToggleDpad.setText(show ? "D-Pad: On" : "D-Pad: Off");
    }

    private void syncTouchModeLabel() {
        btnTouchMode.setText("tilt".equals(session.getTouchMode()) ? "Tilt" : "Swipe");
    }

    private void restartGame() {
        if (FullScreenGameView.MODE_COMPETITIVE_ONLINE.equals(mode)) return;
        playUiClick();
        pauseOverlay.setVisibility(View.GONE);
        gameOverOverlay.setVisibility(View.GONE);
        snapshotBar.setVisibility(View.GONE);
        gameView.resetGame();
    }

    private void takeSnapshot(View sourceOverlay) {
        activeOverlayBeforeSnapshot = sourceOverlay;
        pauseOverlay.setVisibility(View.GONE);
        gameOverOverlay.setVisibility(View.GONE);

        Bitmap bmp = gameView.captureSnapshotBitmap();
        String filename = "heptacolors-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".png";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME, filename);
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/HeptaColors");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out != null) bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                    }
                }
            }
            snapshotBar.setVisibility(View.VISIBLE);
        } catch (Exception e) {
            Toast.makeText(this, "Could not save snapshot", Toast.LENGTH_SHORT).show();
            if (activeOverlayBeforeSnapshot != null) activeOverlayBeforeSnapshot.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void onPauseRequested() {
        if (FullScreenGameView.MODE_COMPETITIVE_ONLINE.equals(mode)) return;
        runOnUiThread(() -> pauseOverlay.setVisibility(gameView.isPaused() ? View.VISIBLE : View.GONE));
    }

    @Override
    public void onGameFinished(String title, String reason, boolean won, int levelId, int score, double timeSec, boolean saveToDb) {
        tvGameOverTitle.setText(title);
        tvGameOverTitle.setTextColor(getColor(won ? R.color.win_gold : R.color.lose_red));
        tvGameOverReason.setText(reason);
        gameOverOverlay.setVisibility(View.VISIBLE);

        if (saveToDb) {
            tvScoreSavedNote.setText("Saving to hepta_colors.db (platform = android)...");
            scoreRepo.recordScore(levelId, score, timeSec, () ->
                    runOnUiThread(() -> tvScoreSavedNote.setText("Saved to hepta_colors.db (platform = android)."))
            );
        } else {
            tvScoreSavedNote.setText("");
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            gameView.onTiltSensor(event.values[0], event.values[1]);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    protected void onResume() {
        super.onResume();
        enterImmersiveMode();
        if (sensorManager != null && accelerometer != null) {
            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (sensorManager != null) sensorManager.unregisterListener(this);
        if (!FullScreenGameView.MODE_COMPETITIVE_ONLINE.equals(mode)) {
            gameView.setPaused(true);
        }
    }

    @Override
    public void finish() {
        super.finish();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        } else {
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (socketClient != null) socketClient.close();
        if (soundManager != null) soundManager.release();
    }
}
