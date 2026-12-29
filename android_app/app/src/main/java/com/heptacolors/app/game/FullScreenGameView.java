package com.heptacolors.app.game;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import com.heptacolors.app.game.PolygonPhysics.BodyState;
import com.heptacolors.app.game.PolygonPhysics.WallHitResult;

import org.json.JSONObject;

import java.util.Locale;
import java.util.Random;

/**
 * Full-screen edge-to-edge HeptaColors canvas view for Zen, Arcade, and Online Competitive modes.
 * - Uses the exact PC 800x600 plasma formula from McDaniel5/HeptaColors/game_files/game/shared.js
 *   rendered into an opaque ARGB_8888 200x150 bitmap with hardware bilinear filtering and
 *   double-wrapped relative time phases (zero checkerboard noise, zero LUT stepping, and immune
 *   to the Android RuntimeShader/uptimeMillis solid-gray driver bug on some phones).
 * - Full-touchscreen canvas in Competitive mode as well as Zen and Arcade, converting cleanly
 *   between touchscreen coordinates and canonical 800x600 at the WebSocket boundary for
 *   cross-platform browser parity.
 * - Safe rounded-corner / cutout margins and dp/sp-scaled pause button & HUD typography.
 */
public class FullScreenGameView extends SurfaceView implements SurfaceHolder.Callback, Runnable {

    public interface GameListener {
        void onPauseRequested();
        void onGameFinished(String title, String reason, boolean won, int levelId, int score, double timeSec, boolean saveToDb);
    }

    public static final String MODE_ZEN = "zen";
    public static final String MODE_ARCADE = "arcade";
    public static final String MODE_COMPETITIVE_ONLINE = "competitive_online";

    // Plasma resolution (higher than shared.js 160x120 so phone texel ratio matches PC 800x600)
    private static final int PLASMA_W = 200;
    private static final int PLASMA_H = 150;
    private static final int MASK_W = 160;
    private static final int MASK_H = 120;
    private static final int BORDER_PX = 10;
    private static final float TRACE_SCALE = 0.5f;

    // Canonical 800x600 network coordinate space for cross-platform competitive play
    private static final float COMP_W = 800f;
    private static final float COMP_H = 600f;
    private static final float WIN_COMPETITIVE_PCT = 50f;
    private static final float KILL_SPEED = 22f;
    private static final float SPEED_TIE_MARGIN = 1f;
    private static final long CONTACT_COOLDOWN_MS = 600L;
    private static final long SPEED_MEMORY_MS = 250L;
    private static final long RESPAWN_DELAY_MS = 1500L;
    private static final long SPAWN_SHIELD_MS = 2000L;
    private static final float RESPAWN_SPEED = 6f;
    private static final long COMP_HAZARD_INVULN_MS = 900L;
    private static final long HAZARD_DURATION_MS = 5000L;

    private static final long PARK_DURATION_MS = 2000L;
    private static final long DPAD_COOLDOWN_MS = 220L;
    private static final long WALL_HAZARD_DEBOUNCE_MS = 120L;
    private static final int VEL_LOG_CAP = 32;

    private static final double TWO_PI = Math.PI * 2.0;

    // High-accuracy linearly interpolated sine table (< 0.0005/255 max error vs Math.sin)
    private static final int SIN_LUT_SIZE = 1024;
    private static final int SIN_LUT_MASK = SIN_LUT_SIZE - 1;
    private static final double RAD_TO_LUT = SIN_LUT_SIZE / TWO_PI;
    private static final float[] SIN_LUT = new float[SIN_LUT_SIZE + 1];

    static {
        for (int i = 0; i <= SIN_LUT_SIZE; i++) {
            SIN_LUT[i] = (float) Math.sin((i * TWO_PI) / SIN_LUT_SIZE);
        }
    }

    private static float smoothSin(double rad) {
        double scaled = rad * RAD_TO_LUT;
        int idx = (int) Math.floor(scaled);
        float frac = (float) (scaled - idx);
        int i0 = idx & SIN_LUT_MASK;
        float s0 = SIN_LUT[i0];
        return s0 + (SIN_LUT[i0 + 1] - s0) * frac;
    }

    // Zero-allocation velocity memory ring buffer (250ms history for fair collision speed comparisons)
    private static final class VelocityLog {
        private final long[] ts = new long[VEL_LOG_CAP];
        private final float[] vx = new float[VEL_LOG_CAP];
        private final float[] vy = new float[VEL_LOG_CAP];
        private int count = 0;
        private int head = 0;

        void clear() {
            count = 0;
            head = 0;
        }

        void push(long now, float curVx, float curVy) {
            ts[head] = now;
            vx[head] = curVx;
            vy[head] = curVy;
            head = (head + 1) % VEL_LOG_CAP;
            if (count < VEL_LOG_CAP) count++;
        }

        float[] peakSince(long now, long windowMs, float curVx, float curVy, float[] out) {
            float bestVx = curVx;
            float bestVy = curVy;
            float bestSq = curVx * curVx + curVy * curVy;
            for (int i = 0; i < count; i++) {
                int idx = (head - 1 - i + VEL_LOG_CAP) % VEL_LOG_CAP;
                if (now - ts[idx] <= windowMs) {
                    float sq = vx[idx] * vx[idx] + vy[idx] * vy[idx];
                    if (sq > bestSq) {
                        bestSq = sq;
                        bestVx = vx[idx];
                        bestVy = vy[idx];
                    }
                } else {
                    break;
                }
            }
            out[0] = bestVx;
            out[1] = bestVy;
            return out;
        }
    }

    private final SurfaceHolder holder;
    private Thread loopThread;
    private volatile boolean running = false;

    private GameListener listener;
    private SoundManager soundManager;
    private final Random random = new Random();

    // Mulberry32 seeded PRNG (matches competitiveMode.js)
    private int rngState = 1;

    // Full-touchscreen arena dimensions & display metrics
    private int viewW = 1080;
    private int viewH = 1920;
    private float densityScale = 1f;
    private float dp = 2.5f;
    private float sp = 2.5f;

    // Safe corner / cutout insets so HUD & pause button never get clipped by rounded screens
    private volatile float safeLeftPx = 0f;
    private volatile float safeTopPx = 0f;
    private volatile float safeRightPx = 0f;
    private volatile float safeBottomPx = 0f;

    // Mode configuration
    private String mode = MODE_ZEN;
    private int numSides = 7;
    private int arcadeLevel = 1;
    private boolean hasGreenDot = false;
    private boolean fourWallHazard = false;
    private int timeLimitSec = 180;
    private int compInitialLives = 4;
    private String touchMode = "swipe";

    // Physics bodies
    private final BodyState player = new BodyState();
    private final BodyState opponent = new BodyState();
    private boolean opponentActive = false;
    private volatile boolean opponentJoined = false;
    private volatile String waitingRoomCode = "";

    // Competitive player state (mirrors competitiveMode.js)
    private String localRole = "blue";
    private boolean localLaunched = false;
    private long localRespawnAtMs = 0L;
    private long localShieldUntilMs = 0L;
    private long contactUntilMs = 0L;
    private long compInvulnUntilMs = 0L;
    private final VelocityLog localVelLog = new VelocityLog();

    private boolean oppLaunched = false;
    private boolean oppSyncedOnce = false;
    private long oppLastSeq = 0L;
    private float oppTargetX = 0f, oppTargetY = 0f;
    private float oppTargetAngle = 0f;
    private boolean hasOppPaint = false;
    private float oppPaintX = 0f, oppPaintY = 0f;
    private final VelocityLog oppVelLog = new VelocityLog();
    private final float[] mineVelScratch = new float[2];
    private final float[] theirsVelScratch = new float[2];

    // Network sequencing
    private long sendSeq = 0L;
    private long hazardSeq = 0L;
    private long dotSeq = 0L;
    private long lastStateEmitMs = 0L;
    private long lastCoverageEmitMs = 0L;
    private long lastFrameTickMs = 0L;
    private com.heptacolors.app.network.CompetitiveSocketClient socketClient;

    // Game state flags
    private boolean isPaused = false;
    private boolean gameStarted = true;
    private boolean backgroundCleared = false;
    private boolean gameWon = false;
    private boolean gameLost = false;
    private boolean gameOverNotified = false;
    private String loseReason = "";

    // Timers
    private long startTimeMs = 0L;
    private long pausedAtMs = 0L;
    private long totalPausedMs = 0L;
    private long parkStartMs = -1L;
    private long chargeStartMs = -1L;

    // Hazards & Green dot (per-wall contact tracking ensures every red-wall touch counts in Arcade)
    private boolean hazardActive = false;
    private String hazardType = null;
    private long hazardEndMs = 0L;
    private long nextHazardMs = 0L;
    private final long[] lastWallHitMs = new long[4];
    private int prevHazardWallMask = 0;

    private boolean dotVisible = false;
    private float dotX = 0f, dotY = 0f;
    private long nextDotMs = 0L;

    // Ownership grid (160x120 proportional mask)
    private final byte[] ownerGrid = new byte[MASK_W * MASK_H];
    private final long plasmaEpochMs;
    private long lastPlasmaMs = -1L;
    private int blueCount = 0;
    private int orangeCount = 0;
    private int clearCount = 0;
    private float completionPct = 0f;
    private float bluePct = 0f;
    private float orangePct = 0f;

    // Precomputed wave arrays for zero-overhead exact smooth plasma
    private final float[] plasmaXCoord = new float[PLASMA_W];
    private final float[] plasmaYCoord = new float[PLASMA_H];
    private final float[] plasmaW1 = new float[PLASMA_W];
    private final float[] plasmaW2 = new float[PLASMA_H];

    // Input state
    private float swipeStartX = 0f, swipeStartY = 0f;
    private boolean swipeActive = false;
    private long lastSwipeMs = 0L;
    private boolean keyLeft, keyRight, keyUp, keyDown;
    private long lastKeyStepMs = 0L;
    private float tiltNeutralX = Float.NaN;
    private float tiltNeutralY = Float.NaN;
    private long lastTiltMs = 0L;

    // Rendering buffers
    private final Object stateLock = new Object();
    private final Bitmap plasmaBitmap;
    private final int[] plasmaPixels = new int[PLASMA_W * PLASMA_H];
    private Bitmap traceBitmap;
    private Canvas traceCanvas;
    private final Paint plasmaPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint polyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hudPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pauseBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path polyPath = new Path();
    private final RectF pauseBtnRect = new RectF();
    private final RectF squareRect = new RectF();
    private final RectF fullRect = new RectF();
    private float[] scratchVerts = new float[18];

    private int frameCounter = 0;

    public FullScreenGameView(Context context) {
        this(context, null);
    }

    public FullScreenGameView(Context context, AttributeSet attrs) {
        super(context, attrs);
        holder = getHolder();
        holder.addCallback(this);
        setFocusable(true);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        dp = Math.max(1f, dm.density);
        sp = Math.max(1f, dm.scaledDensity);

        plasmaEpochMs = SystemClock.uptimeMillis();
        plasmaBitmap = Bitmap.createBitmap(PLASMA_W, PLASMA_H, Bitmap.Config.ARGB_8888);
        plasmaBitmap.setHasAlpha(false);

        for (int x = 0; x < PLASMA_W; x++) {
            plasmaXCoord[x] = (x / (float) PLASMA_W) * 4.0f;
        }
        for (int y = 0; y < PLASMA_H; y++) {
            plasmaYCoord[y] = (y / (float) PLASMA_H) * 4.0f;
        }

        // Prime the very first plasma frame so the canvas is never blank or gray
        updatePlasmaBitmap(plasmaEpochMs);

        plasmaPaint.setFilterBitmap(true);
        plasmaPaint.setDither(true);
        polyPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(2f);
        hudPaint.setColor(Color.WHITE);
        hudPaint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        hudPaint.setShadowLayer(4f * dp * 0.5f, 0f, 1.5f, Color.argb(210, 0, 0, 0));
        pauseBgPaint.setColor(Color.argb(190, 20, 22, 28));
    }

    public void setSafeInsets(int left, int top, int right, int bottom) {
        this.safeLeftPx = Math.max(0, left);
        this.safeTopPx = Math.max(0, top);
        this.safeRightPx = Math.max(0, right);
        this.safeBottomPx = Math.max(0, bottom);
        synchronized (stateLock) {
            updateSquareAndPauseRects();
        }
    }

    private float marginLeft() {
        return Math.max(22f * dp, safeLeftPx + 12f * dp);
    }

    private float marginRight() {
        return Math.max(22f * dp, safeRightPx + 12f * dp);
    }

    private float marginTop() {
        return Math.max(26f * dp, safeTopPx + 10f * dp);
    }

    private void seedRng(int seed) {
        rngState = seed != 0 ? seed : 1;
    }

    private float nextCompRandom() {
        rngState += 0x6d2b79f5;
        int t = rngState;
        t = (t ^ (t >>> 15)) * (t | 1);
        t ^= t + ((t ^ (t >>> 7)) * (t | 61));
        long u = (t ^ (t >>> 14)) & 0xFFFFFFFFL;
        return (float) (u / 4294967296.0);
    }

    private float nextRand() {
        return opponentActive ? nextCompRandom() : random.nextFloat();
    }

    private void playSfx(String name) {
        // Zen mode intentionally has no SFX
        if (MODE_ZEN.equals(mode)) return;
        if (soundManager != null) soundManager.play(name);
    }

    public void configure(
            String mode,
            int sides,
            int arcadeLevel,
            String touchMode,
            SoundManager soundManager,
            GameListener listener
    ) {
        this.mode = mode != null ? mode : MODE_ZEN;
        this.numSides = Math.max(3, Math.min(9, sides));
        this.arcadeLevel = arcadeLevel;
        this.touchMode = "tilt".equals(touchMode) ? "tilt" : "swipe";
        this.soundManager = soundManager;
        this.listener = listener;
        resetGame();
    }

    public void setWaitingRoomCode(String code) {
        this.waitingRoomCode = code != null ? code : "";
    }

    /**
     * Applies server room config from room_created / match_start.
     * Matches competitiveMode.js defaults so Android & browser clients share identical rules.
     */
    public void applyMatchConfig(JSONObject config) {
        if (config == null) return;
        synchronized (stateLock) {
            int seed = config.optInt("seed", 1);
            seedRng(seed);
            int dur = config.optInt("durationSec", 120);
            timeLimitSec = dur > 0 ? dur : 120;
            numSides = 7;
            compInitialLives = 4;
            hasGreenDot = true;
            fourWallHazard = false;
        }
    }

    public void setOnlineSocket(com.heptacolors.app.network.CompetitiveSocketClient client, String role) {
        this.socketClient = client;
        this.localRole = "orange".equals(role) ? "orange" : "blue";
        synchronized (stateLock) {
            if (opponentActive) {
                resetCompetitivePositionsLocked();
            }
        }
    }

    public void setOpponentJoined(boolean joined) {
        this.opponentJoined = joined;
        if (joined) {
            synchronized (stateLock) {
                resetGameLocked();
            }
        }
    }

    public boolean isOpponentJoined() {
        return opponentJoined;
    }

    // Coordinate conversion between full-touchscreen [0..viewW, 0..viewH] and canonical 800x600 WS space
    private float toNetX(float x) {
        return x * (COMP_W / Math.max(1f, viewW));
    }

    private float toNetY(float y) {
        return y * (COMP_H / Math.max(1f, viewH));
    }

    private float fromNetX(float x) {
        return x * (viewW / COMP_W);
    }

    private float fromNetY(float y) {
        return y * (viewH / COMP_H);
    }

    private float toNetRadius(float r) {
        return r / Math.max(0.01f, densityScale);
    }

    private float fromNetRadius(float r) {
        return Math.max(10f, Math.min(45f, r)) * densityScale;
    }

    public void handleRemoteMessage(JSONObject msg) {
        String type = msg.optString("type", "");
        long now = SystemClock.uptimeMillis();
        synchronized (stateLock) {
            if ("player_state".equals(type)) {
                String from = msg.optString("from", "");
                if (!from.isEmpty() && from.equals(localRole)) return;
                if (msg.has("seq")) {
                    long seq = msg.optLong("seq", -1L);
                    if (seq >= 0L && seq <= oppLastSeq) return;
                    if (seq >= 0L) oppLastSeq = seq;
                }

                float rx = fromNetX((float) msg.optDouble("x", toNetX(opponent.x)));
                float ry = fromNetY((float) msg.optDouble("y", toNetY(opponent.y)));
                float rvx = fromNetX((float) msg.optDouble("vx", 0.0));
                float rvy = fromNetY((float) msg.optDouble("vy", 0.0));
                float rAngle = (float) msg.optDouble("angle", opponent.angle);
                float rAngVel = (float) msg.optDouble("angularVelocity", 0.0);
                float rRad = fromNetRadius((float) msg.optDouble("radius", toNetRadius(opponent.radius)));
                int rLives = msg.optInt("lives", opponent.lives);
                boolean rLaunched = msg.optBoolean("launched", false) && rLives > 0;

                oppTargetX = rx;
                oppTargetY = ry;
                oppTargetAngle = rAngle;
                opponent.vx = rvx;
                opponent.vy = rvy;
                opponent.angularVelocity = rAngVel;
                opponent.radius = rRad;
                opponent.lives = Math.max(0, rLives);
                oppLaunched = rLaunched;

                float distNet = (float) Math.hypot(toNetX(rx - opponent.x), toNetY(ry - opponent.y));
                if (!oppSyncedOnce || distNet > 90f) {
                    opponent.prevX = rx;
                    opponent.prevY = ry;
                    opponent.x = rx;
                    opponent.y = ry;
                    opponent.angle = rAngle;
                    oppSyncedOnce = true;
                }

                // Paint ONLY between positions actually reported by the opponent (never predicted ones)
                if (oppLaunched && opponentJoined && !gameWon && !gameLost) {
                    oppVelLog.push(now, opponent.vx, opponent.vy);
                    float x0 = hasOppPaint ? oppPaintX : rx;
                    float y0 = hasOppPaint ? oppPaintY : ry;
                    byte oppOwnerId = (byte) ("blue".equals(localRole) ? 2 : 1);
                    stampTrailSegment(x0, y0, rx, ry, opponent.radius, opponent.numSides, rAngle, oppOwnerId);
                    oppPaintX = rx;
                    oppPaintY = ry;
                    hasOppPaint = true;
                } else {
                    hasOppPaint = false;
                    oppVelLog.clear();
                }
            } else if ("hazard_sync".equals(type)) {
                long seq = msg.has("seq") ? msg.optLong("seq", hazardSeq + 1L) : hazardSeq + 1L;
                if (seq < hazardSeq) return;
                hazardSeq = seq;
                boolean active = msg.optBoolean("active", false);
                hazardActive = active;
                if (active) {
                    String ht = msg.optString("hazardType", "horizontal");
                    hazardType = "vertical".equals(ht) ? "vertical" : "horizontal";
                    long durMs = msg.optLong("durationMs", HAZARD_DURATION_MS);
                    hazardEndMs = now + durMs;
                } else {
                    hazardType = null;
                    hazardEndMs = 0L;
                }
            } else if ("dot_sync".equals(type)) {
                long seq = msg.has("seq") ? msg.optLong("seq", dotSeq + 1L) : dotSeq + 1L;
                if (seq < dotSeq) return;
                dotSeq = seq;
                JSONObject dotObj = msg.optJSONObject("dot");
                if (dotObj != null && dotObj.has("x") && dotObj.has("y")) {
                    dotX = fromNetX((float) dotObj.optDouble("x", COMP_W * 0.5f));
                    dotY = fromNetY((float) dotObj.optDouble("y", COMP_H * 0.5f));
                    dotVisible = true;
                } else {
                    dotVisible = false;
                }
            } else if ("dot_collected".equals(type)) {
                dotVisible = false;
                nextDotMs = now + 10000L + (long) (nextRand() * 5000f);
            } else if ("coverage_update".equals(type)) {
                String from = msg.optString("from", "");
                float pct = (float) msg.optDouble("percent", 0.0);
                if ("blue".equals(from)) bluePct = pct;
                else if ("orange".equals(from)) orangePct = pct;
                else if ("blue".equals(localRole)) orangePct = pct;
                else bluePct = pct;

                if (opponentJoined && pct >= WIN_COMPETITIVE_PCT && !gameWon && !gameLost) {
                    String winner = "orange".equals(from) ? "ORANGE" : ("blue".equals(from) ? "BLUE" : ("blue".equals(localRole) ? "ORANGE" : "BLUE"));
                    finishCompetitiveMatch(winner + " REACHED 50% CLEARANCE!");
                }
            } else if ("opponent_disconnected".equals(type)) {
                if (opponentJoined && !gameWon && !gameLost) {
                    gameWon = true;
                    loseReason = "Opponent disconnected.";
                } else {
                    opponentJoined = false;
                }
            }
        }
    }

    private void finishCompetitiveMatch(String reason) {
        if (gameWon || gameLost) return;
        float mine = "blue".equals(localRole) ? bluePct : orangePct;
        float theirs = "blue".equals(localRole) ? orangePct : bluePct;
        if (mine >= theirs) {
            gameWon = true;
        } else {
            gameLost = true;
        }
        loseReason = reason;
    }

    public void setTouchMode(String mode) {
        this.touchMode = "tilt".equals(mode) ? "tilt" : "swipe";
        this.tiltNeutralX = Float.NaN;
        this.tiltNeutralY = Float.NaN;
    }

    public void setDpadState(boolean left, boolean right, boolean up, boolean down) {
        this.keyLeft = left;
        this.keyRight = right;
        this.keyUp = up;
        this.keyDown = down;
    }

    public void onTiltSensor(float gx, float gy) {
        if (!"tilt".equals(touchMode) || isPaused || !gameStarted || gameWon || gameLost) return;
        if (MODE_COMPETITIVE_ONLINE.equals(mode) && (!opponentJoined || !localLaunched || player.lives <= 0)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastTiltMs < 110) return;

        if (Float.isNaN(tiltNeutralX) || Float.isNaN(tiltNeutralY)) {
            tiltNeutralX = gx;
            tiltNeutralY = gy;
            return;
        }
        float dx = tiltNeutralX - gx;
        float dy = gy - tiltNeutralY;
        float mag = (float) Math.hypot(dx, dy);
        if (mag < 1.8f) return;

        float step = getSpeedStep();
        synchronized (stateLock) {
            player.vx += (dx / mag) * step;
            player.vy += (dy / mag) * step;
            PolygonPhysics.clampVelocity(player);
        }
        lastTiltMs = now;
    }

    public void setPaused(boolean paused) {
        // Competitive online matches cannot be paused
        if (MODE_COMPETITIVE_ONLINE.equals(mode)) return;
        if (isPaused == paused) return;
        isPaused = paused;
        long now = SystemClock.uptimeMillis();
        if (paused) {
            pausedAtMs = now;
            if (soundManager != null) soundManager.stopCharge();
            tiltNeutralX = Float.NaN;
            tiltNeutralY = Float.NaN;
        } else if (pausedAtMs > 0) {
            totalPausedMs += (now - pausedAtMs);
            pausedAtMs = 0;
        }
    }

    public boolean isPaused() {
        return isPaused;
    }

    public void resetGame() {
        synchronized (stateLock) {
            resetGameLocked();
        }
    }

    private void resetGameLocked() {
        densityScale = Math.max(0.85f, Math.min(viewW, viewH) / 600f);

        if (MODE_COMPETITIVE_ONLINE.equals(mode)) {
            opponentActive = true;
            numSides = 7;
            hasGreenDot = true;
            fourWallHazard = false;
            if (timeLimitSec <= 0 || timeLimitSec == 180) timeLimitSec = 120;
            player.lives = compInitialLives;
            player.restitution = 0.9f;
            player.maxSpeed = 30f * densityScale;
            player.radius = 22f * densityScale;
            opponent.lives = compInitialLives;
            opponent.restitution = 0.9f;
            opponent.maxSpeed = 30f * densityScale;
            opponent.radius = 22f * densityScale;
            opponent.numSides = 7;
            opponent.friction = 0.3f;
            gameStarted = false;
            localLaunched = false;
            localRespawnAtMs = 0L;
            localShieldUntilMs = 0L;
            contactUntilMs = 0L;
            compInvulnUntilMs = 0L;
            localVelLog.clear();
            oppLaunched = false;
            oppSyncedOnce = false;
            oppLastSeq = 0L;
            hasOppPaint = false;
            oppVelLog.clear();
            sendSeq = 0L;
            hazardSeq = 0L;
            dotSeq = 0L;
            lastStateEmitMs = 0L;
            lastCoverageEmitMs = 0L;
        } else if (MODE_ARCADE.equals(mode)) {
            opponentActive = false;
            if (arcadeLevel == 1) {
                numSides = 7; hasGreenDot = true; fourWallHazard = false;
            } else if (arcadeLevel == 2) {
                numSides = 5; hasGreenDot = true; fourWallHazard = true;
            } else {
                numSides = 3; hasGreenDot = false; fourWallHazard = true;
            }
            timeLimitSec = 120;
            player.lives = 10;
            player.restitution = 0.9f;
            player.maxSpeed = 30f * densityScale;
            player.radius = (numSides == 3 ? 26f : 22f) * densityScale;
            gameStarted = false;
        } else {
            // Zen Mode
            opponentActive = false;
            hasGreenDot = false;
            fourWallHazard = false;
            timeLimitSec = 180;
            player.lives = 1;
            player.restitution = 1.0f;
            player.maxSpeed = 40f * densityScale;
            player.radius = 22f * densityScale;
            gameStarted = true;
        }

        player.numSides = numSides;
        player.friction = 0.3f;
        if (opponentActive) {
            resetCompetitivePositionsLocked();
        } else {
            player.x = viewW * 0.5f;
            player.y = viewH * 0.5f;
            player.prevX = player.x;
            player.prevY = player.y;
            player.vx = 0f;
            player.vy = 0f;
            player.angle = 0f;
            player.angularVelocity = 0f;
        }

        scratchVerts = new float[Math.max(numSides, 9) * 2];

        backgroundCleared = false;
        gameWon = false;
        gameLost = false;
        gameOverNotified = false;
        isPaused = false;
        loseReason = "";
        hazardActive = false;
        hazardType = null;
        hazardEndMs = 0L;
        prevHazardWallMask = 0;
        for (int i = 0; i < 4; i++) lastWallHitMs[i] = 0L;
        dotVisible = false;
        completionPct = 0f;
        bluePct = 0f;
        orangePct = 0f;
        clearCount = 0;
        blueCount = 0;
        orangeCount = 0;
        parkStartMs = -1L;
        chargeStartMs = -1L;
        totalPausedMs = 0L;
        pausedAtMs = 0L;
        frameCounter = 0;
        long now = SystemClock.uptimeMillis();
        startTimeMs = now;
        lastFrameTickMs = now;
        nextHazardMs = now + 10000L + (long) (nextRand() * 8000f);
        nextDotMs = now + 10000L + (long) (nextRand() * 5000f);

        for (int i = 0; i < ownerGrid.length; i++) ownerGrid[i] = 0;
        rebuildTraceBitmapLocked();
        updateSquareAndPauseRects();
    }

    private void resetCompetitivePositionsLocked() {
        player.x = viewW * ("blue".equals(localRole) ? 0.35f : 0.65f);
        player.y = viewH * 0.5f;
        player.prevX = player.x;
        player.prevY = player.y;
        player.vx = 0f;
        player.vy = 0f;
        player.angle = 0f;
        player.angularVelocity = 0f;

        opponent.x = viewW * ("blue".equals(localRole) ? 0.65f : 0.35f);
        opponent.y = viewH * 0.5f;
        opponent.prevX = opponent.x;
        opponent.prevY = opponent.y;
        opponent.vx = 0f;
        opponent.vy = 0f;
        opponent.angle = 0f;
        opponent.angularVelocity = 0f;
        oppTargetX = opponent.x;
        oppTargetY = opponent.y;
        oppTargetAngle = 0f;
    }

    private void rebuildTraceBitmapLocked() {
        if (viewW <= 0 || viewH <= 0) return;
        fullRect.set(0f, 0f, viewW, viewH);
        int tw = Math.max(1, Math.round(viewW * TRACE_SCALE));
        int th = Math.max(1, Math.round(viewH * TRACE_SCALE));
        if (traceBitmap != null && !traceBitmap.isRecycled()) {
            traceBitmap.recycle();
        }
        traceBitmap = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
        traceCanvas = new Canvas(traceBitmap);
        float bw = Math.max(2f, BORDER_PX * TRACE_SCALE);
        Paint borderPaint = new Paint();
        borderPaint.setColor(Color.BLACK);
        traceCanvas.drawRect(0, 0, tw, bw, borderPaint);
        traceCanvas.drawRect(0, th - bw, tw, th, borderPaint);
        traceCanvas.drawRect(0, 0, bw, th, borderPaint);
        traceCanvas.drawRect(tw - bw, 0, tw, th, borderPaint);
    }

    private void updateSquareAndPauseRects() {
        fullRect.set(0f, 0f, viewW, viewH);
        updateSquareRectLocked();

        // Generous 52dp pause button moved well clear of rounded phone screen corners
        float btnSize = 52f * dp;
        float right = viewW - marginRight();
        float top = marginTop();
        pauseBtnRect.set(right - btnSize, top, right, top + btnSize);
    }

    private void updateSquareRectLocked() {
        float minDim = Math.min(viewW, viewH);
        float sq = 3f * (2f * player.radius + 15f * densityScale);
        sq = Math.max(minDim * 0.25f, Math.min(minDim * 0.85f, sq));
        squareRect.set((viewW - sq) / 2f, (viewH - sq) / 2f, (viewW + sq) / 2f, (viewH + sq) / 2f);
    }

    private float getSpeedStep() {
        if (MODE_ZEN.equals(mode)) return 1.4f * densityScale;
        return 4f * densityScale;
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        viewW = Math.max(1, getWidth());
        viewH = Math.max(1, getHeight());
        resetGame();
        running = true;
        loopThread = new Thread(this, "HeptaColorsGameLoop");
        loopThread.start();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        synchronized (stateLock) {
            float oldW = Math.max(1f, viewW);
            float oldH = Math.max(1f, viewH);
            viewW = Math.max(1, width);
            viewH = Math.max(1, height);
            densityScale = Math.max(0.85f, Math.min(viewW, viewH) / 600f);

            if (oldW != viewW || oldH != viewH) {
                float sx = viewW / oldW;
                float sy = viewH / oldH;
                player.x *= sx; player.y *= sy;
                player.prevX *= sx; player.prevY *= sy;
                opponent.x *= sx; opponent.y *= sy;
                opponent.prevX *= sx; opponent.prevY *= sy;
                oppTargetX *= sx; oppTargetY *= sy;
                oppPaintX *= sx; oppPaintY *= sy;
                dotX *= sx; dotY *= sy;
            }
            rebuildTraceBitmapLocked();
            updateSquareAndPauseRects();
        }
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        running = false;
        if (loopThread != null) {
            try {
                loopThread.join(500);
            } catch (InterruptedException ignored) {
            }
            loopThread = null;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();

        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            // Generous touch slop around pause button so corner taps always register cleanly
            if (!opponentActive && !gameWon && !gameLost) {
                float slop = 10f * dp;
                if (x >= pauseBtnRect.left - slop && x <= pauseBtnRect.right + slop
                        && y >= pauseBtnRect.top - slop && y <= pauseBtnRect.bottom + slop) {
                    playSfx("click");
                    setPaused(!isPaused);
                    if (listener != null) listener.onPauseRequested();
                    return true;
                }
            }
            if (isPaused || gameWon || gameLost) return false;

            // Block game start in competitive mode until opponent has joined
            if (MODE_COMPETITIVE_ONLINE.equals(mode) && !opponentJoined) {
                return true;
            }

            swipeStartX = x;
            swipeStartY = y;
            swipeActive = true;

            if (!gameStarted) {
                chargeStartMs = SystemClock.uptimeMillis();
                if (soundManager != null && !MODE_ZEN.equals(mode)) {
                    soundManager.startCharge();
                }
            }
            return true;
        }

        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && swipeActive) {
            if (isPaused || gameWon || gameLost) return true;
            if (MODE_COMPETITIVE_ONLINE.equals(mode) && (!opponentJoined || !localLaunched || player.lives <= 0)) return true;
            boolean swipeEnabled = "swipe".equals(touchMode);
            if (!gameStarted || !swipeEnabled) return true;

            long now = SystemClock.uptimeMillis();
            long cooldown = MODE_COMPETITIVE_ONLINE.equals(mode) ? 90L : 35L;
            if (now - lastSwipeMs < cooldown) return true;
            float dx = x - swipeStartX;
            float dy = y - swipeStartY;
            float len = (float) Math.hypot(dx, dy);
            float minSwipe = opponentActive ? 22f : Math.max(10f, 12f * densityScale);
            if (len < minSwipe) return true;
            float step = getSpeedStep();
            if (!opponentActive) {
                step *= Math.min(2.2f, Math.max(1f, len / 48f));
            }
            synchronized (stateLock) {
                if (opponentActive) {
                    if (Math.abs(dx) > Math.abs(dy)) {
                        player.vx += dx > 0 ? step : -step;
                    } else {
                        player.vy += dy > 0 ? step : -step;
                    }
                } else {
                    player.vx += (dx / len) * step;
                    player.vy += (dy / len) * step;
                }
                PolygonPhysics.clampVelocity(player);
            }
            swipeStartX = x;
            swipeStartY = y;
            lastSwipeMs = now;
            return true;
        }

        if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            if (!gameStarted && chargeStartMs > 0) {
                if (!MODE_COMPETITIVE_ONLINE.equals(mode) || opponentJoined) {
                    synchronized (stateLock) {
                        launchGameLocked(SystemClock.uptimeMillis());
                    }
                } else {
                    chargeStartMs = -1L;
                }
            }
            swipeActive = false;
            return true;
        }
        return super.onTouchEvent(event);
    }

    private void launchGameLocked(long now) {
        if (soundManager != null) soundManager.stopCharge();
        long held = Math.min(2000L, Math.max(0L, now - chargeStartMs));
        float chargeRatio = held / 2000f;
        float angle = nextRand() * (float) TWO_PI;
        float speed = (4f + chargeRatio * (30f - 4f)) * densityScale;
        player.vx = (float) Math.cos(angle) * speed;
        player.vy = (float) Math.sin(angle) * speed;
        float maxInit = (numSides == 3 ? 26f : 22f) * densityScale;
        float minInit = 12f * densityScale;
        player.radius = maxInit - chargeRatio * (maxInit - minInit);
        float spinDir = nextRand() < 0.5f ? 1f : -1f;
        player.angularVelocity = spinDir * (0.05f + chargeRatio * (0.38f - 0.05f));

        gameStarted = true;
        localLaunched = true;
        chargeStartMs = -1L;
        startTimeMs = now;
        totalPausedMs = 0L;
        nextHazardMs = now + 10000L + (long) (nextRand() * 8000f);
        nextDotMs = now + 10000L + (long) (nextRand() * 5000f);
    }

    @Override
    public void run() {
        final long stepMs = 16L;
        while (running) {
            long frameStart = SystemClock.uptimeMillis();
            if (isPaused) {
                renderFrame(frameStart, false);
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException ignored) {
                }
                continue;
            }
            synchronized (stateLock) {
                stepSimulation(frameStart);
            }
            renderFrame(frameStart, false);
            long elapsed = SystemClock.uptimeMillis() - frameStart;
            long sleep = stepMs - elapsed;
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private void stepSimulation(long now) {
        float rawDt = lastFrameTickMs > 0L ? (now - lastFrameTickMs) / (1000f / 60f) : 1f;
        float dt = Math.min(2.5f, Math.max(0.25f, rawDt));
        lastFrameTickMs = now;

        if (gameWon || gameLost) return;
        if (MODE_COMPETITIVE_ONLINE.equals(mode)) {
            stepCompetitiveLocked(now, dt);
            return;
        }
        if (!gameStarted) return;

        int elapsedSec = (int) ((now - startTimeMs - totalPausedMs) / 1000L);
        int timeLeft = Math.max(0, timeLimitSec - elapsedSec);
        if (timeLeft == 0) {
            gameLost = true;
            loseReason = "TIME EXPIRED!";
            return;
        }

        // D-pad movement with 220ms cooldown to prevent accidental double-presses
        if (now - lastKeyStepMs >= DPAD_COOLDOWN_MS) {
            float step = getSpeedStep();
            boolean moved = false;
            if (keyLeft) { player.vx -= step; moved = true; }
            if (keyRight) { player.vx += step; moved = true; }
            if (keyUp) { player.vy -= step; moved = true; }
            if (keyDown) { player.vy += step; moved = true; }
            if (moved) {
                lastKeyStepMs = now;
                PolygonPhysics.clampVelocity(player);
            }
        }

        // Hazards in Arcade mode
        if (!MODE_ZEN.equals(mode)) {
            if (hazardActive) {
                if (now >= hazardEndMs) {
                    hazardActive = false;
                    hazardType = null;
                    prevHazardWallMask = 0;
                    nextHazardMs = now + 10000L + random.nextInt(8000);
                }
            } else if (now >= nextHazardMs) {
                hazardActive = true;
                hazardType = fourWallHazard ? "all" : (random.nextBoolean() ? "horizontal" : "vertical");
                hazardEndMs = now + HAZARD_DURATION_MS;
                prevHazardWallMask = 0;
            }
        }

        // Green bonus dot
        if (hasGreenDot) {
            if (!dotVisible && now >= nextDotMs) {
                dotX = 60f + random.nextFloat() * Math.max(40f, viewW - 120f);
                dotY = 60f + random.nextFloat() * Math.max(40f, viewH - 120f);
                dotVisible = true;
            }
            float dotR = 10f * densityScale;
            if (dotVisible && Math.hypot(player.x - dotX, player.y - dotY) < player.radius + dotR) {
                playSfx("dot");
                player.radius = Math.min(45f * densityScale, player.radius + 3f * densityScale);
                dotVisible = false;
                nextDotMs = now + 10000L + random.nextInt(5000);
            }
        }

        PolygonPhysics.clampVelocity(player);
        player.prevX = player.x;
        player.prevY = player.y;
        player.x += player.vx;
        player.y += player.vy;
        player.angle += player.angularVelocity;

        WallHitResult hit = PolygonPhysics.resolveWallCollisions(player, viewW, viewH, hazardActive, hazardType);
        if (hit.verticalImpact > 1.5f || hit.horizontalImpact > 1.5f) {
            playSfx("bounce");
        }

        // Per-wall red hazard hit registration: every distinct wall touch counts as a lost life
        int mask = hit.hazardWallMask;
        int lostThisFrame = 0;
        for (int wi = 0; wi < 4; wi++) {
            int bit = 1 << wi;
            if ((mask & bit) != 0) {
                boolean newlyHit = (prevHazardWallMask & bit) == 0;
                boolean debouncePassed = (now - lastWallHitMs[wi]) >= WALL_HAZARD_DEBOUNCE_MS;
                if (newlyHit || debouncePassed) {
                    lastWallHitMs[wi] = now;
                    lostThisFrame++;
                }
            }
        }
        prevHazardWallMask = mask;

        if (lostThisFrame > 0 && !MODE_ZEN.equals(mode)) {
            playSfx("hazard");
            player.radius = Math.max(10f * densityScale, player.radius - 2f * densityScale * lostThisFrame);
            player.lives = Math.max(0, player.lives - lostThisFrame);
            if (player.lives == 0) {
                gameLost = true;
                loseReason = "OUT OF LIVES!";
            }
        }

        player.angularVelocity = Math.max(-0.4f, Math.min(0.4f, player.angularVelocity * 0.999f));
        stampTrailSegment(player.prevX, player.prevY, player.x, player.y, player.radius, player.numSides, player.angle, (byte) 1);

        frameCounter++;
        if (frameCounter % 5 == 0) {
            completionPct = (clearCount / (float) ownerGrid.length) * 100f;
            if (!backgroundCleared && completionPct >= 97.5f) {
                backgroundCleared = true;
                completionPct = 100f;
                updateSquareRectLocked();
                if (traceCanvas != null) {
                    traceCanvas.drawColor(Color.BLACK);
                }
            }
        }

        if (backgroundCleared) {
            boolean inside = (player.x - player.radius >= squareRect.left)
                    && (player.x + player.radius <= squareRect.right)
                    && (player.y - player.radius >= squareRect.top)
                    && (player.y + player.radius <= squareRect.bottom);
            if (inside) {
                if (parkStartMs < 0) parkStartMs = now;
                if (now - parkStartMs >= PARK_DURATION_MS) {
                    gameWon = true;
                }
            } else {
                parkStartMs = -1L;
            }
        }
    }

    /**
     * Full-touchscreen competitive simulation synced to canonical 800x600 over WebSocket.
     */
    private void stepCompetitiveLocked(long now, float dt) {
        if (!opponentJoined) return;

        if (gameStarted) {
            if (hazardActive) {
                if (now >= hazardEndMs) {
                    hazardActive = false;
                    hazardType = null;
                    nextHazardMs = now + 10000L + (long) (nextCompRandom() * 8000f);
                    if ("blue".equals(localRole)) {
                        hazardSeq++;
                        sendJson("hazard_sync", obj -> {
                            obj.put("seq", hazardSeq);
                            obj.put("active", false);
                        });
                    }
                }
            } else if ("blue".equals(localRole) && now >= nextHazardMs) {
                hazardActive = true;
                hazardType = nextCompRandom() < 0.5f ? "horizontal" : "vertical";
                hazardEndMs = now + HAZARD_DURATION_MS;
                hazardSeq++;
                final String ht = hazardType;
                sendJson("hazard_sync", obj -> {
                    obj.put("seq", hazardSeq);
                    obj.put("active", true);
                    obj.put("hazardType", ht);
                    obj.put("durationMs", HAZARD_DURATION_MS);
                });
            }

            if (hasGreenDot && !dotVisible && "blue".equals(localRole) && now >= nextDotMs) {
                float netX = 60f + nextCompRandom() * (COMP_W - 120f);
                float netY = 60f + nextCompRandom() * (COMP_H - 120f);
                dotX = fromNetX(netX);
                dotY = fromNetY(netY);
                dotVisible = true;
                dotSeq++;
                sendJson("dot_sync", obj -> {
                    obj.put("seq", dotSeq);
                    JSONObject d = new JSONObject();
                    d.put("x", netX);
                    d.put("y", netY);
                    obj.put("dot", d);
                });
            }

            int elapsedSec = (int) ((now - startTimeMs) / 1000L);
            if (timeLimitSec - elapsedSec <= 0) {
                finishCompetitiveMatch("TIME EXPIRED!");
                return;
            }
        }

        if (gameStarted && player.lives == 0 && now >= localRespawnAtMs) {
            respawnLocalPlayerLocked(now);
        }

        if (gameStarted && player.lives > 0) {
            if (now - lastKeyStepMs >= DPAD_COOLDOWN_MS) {
                float step = getSpeedStep();
                boolean moved = false;
                if (keyLeft) { player.vx -= step; moved = true; }
                if (keyRight) { player.vx += step; moved = true; }
                if (keyUp) { player.vy -= step; moved = true; }
                if (keyDown) { player.vy += step; moved = true; }
                if (moved) {
                    lastKeyStepMs = now;
                }
            }
            PolygonPhysics.clampVelocity(player);

            player.prevX = player.x;
            player.prevY = player.y;
            player.x += player.vx * dt;
            player.y += player.vy * dt;
            player.angle += player.angularVelocity * dt;
            player.angularVelocity = Math.max(-0.4f, Math.min(0.4f, (float) (player.angularVelocity * Math.pow(0.999, dt))));

            WallHitResult hit = PolygonPhysics.resolveWallCollisions(player, viewW, viewH, hazardActive, hazardType);
            if (hit.verticalImpact > 1.5f || hit.horizontalImpact > 1.5f) {
                playSfx("bounce");
            }
            if (hit.hitVerticalHazard || hit.hitHorizontalHazard) {
                handleCompetitiveHazardHitLocked(now);
            }

            if (player.lives > 0) {
                byte myOwnerId = (byte) ("blue".equals(localRole) ? 1 : 2);
                stampTrailSegment(player.prevX, player.prevY, player.x, player.y, player.radius, player.numSides, player.angle, myOwnerId);
                localVelLog.push(now, player.vx, player.vy);
            }

            float dotR = 10f * densityScale;
            if (player.lives > 0 && hasGreenDot && dotVisible
                    && Math.hypot(player.x - dotX, player.y - dotY) < player.radius + dotR) {
                playSfx("dot");
                player.radius = Math.min(45f * densityScale, player.radius + 3f * densityScale);
                dotVisible = false;
                nextDotMs = now + 10000L + (long) (nextCompRandom() * 5000f);
                dotSeq++;
                sendJson("dot_collected", obj -> obj.put("seq", dotSeq));
            }
        }

        // Remote player dead-reckoning + soft target blending
        if (oppLaunched) {
            opponent.prevX = opponent.x;
            opponent.prevY = opponent.y;

            opponent.x += opponent.vx * dt;
            opponent.y += opponent.vy * dt;
            opponent.angle += opponent.angularVelocity * dt;
            opponent.angularVelocity = Math.max(-0.4f, Math.min(0.4f, (float) (opponent.angularVelocity * Math.pow(0.999, dt))));

            oppTargetX += opponent.vx * dt;
            oppTargetY += opponent.vy * dt;
            final float blend = 0.18f;
            opponent.x += (oppTargetX - opponent.x) * blend;
            opponent.y += (oppTargetY - opponent.y) * blend;

            oppTargetAngle += opponent.angularVelocity * dt;
            float diff = (float) Math.atan2(Math.sin(oppTargetAngle - opponent.angle), Math.cos(oppTargetAngle - opponent.angle));
            opponent.angle += diff * 0.20f;

            PolygonPhysics.resolveWallCollisions(opponent, viewW, viewH, false, null);

            if (gameStarted) {
                resolveCompetitivePlayerCollisionLocked(now);
            }
        }

        // Emit player_state in canonical 800x600 coordinates
        if (gameStarted && socketClient != null && now - lastStateEmitMs >= 30L) {
            lastStateEmitMs = now;
            sendSeq++;
            sendJson("player_state", obj -> {
                obj.put("seq", sendSeq);
                obj.put("x", toNetX(player.x));
                obj.put("y", toNetY(player.y));
                obj.put("vx", toNetX(player.vx));
                obj.put("vy", toNetY(player.vy));
                obj.put("angle", player.angle);
                obj.put("angularVelocity", player.angularVelocity);
                obj.put("radius", toNetRadius(player.radius));
                obj.put("lives", player.lives);
                obj.put("launched", localLaunched);
            });
        }

        frameCounter++;
        if (frameCounter % 30 == 0 && now - lastCoverageEmitMs >= 350L) {
            lastCoverageEmitMs = now;
            float total = ownerGrid.length;
            bluePct = (blueCount / total) * 100f;
            orangePct = (orangeCount / total) * 100f;
            final float myPct = Math.round(("blue".equals(localRole) ? bluePct : orangePct) * 100f) / 100f;
            sendJson("coverage_update", obj -> obj.put("percent", myPct));

            if (bluePct >= WIN_COMPETITIVE_PCT || orangePct >= WIN_COMPETITIVE_PCT) {
                String winner = bluePct >= WIN_COMPETITIVE_PCT ? "BLUE" : "ORANGE";
                finishCompetitiveMatch(winner + " REACHED 50% CLEARANCE!");
            }
        }
    }

    private void handleCompetitiveHazardHitLocked(long now) {
        if (now < compInvulnUntilMs || now < localShieldUntilMs || player.lives == 0) return;
        compInvulnUntilMs = now + COMP_HAZARD_INVULN_MS;
        player.radius = Math.max(10f * densityScale, player.radius - 2f * densityScale);
        damageLocalPlayerLocked(1, now);
    }

    private void damageLocalPlayerLocked(int amount, long now) {
        player.lives = Math.max(0, player.lives - amount);
        playSfx("hazard");
        if (player.lives == 0) {
            localLaunched = false;
            localRespawnAtMs = now + RESPAWN_DELAY_MS;
            player.vx = 0f;
            player.vy = 0f;
            player.angularVelocity = 0f;
            localVelLog.clear();
        }
    }

    private void respawnLocalPlayerLocked(long now) {
        float rx = viewW * ("blue".equals(localRole) ? 0.35f : 0.65f);
        float ry = viewH * 0.5f;
        float direction = nextCompRandom() * (float) TWO_PI;
        player.x = rx;
        player.y = ry;
        player.prevX = rx;
        player.prevY = ry;
        player.vx = (float) Math.cos(direction) * RESPAWN_SPEED * densityScale;
        player.vy = (float) Math.sin(direction) * RESPAWN_SPEED * densityScale;
        player.angularVelocity = 0.08f;
        player.radius = 22f * densityScale;
        player.lives = compInitialLives;
        localLaunched = true;
        localRespawnAtMs = 0L;
        localShieldUntilMs = now + SPAWN_SHIELD_MS;
    }

    /**
     * Swept-circle player-vs-player collision matching competitiveMode.js.
     * Speeds are normalized to canonical 800x600 units before checking KILL_SPEED / SPEED_TIE_MARGIN.
     */
    private void resolveCompetitivePlayerCollisionLocked(long now) {
        if (!localLaunched || !oppLaunched || now < contactUntilMs) return;

        float sx = player.prevX - opponent.prevX;
        float sy = player.prevY - opponent.prevY;
        float dx = (player.x - opponent.x) - sx;
        float dy = (player.y - opponent.y) - sy;
        float lengthSq = dx * dx + dy * dy;
        float t = lengthSq > 0f ? Math.max(0f, Math.min(1f, -(sx * dx + sy * dy) / lengthSq)) : 0f;
        float reach = player.radius + opponent.radius;
        float closest = (float) Math.hypot(sx + dx * t, sy + dy * t);
        if (closest > reach) return;

        float insideTerm = Math.max(0f, reach * reach - closest * closest);
        float entry = lengthSq > 0f ? Math.max(0f, t - (float) Math.sqrt(insideTerm / lengthSq)) : 0f;
        float nx = sx + dx * entry;
        float ny = sy + dy * entry;
        float length = (float) Math.hypot(nx, ny);
        if (length > 0.001f) {
            nx /= length;
            ny /= length;
        } else {
            nx = 1f;
            ny = 0f;
        }

        float[] mine = localVelLog.peakSince(now, SPEED_MEMORY_MS, player.vx, player.vy, mineVelScratch);
        float[] theirs = oppVelLog.peakSince(now, SPEED_MEMORY_MS, opponent.vx, opponent.vy, theirsVelScratch);
        float mySpeedNet = (float) Math.hypot(mine[0] / Math.max(0.01f, densityScale), mine[1] / Math.max(0.01f, densityScale));
        float theirSpeedNet = (float) Math.hypot(theirs[0] / Math.max(0.01f, densityScale), theirs[1] / Math.max(0.01f, densityScale));
        contactUntilMs = now + CONTACT_COOLDOWN_MS;

        float closing = (mine[0] - theirs[0]) * nx + (mine[1] - theirs[1]) * ny;
        if (closing < 0f) {
            float impulse = (-(1f + player.restitution) * closing) * 0.5f;
            player.vx = mine[0] + impulse * nx;
            player.vy = mine[1] + impulse * ny;
        }
        float overlap = reach - ((player.x - opponent.x) * nx + (player.y - opponent.y) * ny);
        if (overlap > 0f) {
            player.x += nx * overlap * 0.5f;
            player.y += ny * overlap * 0.5f;
        }
        PolygonPhysics.resolveWallCollisions(player, viewW, viewH, false, null);
        localVelLog.clear();

        if (now >= localShieldUntilMs && theirSpeedNet - mySpeedNet > SPEED_TIE_MARGIN) {
            damageLocalPlayerLocked(theirSpeedNet >= KILL_SPEED ? player.lives : 1, now);
        } else {
            playSfx("bounce");
        }
    }

    private interface JsonPopulator {
        void populate(JSONObject obj) throws Exception;
    }

    private void sendJson(String type, JsonPopulator populator) {
        if (socketClient == null) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("type", type);
            if (populator != null) populator.populate(obj);
            socketClient.send(obj);
        } catch (Exception ignored) {
        }
    }

    private void stampTrailSegment(float x0, float y0, float x1, float y1, float radius, int sides, float angle, byte ownerId) {
        if (traceCanvas == null) return;
        float dist = (float) Math.hypot(x1 - x0, y1 - y0);
        int steps = Math.max(1, (int) Math.ceil(dist / Math.max(3f, 4f * densityScale)));
        polyPaint.setColor(Color.BLACK);

        for (int s = 0; s <= steps; s++) {
            float t = s / (float) steps;
            float ix = x0 + (x1 - x0) * t;
            float iy = y0 + (y1 - y0) * t;
            drawPolygonOnCanvas(traceCanvas, ix * TRACE_SCALE, iy * TRACE_SCALE, radius * TRACE_SCALE, sides, angle, polyPaint, null);

            int gx0 = Math.max(0, (int) (((ix - radius) / viewW) * MASK_W));
            int gx1 = Math.min(MASK_W - 1, (int) (((ix + radius) / viewW) * MASK_W));
            int gy0 = Math.max(0, (int) (((iy - radius) / viewH) * MASK_H));
            int gy1 = Math.min(MASK_H - 1, (int) (((iy + radius) / viewH) * MASK_H));
            float rGridX = (radius / viewW) * MASK_W;
            float rGridY = (radius / viewH) * MASK_H;
            float cx = (ix / viewW) * MASK_W;
            float cy = (iy / viewH) * MASK_H;
            for (int gy = gy0; gy <= gy1; gy++) {
                float dy = (gy + 0.5f - cy) / Math.max(0.5f, rGridY);
                for (int gx = gx0; gx <= gx1; gx++) {
                    int idx = gy * MASK_W + gx;
                    if (ownerGrid[idx] != 0) continue;
                    float dx = (gx + 0.5f - cx) / Math.max(0.5f, rGridX);
                    if (dx * dx + dy * dy <= 0.92f) {
                        ownerGrid[idx] = ownerId;
                        clearCount++;
                        if (ownerId == 1) blueCount++;
                        else orangeCount++;
                    }
                }
            }
        }
    }

    /**
     * Exact PC 800x600 plasma algorithm from McDaniel5/HeptaColors/game_files/game/shared.js.
     * Uses double-wrapped elapsed phase angles relative to plasmaEpochMs so it never overflows
     * or turns gray on phones with long uptimes, and omits Bayer stippling so bilinear scaling
     * produces buttery-smooth continuous gradients on every Android device.
     */
    private void updatePlasmaBitmap(long nowMs) {
        if (lastPlasmaMs >= 0L && nowMs - lastPlasmaMs < 16L) return;
        lastPlasmaMs = nowMs;

        final double t = Math.max(0L, nowMs - plasmaEpochMs) * 0.0008;
        final double t1 = t % TWO_PI;
        final double t13 = (t * 1.3) % TWO_PI;
        final double t07 = (t * 0.7) % TWO_PI;
        final double t15 = (t * 1.5 + 2.0) % TWO_PI;
        final double t20 = (t * 2.0 + 4.0) % TWO_PI;
        final double piThird = Math.PI / 3.0;

        for (int x = 0; x < PLASMA_W; x++) {
            plasmaW1[x] = smoothSin(plasmaXCoord[x] + t1);
        }
        for (int y = 0; y < PLASMA_H; y++) {
            plasmaW2[y] = smoothSin(plasmaYCoord[y] + t13);
        }

        int ptr = 0;
        for (int y = 0; y < PLASMA_H; y++) {
            final float yVal = plasmaYCoord[y];
            final float w2 = plasmaW2[y];
            for (int x = 0; x < PLASMA_W; x++) {
                final float w3 = smoothSin(plasmaXCoord[x] + yVal + t07);
                final double phase = (plasmaW1[x] + w2 + w3) * piThird;
                final int r = clamp255(smoothSin(phase + t1) * 100.0f + 128.0f);
                final int g = clamp255(smoothSin(phase + t15) * 100.0f + 128.0f);
                final int b = clamp255(smoothSin(phase + t20) * 100.0f + 128.0f);
                plasmaPixels[ptr++] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        plasmaBitmap.setPixels(plasmaPixels, 0, PLASMA_W, 0, 0, PLASMA_W, PLASMA_H);
    }

    private int clamp255(float v) {
        int iv = Math.round(v);
        if (iv < 0) return 0;
        return Math.min(255, iv);
    }

    private void renderFrame(long nowMs, boolean blackOutPlayer) {
        Canvas c = null;
        try {
            try {
                c = holder.lockHardwareCanvas();
            } catch (Throwable ignored) {
                c = holder.lockCanvas();
            }
            if (c == null) return;
            synchronized (stateLock) {
                drawSceneOnto(c, nowMs, blackOutPlayer);
            }
        } finally {
            if (c != null) holder.unlockCanvasAndPost(c);
        }

        if ((gameWon || gameLost) && !gameOverNotified && listener != null) {
            gameOverNotified = true;
            playSfx(gameWon ? "win" : "lose");
            int elapsedSec = Math.max(0, (int) ((nowMs - startTimeMs - totalPausedMs) / 1000L));
            int timeLeft = Math.max(0, timeLimitSec - elapsedSec);
            int score = 0;
            int levelId = 1;
            boolean save = false;
            String title;
            String reason;

            if (opponentActive) {
                float mine = "blue".equals(localRole) ? bluePct : orangePct;
                float theirs = "blue".equals(localRole) ? orangePct : bluePct;
                if (gameWon && !gameLost) {
                    title = (mine == theirs && !"Opponent disconnected.".equals(loseReason)) ? "DRAW!" : "YOU WIN!";
                } else if (gameLost && !gameWon) {
                    title = "YOU LOSE!";
                } else if (mine > theirs) {
                    title = "YOU WIN!";
                } else if (theirs > mine) {
                    title = "YOU LOSE!";
                } else {
                    title = "DRAW!";
                }
                reason = (loseReason != null && !loseReason.isEmpty() ? loseReason + " " : "")
                        + String.format(Locale.US, "(blue: %.1f%% vs orange: %.1f%%)", bluePct, orangePct);
            } else if (MODE_ZEN.equals(mode)) {
                levelId = PolygonPhysics.zenLevelId(numSides);
                score = gameWon ? PolygonPhysics.calculateZenScore(timeLeft) : 0;
                save = gameWon;
                title = gameWon ? "YOU WIN!" : "GAME OVER";
                reason = gameWon ? "Score: " + score : loseReason;
            } else {
                levelId = PolygonPhysics.arcadeLevelId(numSides);
                score = gameWon ? PolygonPhysics.calculateArcadeScore(player.lives, timeLeft) : 0;
                save = gameWon;
                title = gameWon ? "YOU WIN!" : "GAME OVER";
                reason = gameWon ? "Score: " + score : loseReason;
            }

            final String fTitle = title, fReason = reason;
            final boolean fWon = opponentActive ? "YOU WIN!".equals(title) : gameWon, fSave = save;
            final int fLevel = levelId, fScore = score;
            final double fTime = elapsedSec;
            post(() -> listener.onGameFinished(fTitle, fReason, fWon, fLevel, fScore, fTime, fSave));
        }
    }

    public Bitmap captureSnapshotBitmap() {
        synchronized (stateLock) {
            Bitmap out = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            drawSceneOnto(c, SystemClock.uptimeMillis(), true);
            return out;
        }
    }

    private void drawSceneOnto(Canvas c, long nowMs, boolean blackOutPlayer) {
        updatePlasmaBitmap(nowMs);
        c.drawBitmap(plasmaBitmap, null, fullRect, plasmaPaint);
        if (traceBitmap != null && !traceBitmap.isRecycled()) {
            c.drawBitmap(traceBitmap, null, fullRect, bitmapPaint);
        }

        // Waiting for second player in online competitive mode
        if (MODE_COMPETITIVE_ONLINE.equals(mode) && !opponentJoined && !gameWon && !gameLost) {
            hudPaint.setTextAlign(Paint.Align.CENTER);
            hudPaint.setTextSize(22f * sp);
            hudPaint.setColor(Color.WHITE);
            c.drawText("Waiting for opponent...", viewW / 2f, viewH / 2f - 28f * dp, hudPaint);
            if (waitingRoomCode != null && !waitingRoomCode.isEmpty()) {
                hudPaint.setTextSize(20f * sp);
                hudPaint.setColor(Color.parseColor("#00FFE1"));
                c.drawText("Room code: " + waitingRoomCode, viewW / 2f, viewH / 2f + 12f * dp, hudPaint);
            }
            hudPaint.setTextSize(14f * sp);
            hudPaint.setColor(Color.parseColor("#CBD5E1"));
            c.drawText("Match cannot start until both players join.", viewW / 2f, viewH / 2f + 46f * dp, hudPaint);
            return;
        }

        // Pre-game charge screen
        if (!gameStarted && !gameWon && !gameLost) {
            float chargeRatio = chargeStartMs > 0 ? Math.min(1f, (nowMs - chargeStartMs) / 2000f) : 0f;
            float maxInit = (numSides == 3 ? 26f : 22f) * densityScale;
            float minInit = 12f * densityScale;
            float previewR = maxInit - chargeRatio * (maxInit - minInit);
            if (chargeRatio > 0) player.angle += 0.02f + chargeRatio * 0.25f;

            if (opponentActive && opponent.lives > 0) {
                polyPaint.setColor(Color.parseColor("blue".equals(localRole) ? "#DA9945" : "#38BDF8"));
                strokePaint.setColor(Color.BLACK);
                drawPolygonOnCanvas(c, opponent.x, opponent.y, opponent.radius, opponent.numSides, opponent.angle, polyPaint, strokePaint);
            }

            polyPaint.setColor(opponentActive ? Color.parseColor("blue".equals(localRole) ? "#38BDF8" : "#DA9945") : Color.WHITE);
            strokePaint.setColor(Color.BLACK);
            drawPolygonOnCanvas(c, player.x, player.y, previewR, numSides, player.angle, polyPaint, strokePaint);

            hudPaint.setTextAlign(Paint.Align.CENTER);
            hudPaint.setTextSize(19f * sp);
            hudPaint.setColor(Color.WHITE);
            c.drawText("HOLD & RELEASE TO LAUNCH", viewW / 2f, viewH / 2f - 66f * dp, hudPaint);

            float bw = Math.min(viewW * 0.72f, 240f * dp);
            float bh = 16f * dp;
            float bx = (viewW - bw) / 2f;
            float by = viewH / 2f + 56f * dp;
            polyPaint.setColor(Color.argb(160, 0, 0, 0));
            c.drawRect(bx, by, bx + bw, by + bh, polyPaint);
            strokePaint.setColor(Color.WHITE);
            c.drawRect(bx, by, bx + bw, by + bh, strokePaint);
            if (chargeRatio > 0) {
                polyPaint.setColor(Color.rgb((int) (chargeRatio * 255), (int) ((1f - chargeRatio * 0.5f) * 255), 50));
                c.drawRect(bx + 2, by + 2, bx + 2 + (bw - 4) * chargeRatio, by + bh - 2, polyPaint);
            }
            drawHud(c, nowMs);
            return;
        }

        // Flashing Red Hazard Walls along full touchscreen edges
        if (hazardActive) {
            boolean flash = ((nowMs / 150L) % 2L) == 0L;
            strokePaint.setColor(flash ? Color.RED : Color.rgb(120, 0, 0));
            float strokeW = 8f * dp * 0.6f;
            strokePaint.setStrokeWidth(strokeW);
            float halfW = strokeW * 0.5f;
            if ("horizontal".equals(hazardType) || "all".equals(hazardType)) {
                c.drawLine(0f, halfW, viewW, halfW, strokePaint);
                c.drawLine(0f, viewH - halfW, viewW, viewH - halfW, strokePaint);
            }
            if ("vertical".equals(hazardType) || "all".equals(hazardType)) {
                c.drawLine(halfW, 0f, halfW, viewH, strokePaint);
                c.drawLine(viewW - halfW, 0f, viewW - halfW, viewH, strokePaint);
            }
            strokePaint.setStrokeWidth(2f);
        }

        // Blinking Green Dot
        if (hasGreenDot && dotVisible && !gameWon && !gameLost && ((nowMs / 200L) % 2L) == 0L) {
            float dotR = 10f * densityScale;
            polyPaint.setColor(Color.rgb(0, 255, 100));
            strokePaint.setColor(Color.WHITE);
            c.drawCircle(dotX, dotY, dotR, polyPaint);
            c.drawCircle(dotX, dotY, dotR, strokePaint);
        }

        // Green Parking Win Square (Zen & Arcade only)
        if (!opponentActive && backgroundCleared && !gameLost) {
            polyPaint.setColor(Color.rgb(0, 255, 100));
            strokePaint.setColor(Color.WHITE);
            c.drawRect(squareRect, polyPaint);
            c.drawRect(squareRect, strokePaint);
        }

        // Opponent shape on the same canvas layer
        if (opponentActive && opponent.lives > 0) {
            int oppColor = Color.parseColor("blue".equals(localRole) ? "#DA9945" : "#38BDF8");
            polyPaint.setColor(oppColor);
            strokePaint.setColor(Color.BLACK);
            strokePaint.setStrokeWidth(1.5f);
            drawPolygonOnCanvas(c, opponent.x, opponent.y, opponent.radius, opponent.numSides, opponent.angle, polyPaint, strokePaint);
            strokePaint.setStrokeWidth(2f);
        }

        // Local Player (hidden while knocked out; blinks while spawn-shielded)
        if (!opponentActive || player.lives > 0) {
            boolean shieldBlink = opponentActive && nowMs < localShieldUntilMs && ((nowMs / 120L) % 2L) == 0L;
            int alpha = shieldBlink ? 90 : 255;
            int pColor = blackOutPlayer
                    ? Color.BLACK
                    : (opponentActive
                        ? Color.parseColor("blue".equals(localRole) ? "#38BDF8" : "#DA9945")
                        : Color.WHITE);
            polyPaint.setColor(pColor);
            polyPaint.setAlpha(alpha);
            strokePaint.setColor(Color.BLACK);
            strokePaint.setAlpha(alpha);
            strokePaint.setStrokeWidth(opponentActive ? 1.5f : 2f);
            drawPolygonOnCanvas(c, player.x, player.y, player.radius, player.numSides, player.angle, polyPaint, strokePaint);
            polyPaint.setAlpha(255);
            strokePaint.setAlpha(255);
            strokePaint.setStrokeWidth(2f);
        }

        if (blackOutPlayer) return;

        // Respawn countdown overlay in competitive mode
        if (opponentActive && player.lives == 0 && !gameWon && !gameLost) {
            hudPaint.setTextAlign(Paint.Align.CENTER);
            hudPaint.setTextSize(22f * sp);
            hudPaint.setColor(Color.WHITE);
            float rem = Math.max(0f, (localRespawnAtMs - nowMs) / 1000f);
            c.drawText(String.format(Locale.US, "RESPAWN IN %.1fs", rem), viewW / 2f, viewH / 2f, hudPaint);
        }

        // Larger rounded-corner-safe Pause Button (hidden in competitive mode)
        if (!opponentActive) {
            float rad = 12f * dp;
            c.drawRoundRect(pauseBtnRect, rad, rad, pauseBgPaint);
            strokePaint.setColor(Color.argb(230, 255, 255, 255));
            strokePaint.setStrokeWidth(2.2f * dp * 0.6f);
            c.drawRoundRect(pauseBtnRect, rad, rad, strokePaint);
            strokePaint.setStrokeWidth(2f);
            polyPaint.setColor(Color.WHITE);
            float w = pauseBtnRect.width();
            float h = pauseBtnRect.height();
            c.drawRect(pauseBtnRect.left + w * 0.28f, pauseBtnRect.top + h * 0.25f, pauseBtnRect.left + w * 0.42f, pauseBtnRect.top + h * 0.75f, polyPaint);
            c.drawRect(pauseBtnRect.left + w * 0.58f, pauseBtnRect.top + h * 0.25f, pauseBtnRect.left + w * 0.72f, pauseBtnRect.top + h * 0.75f, polyPaint);
        }

        drawHud(c, nowMs);

        if (!opponentActive && backgroundCleared && !gameWon && !gameLost) {
            hudPaint.setTextAlign(Paint.Align.CENTER);
            hudPaint.setTextSize(18f * sp);
            hudPaint.setColor(Color.rgb(0, 255, 100));
            float bannerY = marginTop() + 92f * sp;
            if (parkStartMs >= 0) {
                float rem = Math.max(0f, (PARK_DURATION_MS - (nowMs - parkStartMs)) / 1000f);
                c.drawText(String.format(Locale.US, "HOLD POSITION! %.1fs", rem), viewW / 2f, bannerY, hudPaint);
            } else {
                c.drawText("STAY IN THE GREEN SQUARE FOR 2s!", viewW / 2f, bannerY, hudPaint);
            }
        }
    }

    private void drawHud(Canvas c, long nowMs) {
        int elapsedSec = gameStarted ? (int) ((nowMs - startTimeMs - totalPausedMs) / 1000L) : 0;
        int timeLeft = Math.max(0, timeLimitSec - elapsedSec);
        String timeStr = String.format(Locale.US, "%02d:%02d", timeLeft / 60, timeLeft % 60);

        float ml = marginLeft();
        float mr = marginRight();
        float mt = marginTop();

        if (opponentActive) {
            int blueLives = "blue".equals(localRole) ? player.lives : opponent.lives;
            int orangeLives = "orange".equals(localRole) ? player.lives : opponent.lives;

            hudPaint.setTextSize(15f * sp);
            float row1Y = mt + 18f * sp;
            float row2Y = mt + 42f * sp;

            hudPaint.setTextAlign(Paint.Align.LEFT);
            hudPaint.setColor(Color.parseColor("#38BDF8"));
            c.drawText(String.format(Locale.US, "BLUE: %.1f%% | Lives: %d", bluePct, blueLives), ml, row1Y, hudPaint);

            hudPaint.setTextAlign(Paint.Align.RIGHT);
            hudPaint.setColor(Color.parseColor("#DA9945"));
            c.drawText(String.format(Locale.US, "ORANGE: %.1f%% | Lives: %d", orangePct, orangeLives), viewW - mr, row1Y, hudPaint);

            hudPaint.setTextAlign(Paint.Align.CENTER);
            hudPaint.setColor(Color.WHITE);
            String center = (waitingRoomCode != null && !waitingRoomCode.isEmpty())
                    ? "Time: " + timeStr + " | Room " + waitingRoomCode
                    : "Time: " + timeStr;
            c.drawText(center, viewW / 2f, row2Y, hudPaint);
        } else {
            // Larger, rounded-corner-safe HUD fonts for Zen & Arcade
            hudPaint.setTextSize(19f * sp);
            hudPaint.setTextAlign(Paint.Align.LEFT);
            hudPaint.setColor(Color.WHITE);
            c.drawText("Time: " + timeStr, ml, mt + 22f * sp, hudPaint);
            c.drawText(String.format(Locale.US, "Cleared: %.2f%%", completionPct), ml, mt + 49f * sp, hudPaint);

            if (MODE_ARCADE.equals(mode)) {
                hudPaint.setTextAlign(Paint.Align.RIGHT);
                hudPaint.setColor(player.lives <= 3 ? Color.rgb(255, 90, 90) : Color.WHITE);
                c.drawText("Lives: " + player.lives, pauseBtnRect.left - 14f * dp, pauseBtnRect.centerY() + 7f * sp, hudPaint);
            }
        }
    }

    private void drawPolygonOnCanvas(Canvas c, float x, float y, float radius, int sides, float angle, Paint fill, Paint stroke) {
        if (scratchVerts.length < sides * 2) {
            scratchVerts = new float[sides * 2];
        }
        PolygonPhysics.fillPolygonVertices(x, y, radius, sides, angle, scratchVerts);
        polyPath.reset();
        polyPath.moveTo(scratchVerts[0], scratchVerts[1]);
        for (int i = 1; i < sides; i++) {
            polyPath.lineTo(scratchVerts[i * 2], scratchVerts[i * 2 + 1]);
        }
        polyPath.close();
        c.drawPath(polyPath, fill);
        if (stroke != null) c.drawPath(polyPath, stroke);
    }
}
