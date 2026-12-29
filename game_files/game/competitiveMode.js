// competitiveMode-v2.js
// Two-player room-code competitive mode for HeptaColors, modeled on ArcadeGame
// - Default shape: Heptagon (7 sides)
// - Integer-only 6-digit room codes
// - Black paint trails for both players; each pixel can only be claimed once
// - Shapes collide: the slower one loses a life; very fast hits knock it out
// - 4 lives each; a knocked-out shape respawns after a short delay
// - First shape to reach 50% clearance wins; otherwise full timer decides
// - Server-synchronized two-wall red hazards (horizontal/vertical) & green dots
// - Controls: WASD or Arrow keys to move, Hold & release Enter to launch
// - Dead-reckoning + soft target blending for smooth remote player motion

import { WS_URL } from '/config.js';

const SCREEN_W = typeof SCREEN_WIDTH !== 'undefined' ? SCREEN_WIDTH : 800;
const SCREEN_H = typeof SCREEN_HEIGHT !== 'undefined' ? SCREEN_HEIGHT : 600;
const BORDER_T = typeof BORDER_THICKNESS !== 'undefined' ? BORDER_THICKNESS : 4;
const PLASMA_W = typeof PLASMA_WIDTH !== 'undefined' ? PLASMA_WIDTH : 200;
const PLASMA_H = typeof PLASMA_HEIGHT !== 'undefined' ? PLASMA_HEIGHT : 150;
const TRAIL_COLOR = 'rgb(0, 0, 0)';
const WIN_COVERAGE_PCT = 50;

// Collision & respawn tuning (speeds are pixels per 60 fps frame, maxSpeed is 30)
const KILL_SPEED = 22;            // faster shape at or above this knocks the other out
const SPEED_TIE_MARGIN = 1;       // speeds closer than this: nobody loses a life
const CONTACT_COOLDOWN_MS = 600;  // one judgement per collision
const SPEED_MEMORY_MS = 250;      // compare speeds from just before the impact
const RESPAWN_DELAY_MS = 1500;
const SPAWN_SHIELD_MS = 2000;     // no damage right after respawning
const RESPAWN_SPEED = 6;

function normalizeIntegerRoomCode(code) {
    if (code === null || code === undefined) return null;
    const digitsOnly = String(code).replace(/\D+/g, '').slice(0, 6);
    return digitsOnly.length === 6 ? digitsOnly : null;
}

function fallbackPolygonPoints(cx, cy, radius, sides, angle) {
    const pts = [];
    for (let i = 0; i < sides; i++) {
        const a = angle + (i * 2 * Math.PI) / sides;
        pts.push({
            x: cx + Math.cos(a) * radius,
            y: cy + Math.sin(a) * radius
        });
    }
    return pts;
}

function drawPolygonPath(ctx, pts) {
    if (!pts || pts.length === 0) return;
    ctx.beginPath();
    ctx.moveTo(pts[0].x, pts[0].y);
    for (let i = 1; i < pts.length; i++) {
        ctx.lineTo(pts[i].x, pts[i].y);
    }
    ctx.closePath();
}

function stampPoly(ctx, pts, fillStyle) {
    drawPolygonPath(ctx, pts);
    ctx.fillStyle = fillStyle;
    ctx.fill();
}

function drawPlasmaFallback(ctx, imgData, ts) {
    const data = imgData.data;
    const t = ts * 0.0015;
    for (let y = 0; y < PLASMA_H; y++) {
        for (let x = 0; x < PLASMA_W; x++) {
            const v =
                Math.sin(x * 0.04 + t) +
                Math.sin(y * 0.05 - t * 0.8) +
                Math.sin((x + y) * 0.03 + t * 0.5);
            const idx = (y * PLASMA_W + x) * 4;
            data[idx] = Math.floor(35 + 25 * Math.sin(v + 0.5));
            data[idx + 1] = Math.floor(55 + 35 * Math.sin(v + 2.0));
            data[idx + 2] = Math.floor(110 + 50 * Math.sin(v + 4.0));
            data[idx + 3] = 255;
        }
    }
    ctx.putImageData(imgData, 0, 0);
}

export class CompetitiveGame {
    constructor(canvas, { roomCode = null, sides = 7, callbacks = {} } = {}) {
        this.canvas = canvas;
        this.ctx = canvas.getContext('2d');
        this.width = canvas.width || SCREEN_W;
        this.height = canvas.height || SCREEN_H;

        this.callbacks = callbacks;
        this.requestedRoomCode = normalizeIntegerRoomCode(roomCode);
        this.requestedSides = 7; // Start as a heptagon

        // Arcade-aligned ruleset
        this.numSides = 7; // Heptagon
        this.hasGreenDot = true;
        this.fourWallHazard = false; // Two-wall hazard mode (horizontal or vertical)
        this.initialLives = 4;
        this.timeLimit = 120;
        this.speedStep = 4;
        this.maxSpeed = 30;
        this.minRadius = 10;
        this.maxRadius = 45;
        this.maxInitialRadius = 22;
        this.minInitialRadius = 12;
        this.restitution = 0.9;
        this.friction = 0.3;

        // Session & network state
        this.ws = null;
        this.roomCode = null;
        this.role = null; // 'blue' or 'orange'
        this.seed = 1;
        this.rngState = 1;
        this.sendSeq = 0;

        this.isRunning = true;
        this.isPaused = false;
        this.matchActive = false;
        this.gameOverShown = false;
        this.rafId = null;
        this.lastFrameTs = null;

        this.gameStarted = false;
        this.enterPressedTime = null;
        this.startTime = null;
        this.frameCount = 0;

        // Plasma + per-player black paint layers + shared ownership mask
        this.plasmaCanvas = document.createElement('canvas');
        this.plasmaCanvas.width = PLASMA_W;
        this.plasmaCanvas.height = PLASMA_H;
        this.plasmaCtx = this.plasmaCanvas.getContext('2d');
        this.plasmaImgData = this.plasmaCtx.createImageData(PLASMA_W, PLASMA_H);

        // One owner per pixel (0 = unpainted, 1 = p1, 2 = p2) and a matching black layer
        this.owner = new Uint8Array(this.width * this.height);
        this.paintedCount = { blue: 0, orange: 0 };

        this.claimedCanvas = document.createElement('canvas');
        this.claimedCanvas.width = this.width;
        this.claimedCanvas.height = this.height;
        this.claimedCtx = this.claimedCanvas.getContext('2d', { willReadFrequently: true });
        this.paintImage = this.claimedCtx.createImageData(this.width, this.height);

        this.coverage = { blue: 0, orange: 0 };

        // Synchronized two-wall red hazard & green dot state
        this.hazardActive = false;
        this.hazardType = null; // 'horizontal' | 'vertical'
        this.hazardEndTime = 0;
        this.nextHazardTime = 0;
        this.hazardSeq = 0;
        this.greenDot = null;
        this.nextDotSpawnTime = 0;
        this.dotSeq = 0;

        // Players
        this.players = {
            blue: this.createPlayer('blue', '#38bdf8', this.width * 0.35, this.height * 0.5),
            orange: this.createPlayer('orange', '#da9945', this.width * 0.65, this.height * 0.5)
        };

        this.keyTimers = {
            ArrowLeft: 0, ArrowRight: 0, ArrowUp: 0, ArrowDown: 0,
            KeyA: 0, KeyD: 0, KeyW: 0, KeyS: 0
        };
        this.keysPressed = {};
        this.swipeStart = null;
this.swipeThreshold = 22;
this.swipeCooldownMs = 90;
this.lastSwipeTs = 0;
this.touchCharging = false;

        this.lastSentStateTs = 0;
        this.lastSentCoverageTs = 0;
        this.invulnUntil = 0;
        this.contactUntil = 0;

        this.bindEvents();
        this.resetPaintLayers();
        this.connect();

        // Start rendering immediately so waiting/lobby states are never transparent
        this.rafId = requestAnimationFrame((ts) => this.update(ts));
    }

    resetPaintLayers() {
        this.owner.fill(0);
        this.paintImage.data.fill(0);
        this.paintedCount = { blue: 0, orange: 0 };
        this.coverage = { blue: 0, orange: 0 };

        // Only the border walls start out black (they never count toward coverage)
        this.claimedCtx.clearRect(0, 0, this.width, this.height);
        this.claimedCtx.fillStyle = TRAIL_COLOR;
        this.claimedCtx.fillRect(0, 0, this.width, BORDER_T);
        this.claimedCtx.fillRect(0, this.height - BORDER_T, this.width, BORDER_T);
        this.claimedCtx.fillRect(0, 0, BORDER_T, this.height);
        this.claimedCtx.fillRect(this.width - BORDER_T, 0, BORDER_T, this.height);
    }

    stopLaunchChargeSound() {
        if (typeof sounds === 'undefined' || !sounds) return;
        try {
            if (typeof sounds.stopCharge === 'function') sounds.stopCharge();
            if (typeof sounds.stop === 'function') sounds.stop('launch');
            if (sounds.activeChargeAudio && typeof sounds.activeChargeAudio.pause === 'function') {
                sounds.activeChargeAudio.pause();
                sounds.activeChargeAudio.currentTime = 0;
            }
            if (sounds.chargeAudio && typeof sounds.chargeAudio.pause === 'function') {
                sounds.chargeAudio.pause();
                sounds.chargeAudio.currentTime = 0;
            }
            const pool = sounds.buffers || sounds.sounds || sounds.audio || null;
            if (pool && pool.launch && typeof pool.launch.pause === 'function') {
                pool.launch.pause();
                pool.launch.currentTime = 0;
            }
        } catch {}
    }

    createPlayer(role, color, x, y) {
        const radius = this.maxInitialRadius;
        return {
            role,
            color,
            x,
            y,
            prevX: x,
            prevY: y,
            targetX: x,
            targetY: y,
            targetAngle: 0,
            vx: 0,
            vy: 0,
            angle: 0,
            angularVelocity: 0,
            radius,
            lives: this.initialLives,
            launched: false,
            respawnAt: 0,
            shieldUntil: 0,
            paintX: null,
            paintY: null,
            velocityLog: [],
            syncedOnce: false,
            lastSeq: 0
        };
    }

    getInertia(radius) {
        return 0.5 * radius ** 2 * (1 - (2 / 3) * Math.sin(Math.PI / this.numSides) ** 2);
    }

    getPolyPoints(x, y, radius, angle) {
        if (typeof getRotatedPolygonPoints === 'function') {
            return getRotatedPolygonPoints(x, y, radius, this.numSides, angle);
        }
        return fallbackPolygonPoints(x, y, radius, this.numSides, angle);
    }

    stampPolyOn(ctx, pts, style) {
        if (typeof stampPolygon === 'function') {
            stampPolygon(ctx, pts, style);
            return;
        }
        stampPoly(ctx, pts, style);
    }

    seedRng(seed) {
        this.seed = seed >>> 0 || 1;
        this.rngState = this.seed;
    }

    nextRandom() {
        let t = (this.rngState += 0x6d2b79f5);
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    }

    bindEvents() {
        this.boundKeyDown = (e) => {
            if (!this.isRunning || this.gameOverShown) return;
            if (['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'Space'].includes(e.code)) {
                e.preventDefault();
            }
            if (e.code === 'Enter') {
                e.preventDefault();
                if (e.repeat) return; // Ignore auto-repeat so charge sound doesn't re-trigger
                if (this.matchActive && !this.gameStarted && this.enterPressedTime === null) {
                    this.enterPressedTime = performance.now();
                    if (typeof sounds !== 'undefined' && sounds.startCharge) {
                        try { sounds.startCharge('launch'); } catch {}
                    }
                }
                return;
            }
            this.keysPressed[e.code] = true;
        };

        this.boundKeyUp = (e) => {
            if (e.code === 'Enter') {
                this.stopLaunchChargeSound();
                if (this.matchActive && !this.gameStarted && this.enterPressedTime !== null) {
                    this.launchLocalPlayer(performance.now());
                }
                return;
            }
            this.keysPressed[e.code] = false;
        };

        this.boundBlur = () => {
            this.stopLaunchChargeSound();
            this.keysPressed = {};
        };

        window.addEventListener('keydown', this.boundKeyDown);
        window.addEventListener('keyup', this.boundKeyUp);
        window.addEventListener('blur', this.boundBlur);

        this.canvas.style.touchAction = 'none';

        // On-screen arrow buttons: they press the same "keys" as the keyboard
        this.padAbort = new AbortController();
        const signal = this.padAbort.signal;
        this.canvas.parentElement.classList.add('has-dpad');
        this.canvas.parentElement.querySelectorAll('#dpad button').forEach((btn) => {
            const code = btn.dataset.code;
            const press = (e) => {
                e.preventDefault();
                if (!this.isRunning || this.gameOverShown || !this.matchActive) return;
                this.keysPressed[code] = true;
            };
            const release = () => { this.keysPressed[code] = false; };
            btn.addEventListener('pointerdown', press, { signal });
            for (const type of ['pointerup', 'pointercancel', 'lostpointercapture']) {
                btn.addEventListener(type, release, { signal });
            }
            btn.addEventListener('contextmenu', (e) => e.preventDefault(), { signal });
        });

this.applySwipeImpulse = (dx, dy, now) => {
    const local = this.players?.[this.role];
    if (!local || local.lives === 0) return;

    const len = Math.hypot(dx, dy);
    if (!len) return;

    const strength = Math.min(2, Math.max(1, len / 60));
    local.vx += (dx / len) * this.speedStep * strength;
    local.vy += (dy / len) * this.speedStep * strength;

    const speed = Math.hypot(local.vx, local.vy);
    if (speed > this.maxSpeed) {
        local.vx = (local.vx / speed) * this.maxSpeed;
        local.vy = (local.vy / speed) * this.maxSpeed;
    }

    this.lastSwipeTs = now;
};

this.boundPointerDown = (e) => {
    const local = this.players?.[this.role];
    if (!this.isRunning || this.gameOverShown || !this.matchActive || !local || local.lives === 0) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;

    try { this.canvas.setPointerCapture(e.pointerId); } catch {}
    this.swipeStart = { x: e.clientX, y: e.clientY, pointerId: e.pointerId };

    if (!this.gameStarted && this.enterPressedTime === null) {
        this.enterPressedTime = performance.now();
        this.touchCharging = true;
        if (typeof sounds !== 'undefined' && sounds.startCharge) {
            try { sounds.startCharge('launch'); } catch {}
        }
    }
};

this.boundPointerMove = (e) => {
    const local = this.players?.[this.role];
    if (!this.swipeStart || e.pointerId !== this.swipeStart.pointerId) return;
    if (!this.isRunning || this.gameOverShown || !this.matchActive || !this.gameStarted || !local || local.lives === 0) return;

    const now = performance.now();
    if (now - this.lastSwipeTs < this.swipeCooldownMs) return;

    const dx = e.clientX - this.swipeStart.x;
    const dy = e.clientY - this.swipeStart.y;
    if (Math.hypot(dx, dy) < this.swipeThreshold) return;

    this.applySwipeImpulse(dx, dy, now);
    this.swipeStart.x = e.clientX;
    this.swipeStart.y = e.clientY;
};

const finishPointer = (e) => {
    if (!this.swipeStart || e.pointerId !== this.swipeStart.pointerId) return;

    const local = this.players?.[this.role];
    const now = performance.now();
    const dx = e.clientX - this.swipeStart.x;
    const dy = e.clientY - this.swipeStart.y;

    if (this.matchActive && !this.gameOverShown && this.gameStarted && local && local.lives > 0 &&
        Math.hypot(dx, dy) >= this.swipeThreshold && now - this.lastSwipeTs >= this.swipeCooldownMs) {
        this.applySwipeImpulse(dx, dy, now);
    }

    if (this.touchCharging) {
        this.touchCharging = false;
        this.stopLaunchChargeSound();
        if (this.matchActive && !this.gameStarted && this.enterPressedTime !== null) {
            this.launchLocalPlayer(now);
        }
    }

    this.swipeStart = null;
};

this.boundPointerUp = finishPointer;
this.boundPointerCancel = finishPointer;

this.canvas.addEventListener('pointerdown', this.boundPointerDown);
this.canvas.addEventListener('pointermove', this.boundPointerMove);
this.canvas.addEventListener('pointerup', this.boundPointerUp);
this.canvas.addEventListener('pointercancel', this.boundPointerCancel);
    }

    connect() {
        this.matchStarted = false;
this.isClosingIntentional = false;
this.errorMessage = null;

        this.callbacks.onStatus?.('Connecting to competitive server...');
        this.ws = new WebSocket(WS_URL);

        this.ws.addEventListener('open', () => {
            if (this.requestedRoomCode) {
                this.callbacks.onStatus?.(`Joining room ${this.requestedRoomCode}...`);
                this.send({ type: 'join_room', code: this.requestedRoomCode, codeFormat: 'integer6', digits: 6 });
            } else {
                this.callbacks.onStatus?.('Creating 6-digit room...');
                this.send({ type: 'create_room', sides: this.requestedSides, codeFormat: 'integer', digits: 6 });
            }
        });

        this.ws.addEventListener('message', (ev) => {
            let msg;
            try {
                msg = JSON.parse(ev.data);
            } catch {
                return;
            }
            this.handleMessage(msg);
        });

        this.ws.addEventListener('error', () => {
            this.callbacks.onStatus?.('WebSocket error. Trust the server HTTPS cert first.');
        });

        this.ws.addEventListener('close', () => {
            if (this.isClosingIntentional) return;
    if (!this.matchStarted && !this.matchActive) {
        this.callbacks.onStatus?.('Connection closed before match started.');
        this.callbacks.onExitToMenu?.(this.errorMessage);
        return;
    }
    if (this.matchActive && !this.gameOverShown) {
        this.finishMatch('Connection lost.');
    }
        });
    }

    send(payload) {
        if (this.ws && this.ws.readyState === WebSocket.OPEN) {
            this.ws.send(JSON.stringify(payload));
        }
    }

    handleMessage(msg) {
        switch (msg.type) {
            case 'room_created':
                this.roomCode = normalizeIntegerRoomCode(msg.code) || String(msg.code);
                this.role = msg.role;
                this.numSides = 7;
                this.seedRng(msg.config?.seed || 1);
                this.callbacks.onRoomCreated?.(this.roomCode);
                this.callbacks.onStatus?.(`Room ${this.roomCode} ready — waiting for ORANGE...`);
                break;

            case 'match_start':
                this.matchStarted = true;
    this.roomCode = normalizeIntegerRoomCode(msg.code) || String(msg.code);
                this.roomCode = normalizeIntegerRoomCode(msg.code) || String(msg.code);
                this.role = msg.role;
                this.numSides = 7;
                this.timeLimit = msg.config?.durationSec || 120;
                this.seedRng(msg.config?.seed || 1);
                this.resetMatchState(performance.now());
                this.callbacks.onMatchStart?.({ code: this.roomCode, role: this.role, config: msg.config });
                this.callbacks.onStatus?.(`Match started! You are ${this.role.toUpperCase()} — hold Enter to launch.`);
                break;

            case 'player_state': {
                const other = this.players[msg.from];
                if (!other || msg.from === this.role) break;
                if (typeof msg.seq === 'number' && msg.seq <= (other.lastSeq || 0)) break;
                other.lastSeq = typeof msg.seq === 'number' ? msg.seq : other.lastSeq;

                other.targetX = msg.x;
                other.targetY = msg.y;
                other.targetAngle = msg.angle;
                other.vx = msg.vx;
                other.vy = msg.vy;
                other.angularVelocity = msg.angularVelocity ?? 0;
                other.radius = msg.radius ?? other.radius;
                other.lives = msg.lives ?? other.lives;
                other.launched = Boolean(msg.launched) && other.lives > 0;

                const dist = Math.hypot(msg.x - other.x, msg.y - other.y);
                if (!other.syncedOnce || dist > 90) {
                    other.prevX = msg.x;
                    other.prevY = msg.y;
                    other.x = msg.x;
                    other.y = msg.y;
                    other.angle = msg.angle;
                    other.syncedOnce = true;
                }

                // Paint only between positions the opponent really reported, never predicted ones
                if (other.launched && this.matchActive) {
                    this.logVelocity(other, performance.now());
                    this.stampTrail(msg.from, other.paintX ?? msg.x, other.paintY ?? msg.y, msg.x, msg.y, other.radius, msg.angle);
                    other.paintX = msg.x;
                    other.paintY = msg.y;
                } else {
                    // Knocked out: forget the anchor so no line is painted to the respawn point
                    other.paintX = null;
                    other.paintY = null;
                    other.velocityLog = [];
                }
                break;
            }

            case 'hazard_sync': {
                const seq = typeof msg.seq === 'number' ? msg.seq : this.hazardSeq + 1;
                if (seq < this.hazardSeq) break;
                this.hazardSeq = seq;
                this.hazardActive = Boolean(msg.active);
                this.hazardType = msg.active ? (msg.hazardType === 'vertical' ? 'vertical' : 'horizontal') : null;
                const durationMs = typeof msg.durationMs === 'number' ? msg.durationMs : 5000;
                this.hazardEndTime = this.hazardActive ? performance.now() + durationMs : 0;
                break;
            }

            case 'dot_sync': {
                const seq = typeof msg.seq === 'number' ? msg.seq : this.dotSeq + 1;
                if (seq < this.dotSeq) break;
                this.dotSeq = seq;
                if (msg.dot && typeof msg.dot.x === 'number' && typeof msg.dot.y === 'number') {
                    this.greenDot = { x: msg.dot.x, y: msg.dot.y };
                } else {
                    this.greenDot = null;
                }
                break;
            }

            case 'dot_collected':
                this.greenDot = null;
                this.nextDotSpawnTime = performance.now() + 10000 + this.nextRandom() * 5000;
                break;

            case 'coverage_update':
                if (msg.from === 'blue' || msg.from === 'orange') {
                    this.coverage[msg.from] = msg.percent;
                    if (msg.percent >= WIN_COVERAGE_PCT && !this.gameOverShown) {
                        this.finishMatch(`${msg.from.toUpperCase()} REACHED ${WIN_COVERAGE_PCT}% CLEARANCE!`);
                    }
                }
                break;

            case 'opponent_disconnected':
                if (!this.gameOverShown) {
                    this.finishMatch('Opponent disconnected.');
                }
                break;

            case 'error':
                const message = msg.message || 'Room not found';
    this.errorMessage = message;
    this.callbacks.onStatus?.(`Error: ${message}`);
    this.callbacks.onRoomError?.(message);
    if (!this.matchStarted) {
        this.abortJoinAndReturnToMenu(message);
    }
    break;
        }
    }

    resetMatchState(now) {
        this.swipeStart = null;
        this.touchCharging = false;
        this.resetPaintLayers();
        this.players.blue = this.createPlayer('blue', '#38bdf8', this.width * 0.35, this.height * 0.5);
        this.players.orange = this.createPlayer('orange', '#da9945', this.width * 0.65, this.height * 0.5);
        this.matchActive = true;
        this.gameStarted = false;
        this.gameOverShown = false;
        this.enterPressedTime = null;
        this.stopLaunchChargeSound();
        this.startTime = now;
        this.lastFrameTs = now;
        this.sendSeq = 0;
        this.hazardActive = false;
        this.hazardType = null;
        this.hazardEndTime = 0;
        this.hazardSeq = 0;
        this.nextHazardTime = now + 10000 + this.nextRandom() * 8000;
        this.greenDot = null;
        this.dotSeq = 0;
        this.nextDotSpawnTime = now + 10000 + this.nextRandom() * 5000;
        this.frameCount = 0;
        this.invulnUntil = 0;
        this.contactUntil = 0;
    }

    launchLocalPlayer(timestamp) {
        const p = this.players[this.role];
        if (!p) return;

        this.stopLaunchChargeSound();
        const holdDuration = Math.min(2000, timestamp - this.enterPressedTime);
        const chargeRatio = holdDuration / 2000;
        const launchAngle = this.nextRandom() * Math.PI * 2;
        const speed = 4 + chargeRatio * (this.maxSpeed - 4);

        p.vx = Math.cos(launchAngle) * speed;
        p.vy = Math.sin(launchAngle) * speed;
        p.radius = Math.round(this.maxInitialRadius - chargeRatio * (this.maxInitialRadius - this.minInitialRadius));
        const spinDir = this.nextRandom() < 0.5 ? 1 : -1;
        p.angularVelocity = spinDir * (0.05 + chargeRatio * (0.38 - 0.05));
        p.launched = true;
        p.syncedOnce = true;

        this.gameStarted = true;
        this.startTime = timestamp;
        this.enterPressedTime = null;
        this.nextHazardTime = timestamp + 10000 + this.nextRandom() * 8000;
        this.nextDotSpawnTime = timestamp + 10000 + this.nextRandom() * 5000;
    }

    stampTrail(role, x0, y0, x1, y1, radius, angle) {
        const dist = Math.hypot(x1 - x0, y1 - y0);
        const steps = Math.max(1, Math.ceil(dist / 4));
        const id = role === 'blue' ? 1 : 2;
        for (let i = 0; i <= steps; i++) {
            const t = i / steps;
            const ix = x0 + (x1 - x0) * t;
            const iy = y0 + (y1 - y0) * t;
            this.claimPolygon(role, id, this.getPolyPoints(ix, iy, radius, angle));
        }
    }

    // Claims the pixels whose centre lies inside the (convex) polygon and that nobody owns yet.
    // Pixels are either fully black or untouched, so there are no see-through edges.
    claimPolygon(role, id, pts) {
        const xs = pts.map((p) => p.x);
        const ys = pts.map((p) => p.y);
        const left = Math.max(BORDER_T, Math.floor(Math.min(...xs)));
        const right = Math.min(this.width - BORDER_T - 1, Math.ceil(Math.max(...xs)));
        const top = Math.max(BORDER_T, Math.floor(Math.min(...ys)));
        const bottom = Math.min(this.height - BORDER_T - 1, Math.ceil(Math.max(...ys)));
        let added = 0;

        for (let y = top; y <= bottom; y++) {
            for (let x = left; x <= right; x++) {
                const index = y * this.width + x;
                if (this.owner[index] !== 0) continue;

                let positive = false, negative = false;
                for (let i = 0; i < pts.length; i++) {
                    const a = pts[i];
                    const b = pts[(i + 1) % pts.length];
                    const cross = (b.x - a.x) * (y + 0.5 - a.y) - (b.y - a.y) * (x + 0.5 - a.x);
                    if (cross > 0) positive = true;
                    else if (cross < 0) negative = true;
                }
                if (positive && negative) continue; // outside

                this.owner[index] = id;
                this.paintImage.data[index * 4 + 3] = 255; // RGB is already 0: pure black
                added++;
            }
        }

        if (added > 0) {
            this.paintedCount[role] += added;
            // Border pixels are transparent in paintImage, so only upload the inner dirty area
            this.claimedCtx.putImageData(this.paintImage, 0, 0, left, top, right - left + 1, bottom - top + 1);
        }
    }

    resolveWallCollisions(player, now, emitHazard = false) {
        const walls = [
            { nx:  1, ny:  0, vertical: true,  depth: (p) => -p.x },
            { nx: -1, ny:  0, vertical: true,  depth: (p) => p.x - this.width },
            { nx:  0, ny:  1, vertical: false, depth: (p) => -p.y },
            { nx:  0, ny: -1, vertical: false, depth: (p) => p.y - this.height }
        ];
        const I = this.getInertia(player.radius);
        let impactV = 0;
        let impactH = 0;

        for (const w of walls) {
            const pts = this.getPolyPoints(player.x, player.y, player.radius, player.angle);
            let maxDepth = 0;
            for (const p of pts) maxDepth = Math.max(maxDepth, w.depth(p));
            if (maxDepth <= 0) continue;

            let cx = 0, cy = 0, count = 0;
            for (const p of pts) {
                if (w.depth(p) > maxDepth - 1) {
                    cx += p.x;
                    cy += p.y;
                    count++;
                }
            }
            const rx = cx / count - player.x;
            const ry = cy / count - player.y;

            player.x += w.nx * maxDepth;
            player.y += w.ny * maxDepth;

            const cvx = player.vx - player.angularVelocity * ry;
            const cvy = player.vy + player.angularVelocity * rx;
            const vn = cvx * w.nx + cvy * w.ny;
            if (vn >= 0) continue;

            const rn = rx * w.ny - ry * w.nx;
            const j = (-(1 + this.restitution) * vn) / (1 + (rn * rn) / I);
            player.vx += j * w.nx;
            player.vy += j * w.ny;
            player.angularVelocity += (rn * j) / I;

            const tx = -w.ny, ty = w.nx;
            const cvx2 = player.vx - player.angularVelocity * ry;
            const cvy2 = player.vy + player.angularVelocity * rx;
            const vt = cvx2 * tx + cvy2 * ty;
            const rt = rx * ty - ry * tx;
            let jt = -vt / (1 + (rt * rt) / I);
            jt = Math.max(-this.friction * j, Math.min(this.friction * j, jt));
            player.vx += jt * tx;
            player.vy += jt * ty;
            player.angularVelocity += (rt * jt) / I;

            if (w.vertical) {
                impactV = Math.max(impactV, -vn);
                if (emitHazard && this.hazardActive && this.hazardType === 'vertical') {
                    this.handleLocalHazardHit(player, now);
                }
            } else {
                impactH = Math.max(impactH, -vn);
                if (emitHazard && this.hazardActive && this.hazardType === 'horizontal') {
                    this.handleLocalHazardHit(player, now);
                }
            }
        }

        if (emitHazard && (impactV > 1.5 || impactH > 1.5) && typeof sounds !== 'undefined' && sounds.play) {
            try { sounds.play('bounce'); } catch {}
        }
    }

    handleLocalHazardHit(player, now) {
        if (now < this.invulnUntil || now < player.shieldUntil || player.lives === 0) return;
        this.invulnUntil = now + 900;
        player.radius = Math.max(this.minRadius, player.radius - 2);
        this.damageLocalPlayer(player, 1, now);
    }

    damageLocalPlayer(player, amount, now) {
        player.lives = Math.max(0, player.lives - amount);
        if (typeof sounds !== 'undefined' && sounds.play) {
            try { sounds.play('hazard'); } catch {}
        }
        if (player.lives === 0) {
            player.launched = false;
            player.respawnAt = now + RESPAWN_DELAY_MS;
            player.vx = 0;
            player.vy = 0;
            player.angularVelocity = 0;
            player.velocityLog = [];
        }
    }

    respawnLocalPlayer(player, now) {
        const x = this.width * (player.role === 'blue' ? 0.35 : 0.65);
        const y = this.height * 0.5;
        const direction = this.nextRandom() * Math.PI * 2;
        Object.assign(player, {
            x, y, prevX: x, prevY: y,
            vx: Math.cos(direction) * RESPAWN_SPEED,
            vy: Math.sin(direction) * RESPAWN_SPEED,
            angularVelocity: 0.08,
            radius: this.maxInitialRadius,
            lives: this.initialLives,
            launched: true,
            respawnAt: 0,
            shieldUntil: now + SPAWN_SHIELD_MS
        });
    }

    logVelocity(player, now) {
        player.velocityLog = player.velocityLog.filter((s) => now - s.t <= SPEED_MEMORY_MS);
        player.velocityLog.push({ t: now, vx: player.vx, vy: player.vy });
    }

    // Fastest velocity seen just before now, so an already-bounced update can't flip the result
    impactVelocity(player, now) {
        let best = { vx: player.vx, vy: player.vy };
        for (const s of player.velocityLog) {
            if (now - s.t <= SPEED_MEMORY_MS && Math.hypot(s.vx, s.vy) > Math.hypot(best.vx, best.vy)) best = s;
        }
        return best;
    }

    // Each client judges only its own shape: it bounces itself and removes its own lives
    resolvePlayerCollision(local, remote, now) {
        if (!local.launched || !remote.launched || now < this.contactUntil) return;

        // Swept circle test, so fast shapes can't pass through each other between frames
        const sx = local.prevX - remote.prevX;
        const sy = local.prevY - remote.prevY;
        const dx = (local.x - remote.x) - sx;
        const dy = (local.y - remote.y) - sy;
        const lengthSq = dx * dx + dy * dy;
        const t = lengthSq > 0 ? Math.max(0, Math.min(1, -(sx * dx + sy * dy) / lengthSq)) : 0;
        const reach = local.radius + remote.radius;
        const closest = Math.hypot(sx + dx * t, sy + dy * t);
        if (closest > reach) return;

        // Contact normal (remote -> local) at the moment the two first touched
        const entry = lengthSq > 0 ? Math.max(0, t - Math.sqrt((reach * reach - closest * closest) / lengthSq)) : 0;
        let nx = sx + dx * entry;
        let ny = sy + dy * entry;
        const length = Math.hypot(nx, ny) || 1;
        nx = length > 0.001 ? nx / length : 1;
        ny /= length;

        const mine = this.impactVelocity(local, now);
        const theirs = this.impactVelocity(remote, now);
        const mySpeed = Math.hypot(mine.vx, mine.vy);
        const theirSpeed = Math.hypot(theirs.vx, theirs.vy);
        this.contactUntil = now + CONTACT_COOLDOWN_MS;

        // Equal-mass bounce, applied to our shape only
        const closing = (mine.vx - theirs.vx) * nx + (mine.vy - theirs.vy) * ny;
        if (closing < 0) {
            const impulse = (-(1 + this.restitution) * closing) / 2;
            local.vx = mine.vx + impulse * nx;
            local.vy = mine.vy + impulse * ny;
        }
        const overlap = reach - ((local.x - remote.x) * nx + (local.y - remote.y) * ny);
        if (overlap > 0) {
            local.x += nx * overlap / 2;
            local.y += ny * overlap / 2;
        }
        this.resolveWallCollisions(local, now, false);
        local.velocityLog = [];

        if (now >= local.shieldUntil && theirSpeed - mySpeed > SPEED_TIE_MARGIN) {
            this.damageLocalPlayer(local, theirSpeed >= KILL_SPEED ? local.lives : 1, now);
        } else if (typeof sounds !== 'undefined' && sounds.play) {
            try { sounds.play('bounce'); } catch {}
        }
    }

    computeCoveragePct(role) {
        const total = (this.width - 2 * BORDER_T) * (this.height - 2 * BORDER_T);
        return Number(((this.paintedCount[role] / total) * 100).toFixed(2));
    }

    update(timestamp) {
        if (!this.isRunning) return;

        const rawDt = this.lastFrameTs ? (timestamp - this.lastFrameTs) / (1000 / 60) : 1;
        const dt = Math.min(2.5, Math.max(0.25, rawDt));
        this.lastFrameTs = timestamp;

        // Plasma background
        if (typeof updatePlasmaBackground === 'function') {
            updatePlasmaBackground(timestamp, this.plasmaImgData, this.plasmaCtx);
        } else {
            drawPlasmaFallback(this.plasmaCtx, this.plasmaImgData, timestamp);
        }
        this.ctx.drawImage(this.plasmaCanvas, 0, 0, this.width, this.height);

        // Draw unified non-overlapping black trail layer
        this.ctx.drawImage(this.claimedCanvas, 0, 0);

        if (this.matchActive && !this.gameOverShown) {
            // Synchronized two-wall hazard schedule (P1 leads if server doesn't drive it)
            if (this.gameStarted) {
                if (this.hazardActive) {
                    if (timestamp >= this.hazardEndTime) {
                        this.hazardActive = false;
                        this.hazardType = null;
                        this.nextHazardTime = timestamp + 10000 + this.nextRandom() * 8000;
                        if (this.role === 'blue') {
                            this.hazardSeq += 1;
                            this.send({ type: 'hazard_sync', seq: this.hazardSeq, active: false });
                        }
                    }
                } else if (this.role === 'blue' && timestamp >= this.nextHazardTime) {
                    this.hazardActive = true;
                    this.hazardType = this.nextRandom() < 0.5 ? 'horizontal' : 'vertical';
                    this.hazardEndTime = timestamp + 5000;
                    this.hazardSeq += 1;
                    this.send({
                        type: 'hazard_sync',
                        seq: this.hazardSeq,
                        active: true,
                        hazardType: this.hazardType,
                        durationMs: 5000
                    });
                }

                // Synchronized green dots (P1 spawns if server doesn't drive it)
                if (this.hasGreenDot && !this.greenDot && this.role === 'blue' && timestamp >= this.nextDotSpawnTime) {
                    this.greenDot = {
                        x: 60 + this.nextRandom() * (this.width - 120),
                        y: 60 + this.nextRandom() * (this.height - 120)
                    };
                    this.dotSeq += 1;
                    this.send({ type: 'dot_sync', seq: this.dotSeq, dot: this.greenDot });
                }
            }

            const elapsed = this.startTime ? Math.floor((timestamp - this.startTime) / 1000) : 0;
            const timeLeft = Math.max(0, this.timeLimit - elapsed);
            if (this.gameStarted && timeLeft === 0) {
                this.finishMatch('TIME EXPIRED!');
            }

            // Local player simulation
            const local = this.players[this.role];
            if (local && this.gameStarted && local.lives === 0 && timestamp >= local.respawnAt) {
                this.respawnLocalPlayer(local, timestamp);
            }
            if (local && this.gameStarted && local.lives > 0) {
                const leftBool =
                    (this.keysPressed['ArrowLeft'] && timestamp - this.keyTimers['ArrowLeft'] > 80) ||
                    (this.keysPressed['KeyA'] && timestamp - this.keyTimers['KeyA'] > 80);
                const rightBool =
                    (this.keysPressed['ArrowRight'] && timestamp - this.keyTimers['ArrowRight'] > 80) ||
                    (this.keysPressed['KeyD'] && timestamp - this.keyTimers['KeyD'] > 80);
                const upBool =
                    (this.keysPressed['ArrowUp'] && timestamp - this.keyTimers['ArrowUp'] > 80) ||
                    (this.keysPressed['KeyW'] && timestamp - this.keyTimers['KeyW'] > 80);
                const downBool =
                    (this.keysPressed['ArrowDown'] && timestamp - this.keyTimers['ArrowDown'] > 80) ||
                    (this.keysPressed['KeyS'] && timestamp - this.keyTimers['KeyS'] > 80);

                if (leftBool) {
                    local.vx -= this.speedStep;
                    this.keyTimers['ArrowLeft'] = timestamp;
                    this.keyTimers['KeyA'] = timestamp;
                }
                if (rightBool) {
                    local.vx += this.speedStep;
                    this.keyTimers['ArrowRight'] = timestamp;
                    this.keyTimers['KeyD'] = timestamp;
                }
                if (upBool) {
                    local.vy -= this.speedStep;
                    this.keyTimers['ArrowUp'] = timestamp;
                    this.keyTimers['KeyW'] = timestamp;
                }
                if (downBool) {
                    local.vy += this.speedStep;
                    this.keyTimers['ArrowDown'] = timestamp;
                    this.keyTimers['KeyS'] = timestamp;
                }

                const speed = Math.hypot(local.vx, local.vy);
                if (speed > this.maxSpeed) {
                    local.vx = (local.vx / speed) * this.maxSpeed;
                    local.vy = (local.vy / speed) * this.maxSpeed;
                }

                local.prevX = local.x;
                local.prevY = local.y;
                local.x += local.vx * dt;
                local.y += local.vy * dt;
                local.angle += local.angularVelocity * dt;
                local.angularVelocity = Math.max(-0.4, Math.min(0.4, local.angularVelocity * Math.pow(0.999, dt)));

                this.resolveWallCollisions(local, timestamp, true);
                if (local.lives > 0) {
                    this.stampTrail(this.role, local.prevX, local.prevY, local.x, local.y, local.radius, local.angle);
                    this.logVelocity(local, timestamp);
                }

                // Green dot pickup
                if (local.lives > 0 && this.greenDot && Math.hypot(local.x - this.greenDot.x, local.y - this.greenDot.y) < local.radius + 10) {
                    if (typeof sounds !== 'undefined' && sounds.play) {
                        try { sounds.play('dot'); } catch {}
                    }
                    local.radius = Math.min(this.maxRadius, local.radius + 3);
                    this.greenDot = null;
                    this.nextDotSpawnTime = timestamp + 10000 + this.nextRandom() * 5000;
                    this.dotSeq += 1;
                    this.send({ type: 'dot_collected', seq: this.dotSeq });
                }

            }

            // Remote player dead-reckoning + soft target blending
            const remoteRole = this.role === 'blue' ? 'orange' : this.role === 'orange' ? 'blue' : null;
            const remote = remoteRole ? this.players[remoteRole] : null;
            if (remote && remote.launched) {
                remote.prevX = remote.x;
                remote.prevY = remote.y;

                remote.x += remote.vx * dt;
                remote.y += remote.vy * dt;
                remote.angle += remote.angularVelocity * dt;
                remote.angularVelocity = Math.max(-0.4, Math.min(0.4, remote.angularVelocity * Math.pow(0.999, dt)));

                if (typeof remote.targetX === 'number' && typeof remote.targetY === 'number') {
                    remote.targetX += remote.vx * dt;
                    remote.targetY += remote.vy * dt;
                    const blend = 0.18;
                    remote.x += (remote.targetX - remote.x) * blend;
                    remote.y += (remote.targetY - remote.y) * blend;
                }

                if (typeof remote.targetAngle === 'number') {
                    remote.targetAngle += remote.angularVelocity * dt;
                    const diff = Math.atan2(
                        Math.sin(remote.targetAngle - remote.angle),
                        Math.cos(remote.targetAngle - remote.angle)
                    );
                    remote.angle += diff * 0.2;
                }

                this.resolveWallCollisions(remote, timestamp, false);

                if (local && this.gameStarted) this.resolvePlayerCollision(local, remote, timestamp);
            }

            // Sent after collisions, and also while knocked out so the opponent knows
            if (local && this.gameStarted) {
                if (timestamp - this.lastSentStateTs >= 30) {
                    this.lastSentStateTs = timestamp;
                    this.sendSeq += 1;
                    this.send({
                        type: 'player_state',
                        seq: this.sendSeq,
                        x: local.x,
                        y: local.y,
                        vx: local.vx,
                        vy: local.vy,
                        angle: local.angle,
                        angularVelocity: local.angularVelocity,
                        radius: local.radius,
                        lives: local.lives,
                        launched: local.launched
                    });
                }
            }

            this.frameCount++;
            if (this.frameCount % 30 === 0 && timestamp - this.lastSentCoverageTs >= 350) {
                this.lastSentCoverageTs = timestamp;
                if (this.role) {
                    this.coverage[this.role] = this.computeCoveragePct(this.role);
                    this.send({ type: 'coverage_update', percent: this.coverage[this.role] });
                }
                if (this.coverage.blue >= WIN_COVERAGE_PCT || this.coverage.orange >= WIN_COVERAGE_PCT) {
                    const winner = this.coverage.blue >= WIN_COVERAGE_PCT ? 'BLUE' : 'ORANGE';
                    this.finishMatch(`${winner} REACHED ${WIN_COVERAGE_PCT}% CLEARANCE!`);
                }
            }
        }

        // Render two-wall red hazards
        if (this.hazardActive) {
            const flash = Math.floor(timestamp / 150) % 2 === 0;
            this.ctx.strokeStyle = flash ? 'rgb(255, 0, 0)' : 'rgb(120, 0, 0)';
            this.ctx.lineWidth = 6;
            this.ctx.beginPath();
            if (this.hazardType === 'horizontal') {
                this.ctx.moveTo(0, 3); this.ctx.lineTo(this.width, 3);
                this.ctx.moveTo(0, this.height - 3); this.ctx.lineTo(this.width, this.height - 3);
            } else if (this.hazardType === 'vertical') {
                this.ctx.moveTo(3, 0); this.ctx.lineTo(3, this.height);
                this.ctx.moveTo(this.width - 3, 0); this.ctx.lineTo(this.width - 3, this.height);
            }
            this.ctx.stroke();
        }

        // Render green dot
        if (this.greenDot && Math.floor(timestamp / 200) % 2 === 0) {
            this.ctx.fillStyle = 'rgb(0, 255, 100)';
            this.ctx.strokeStyle = '#FFFFFF';
            this.ctx.lineWidth = 2;
            this.ctx.beginPath();
            this.ctx.arc(this.greenDot.x, this.greenDot.y, 10, 0, Math.PI * 2);
            this.ctx.fill();
            this.ctx.stroke();
        }

        // Render players
        for (const role of ['blue', 'orange']) {
            const p = this.players[role];
            if (p.lives === 0) continue; // knocked out, waiting to respawn
            const isLocalCharge = role === this.role && this.matchActive && !this.gameStarted && this.enterPressedTime !== null;
            const chargeRatio = isLocalCharge ? Math.min(1, (timestamp - this.enterPressedTime) / 2000) : 0;
            const radius = isLocalCharge
                ? this.maxInitialRadius - chargeRatio * (this.maxInitialRadius - this.minInitialRadius)
                : p.radius;
            const angle = isLocalCharge ? p.angle + 0.02 + chargeRatio * 0.25 : p.angle;

            const pts = this.getPolyPoints(p.x, p.y, radius, angle);
            const blinking = timestamp < p.shieldUntil && Math.floor(timestamp / 120) % 2 === 0;
            this.ctx.globalAlpha = blinking ? 0.35 : 1;
            this.stampPolyOn(this.ctx, pts, p.color);
            this.ctx.strokeStyle = '#000000';
            this.ctx.lineWidth = 1.5;
            this.ctx.stroke();
            this.ctx.globalAlpha = 1;
        }

        const me = this.players[this.role];
        if (this.matchActive && me && me.lives === 0) {
            this.ctx.textAlign = 'center';
            this.ctx.fillStyle = '#FFFFFF';
            this.ctx.font = 'bold 26px Arial';
            this.ctx.fillText(`RESPAWN IN ${Math.max(0, (me.respawnAt - timestamp) / 1000).toFixed(1)}s`, this.width / 2, this.height / 2);
        }

        if (this.matchActive && !this.gameStarted) {
            const chargeRatio = this.enterPressedTime !== null ? Math.min(1, (timestamp - this.enterPressedTime) / 2000) : 0;
            this.ctx.textAlign = 'center';
            this.ctx.fillStyle = '#FFFFFF';
            this.ctx.font = 'bold 26px Arial';
            this.ctx.fillText('HOLD & RELEASE ENTER TO LAUNCH', this.width / 2, this.height / 2 - 75);

            const barW = 240, barH = 16;
            const bx = (this.width - barW) / 2, by = this.height / 2 + 55;
            this.ctx.fillStyle = 'rgba(0, 0, 0, 0.6)';
            this.ctx.fillRect(bx, by, barW, barH);
            this.ctx.strokeStyle = '#FFFFFF';
            this.ctx.strokeRect(bx, by, barW, barH);
            if (chargeRatio > 0) {
                this.ctx.fillStyle = `rgb(${Math.floor(chargeRatio * 255)}, ${Math.floor((1 - chargeRatio * 0.5) * 255)}, 50)`;
                this.ctx.fillRect(bx + 2, by + 2, (barW - 4) * chargeRatio, barH - 4);
            }
        }

        // HUD
        const elapsed = this.startTime ? Math.floor((timestamp - this.startTime) / 1000) : 0;
        const timeLeft = Math.max(0, this.timeLimit - elapsed);
        this.ctx.fillStyle = '#FFFFFF';
        this.ctx.font = 'bold 18px Arial';
        this.ctx.textAlign = 'left';
        this.ctx.fillText(`BLUE: ${this.coverage.blue.toFixed(1)}% | Lives: ${this.players.blue.lives}`, 14, 28);
        this.ctx.textAlign = 'right';
        this.ctx.fillText(`ORANGE: ${this.coverage.orange.toFixed(1)}% | Lives: ${this.players.orange.lives}`, this.width - 14, 28);
        this.ctx.textAlign = 'center';
        const timerStr = `${Math.floor(timeLeft / 60).toString().padStart(2, '0')}:${(timeLeft % 60).toString().padStart(2, '0')}`;
        this.ctx.fillText(`${timerStr}${this.roomCode ? ` | Room ${this.roomCode}` : ''}`, this.width / 2, 28);

        this.rafId = requestAnimationFrame((ts) => this.update(ts));
    }

    abortJoinAndReturnToMenu(message = null) {
    if (this.isClosingIntentional && !this.ws && !this.rafId) return;

    this.isClosingIntentional = true;
    this.matchStarted = false;
    this.matchActive = false;
    this.isRunning = false;
    this.swipeStart = null;
    this.touchCharging = false;
    this.stopLaunchChargeSound();

    if (this.rafId) {
        cancelAnimationFrame(this.rafId);
        this.rafId = null;
    }

    window.removeEventListener('keydown', this.boundKeyDown);
    window.removeEventListener('keyup', this.boundKeyUp);
    window.removeEventListener('blur', this.boundBlur);
        this.padAbort.abort();
        this.canvas.parentElement.classList.remove('has-dpad');
    this.canvas.removeEventListener('pointerdown', this.boundPointerDown);
    this.canvas.removeEventListener('pointermove', this.boundPointerMove);
    this.canvas.removeEventListener('pointerup', this.boundPointerUp);
    this.canvas.removeEventListener('pointercancel', this.boundPointerCancel);

    if (this.ws) {
        const socket = this.ws;
        this.ws = null;
        socket.onopen = null;
        socket.onmessage = null;
        socket.onerror = null;
        socket.onclose = null;
        if (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING) {
            socket.close(1000, message || 'Room join aborted');
        }
    }

    this.callbacks.onExitToMenu?.(message || this.errorMessage);
}

    finishMatch(reason) {
        this.swipeStart = null;
        this.touchCharging = false;
        if (this.gameOverShown) return;
        this.gameOverShown = true;
        this.matchActive = false;
        this.stopLaunchChargeSound();

        if (this.role) this.coverage[this.role] = this.computeCoveragePct(this.role);

        let title = 'DRAW!';
        if (this.coverage.blue >= WIN_COVERAGE_PCT && this.coverage.blue > this.coverage.orange) title = 'BLUE WINS!';
        else if (this.coverage.orange >= WIN_COVERAGE_PCT && this.coverage.orange > this.coverage.blue) title = 'ORANGE WINS!';
        else if (this.coverage.blue > this.coverage.orange) title = 'BLUE WINS!';
        else if (this.coverage.orange > this.coverage.blue) title = 'ORANGE WINS!';

        // Show the result from this player's point of view
        if (this.role && title !== 'DRAW!') {
            title = title.startsWith(this.role.toUpperCase()) ? 'YOU WIN!' : 'YOU LOSE!';
        }

        const subtitle = `${reason} (blue: ${this.coverage.blue.toFixed(1)}% vs orange: ${this.coverage.orange.toFixed(1)}%)`;
        document.getElementById('pauseMenu')?.classList.remove('active');
        document.getElementById('gameOverMenu')?.classList.remove('active');

        const menuEl = document.getElementById('compGameOverMenu');
        const titleEl = document.getElementById('compGameOverTitle');
        const reasonEl = document.getElementById('compGameOverReason');
        if (titleEl) titleEl.textContent = title;
        if (reasonEl) reasonEl.textContent = subtitle;
        menuEl?.classList.add('active');
        this.callbacks.onGameOver?.({ title, subtitle, coverage: { ...this.coverage } });
    }

    destroy() {
        this.isRunning = false;
        this.matchActive = false;
        this.stopLaunchChargeSound();
        if (this.rafId) {
            cancelAnimationFrame(this.rafId);
            this.rafId = null;
        }
        window.removeEventListener('keydown', this.boundKeyDown);
        window.removeEventListener('keyup', this.boundKeyUp);
        window.removeEventListener('blur', this.boundBlur);
        this.padAbort.abort();
        this.canvas.parentElement.classList.remove('has-dpad');
        this.isClosingIntentional = true;
        if (this.ws && this.ws.readyState < WebSocket.CLOSING) {
            this.ws.close();
        }
        this.touchCharging = false;
this.swipeStart = null;
this.canvas.removeEventListener('pointerdown', this.boundPointerDown);
this.canvas.removeEventListener('pointermove', this.boundPointerMove);
this.canvas.removeEventListener('pointerup', this.boundPointerUp);
this.canvas.removeEventListener('pointercancel', this.boundPointerCancel);
    }
}