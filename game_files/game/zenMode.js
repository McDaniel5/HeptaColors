class ZenGame {
    constructor(canvas, polygonSides = 9) {
        this.canvas = canvas;
        this.ctx = canvas.getContext('2d');
        this.numSides = Math.max(3, Math.min(9, polygonSides));
        this.polygonRadius = 22;
        this.speedStep = 1;
        this.timeLimit = 180;
        this.parkDurationMs = 2000;
        this.maxSpeed = 40;

        this.restitution = 1;
        this.friction = 0.3;
        this.inertia = 0.5 * this.polygonRadius ** 2 * (1 - (2 / 3) * Math.sin(Math.PI / this.numSides) ** 2);

        this.plasmaCanvas = document.createElement('canvas');
        this.plasmaCanvas.width = PLASMA_WIDTH;
        this.plasmaCanvas.height = PLASMA_HEIGHT;
        this.plasmaCtx = this.plasmaCanvas.getContext('2d');
        this.plasmaImgData = this.plasmaCtx.createImageData(PLASMA_WIDTH, PLASMA_HEIGHT);

        this.traceCanvas = document.createElement('canvas');
        this.traceCanvas.width = SCREEN_WIDTH;
        this.traceCanvas.height = SCREEN_HEIGHT;
        this.traceCtx = this.traceCanvas.getContext('2d', { willReadFrequently: true });

        this.traceCtx.fillStyle = 'rgb(0,0,0)';
        this.traceCtx.fillRect(0, 0, SCREEN_WIDTH, BORDER_THICKNESS);
        this.traceCtx.fillRect(0, SCREEN_HEIGHT - BORDER_THICKNESS, SCREEN_WIDTH, BORDER_THICKNESS);
        this.traceCtx.fillRect(0, 0, BORDER_THICKNESS, SCREEN_HEIGHT);
        this.traceCtx.fillRect(SCREEN_WIDTH - BORDER_THICKNESS, 0, BORDER_THICKNESS, SCREEN_HEIGHT);

        this.posX = SCREEN_WIDTH / 2;
        this.posY = SCREEN_HEIGHT / 2;
        this.prevX = this.posX;
        this.prevY = this.posY;
        this.vx = 0;
        this.vy = 0;
        this.angle = 0;
        this.angularVelocity = 0;

        this.backgroundCleared = false;
        this.gameWon = false;
        this.gameLost = false;
        this.gameOverShown = false;
        this.completionPct = 0;
        this.parkStartTime = null;
        this.frameCount = 0;

        this.isPaused = false;
        this.pausedAt = null;
        this.rafId = null;

        this.squareSize = 150;
        this.squareRect = {
            x: (SCREEN_WIDTH - this.squareSize) / 2,
            y: (SCREEN_HEIGHT - this.squareSize) / 2,
            w: this.squareSize,
            h: this.squareSize
        };

        this.startTime = performance.now();
        this.keyTimers = { ArrowLeft: 0, ArrowRight: 0, ArrowUp: 0, ArrowDown: 0, KeyA: 0, KeyD: 0, KeyW: 0, KeyS: 0 };
        this.keysPressed = {};
        this.swipeStart = null;
this.swipeThreshold = 22;
this.swipeCooldownMs = 90;
this.lastSwipeTs = 0;
// In constructor
this.keyRepeatCooldownMs = 200; // up from 80 ms

        this.boundKeyDown = (e) => {
            if ((e.code === 'KeyP' || e.key === 'p' || e.key === 'P' || e.code === 'Escape') && !e.repeat) {
                this.togglePause();
                return;
            }
            if (this.isPaused || this.gameWon || this.gameLost) return;
            this.keysPressed[e.code] = true;
        };
        this.boundKeyUp = (e) => {
            this.keysPressed[e.code] = false;
        };
        window.addEventListener('keydown', this.boundKeyDown);
        window.addEventListener('keyup', this.boundKeyUp);
        this.canvas.style.touchAction = 'none';

        // On-screen arrow buttons: they press the same "keys" as the keyboard
        this.padAbort = new AbortController();
        const signal = this.padAbort.signal;
        this.canvas.parentElement.classList.add('has-dpad');
        this.canvas.parentElement.querySelectorAll('#dpad button').forEach((btn) => {
            const code = btn.dataset.code;
            const press = (e) => {
                e.preventDefault();
                if (this.isPaused || this.gameWon || this.gameLost) return;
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
    const len = Math.hypot(dx, dy);
    if (!len) return;

    const strength = Math.min(2, Math.max(1, len / 60));
    this.vx += (dx / len) * this.speedStep * strength;
    this.vy += (dy / len) * this.speedStep * strength;

    const speed = Math.hypot(this.vx, this.vy);
    if (speed > this.maxSpeed) {
        this.vx = (this.vx / speed) * this.maxSpeed;
        this.vy = (this.vy / speed) * this.maxSpeed;
    }

    this.lastSwipeTs = now;
};

const isInteractiveUiTarget = (target) =>
    Boolean(target?.closest?.('button, a, select, input, textarea, label, .overlay.active, #snapshotBar.active, .top-header'));

this.boundPointerDown = (e) => {
    if (!this.isRunning || this.gameWon || this.gameLost) return;
    if (e.pointerType === 'mouse' && e.button !== 0) return;

    // Pause button still uses canvas coordinates
    if (e.target === this.canvas && isPointInPauseButton(this.canvas, e.clientX, e.clientY)) {
        e.preventDefault();
        this.swipeStart = null;
        this.touchCharging = false;
        this.togglePause();
        return;
    }

    if (this.isPaused || this.touchControlMode !== 'swipe') return;
    if (isInteractiveUiTarget(e.target)) return;

    if (e.target === this.canvas) {
        try { this.canvas.setPointerCapture(e.pointerId); } catch {}
    }
    this.swipeStart = { x: e.clientX, y: e.clientY, pointerId: e.pointerId };
};

this.boundPointerMove = (e) => {
    if (!this.swipeStart || e.pointerId !== this.swipeStart.pointerId) return;
    if (!this.isRunning || this.isPaused || this.gameWon || this.gameLost) return;
    if (this.touchControlMode !== 'swipe') return;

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

    const now = performance.now();
    const dx = e.clientX - this.swipeStart.x;
    const dy = e.clientY - this.swipeStart.y;

    if (this.isRunning && !this.isPaused && !this.gameWon && !this.gameLost &&
        Math.hypot(dx, dy) >= this.swipeThreshold && now - this.lastSwipeTs >= this.swipeCooldownMs) {
        this.applySwipeImpulse(dx, dy, now);
    }
    this.swipeStart = null;
};

this.boundPointerUp = finishPointer;
this.boundPointerCancel = finishPointer;

this.canvas.addEventListener('pointerdown', this.boundPointerDown);
this.canvas.addEventListener('pointermove', this.boundPointerMove);
this.canvas.addEventListener('pointerup', this.boundPointerUp);
this.canvas.addEventListener('pointercancel', this.boundPointerCancel);

        this.isRunning = true;

    this.touchControlMode = 'swipe';
this.tiltDeadzoneDeg = 12;
this.lastTiltTs = 0;
this.tiltCooldownMs = 120;

this.boundDeviceOrientation = (e) => {
    if (this.touchControlMode !== 'tilt') return;
    if (!this.isRunning || this.isPaused || this.gameWon || this.gameLost) return;
    if (typeof this.gameStarted === 'boolean' && !this.gameStarted) return;

    const now = performance.now();
    if (now - this.lastTiltTs < this.tiltCooldownMs) return;

    if (typeof e.gamma !== 'number' || typeof e.beta !== 'number') return;

    // Map device axes to screen axes (portrait and landscape)
    const rotation = ((screen.orientation?.angle ?? window.orientation ?? 0) + 360) % 360;
    let x = e.gamma; // left/right
    let y = e.beta;  // forward/back
    if (rotation === 90) [x, y] = [e.beta, -e.gamma];
    else if (rotation === 270) [x, y] = [-e.beta, e.gamma];
    else if (rotation === 180) [x, y] = [-e.gamma, -e.beta];

    // The first reading is the neutral position: however the player holds the device
    if (!this.tiltNeutral || this.tiltNeutral.rotation !== rotation) {
        this.tiltNeutral = { x, y, rotation };
        return;
    }
    const gamma = x - this.tiltNeutral.x;
    const beta = y - this.tiltNeutral.y;

    // Circular deadzone, so every direction is treated the same
    const tilt = Math.hypot(gamma, beta);
    if (tilt < this.tiltDeadzoneDeg) return;

    // Push along the exact tilt direction, with the same strength at any angle
    const target = this.players?.[this.role] ?? this;
    target.vx += (gamma / tilt) * this.speedStep;
    target.vy += (beta / tilt) * this.speedStep;

    const speed = Math.hypot(target.vx, target.vy);
    if (speed > this.maxSpeed) {
        target.vx = (target.vx / speed) * this.maxSpeed;
        target.vy = (target.vy / speed) * this.maxSpeed;
    }

    this.lastTiltTs = now;
};

this.setTouchControlMode = (mode) => {
    this.touchControlMode = mode === 'tilt' ? 'tilt' : 'swipe';
    this.swipeStart = null;
    this.touchCharging = false;
    this.tiltNeutral = null;

    window.removeEventListener('deviceorientation', this.boundDeviceOrientation);
    if (this.touchControlMode === 'tilt') {
        window.addEventListener('deviceorientation', this.boundDeviceOrientation);
    }
};
    }

    resetRunState() {
        this.swipeStart = null;
        this.enterPressedTime = null;
    this.posX = SCREEN_WIDTH / 2;
    this.posY = SCREEN_HEIGHT / 2;
    this.prevX = this.posX;
    this.prevY = this.posY;
    this.vx = 0;
    this.vy = 0;
    this.angle = 0;
    this.angularVelocity = 0;

    this.backgroundCleared = false;
    this.gameWon = false;
    this.gameLost = false;
    this.gameOverShown = false;
    this.scoreSubmitted = false;
    this.completionPct = 0;
    this.parkStartTime = null;
    this.frameCount = 0;
    this.isPaused = false;
    this.pausedAt = null;
    this.startTime = performance.now();
    this.traceCtx = this.traceCanvas.getContext('2d', { willReadFrequently: true });
}

    async submitScore({ level_id, points, time_sec, platform }) {
    if (this.scoreSubmitted) return;

    const token = localStorage.getItem('hepta_jwt_token');
    if (!token) {
        console.warn('No JWT token found; skipping score submission.');
        return;
    }

    const apiBase = window.API_BASE_URL ?? '';
    const payload = { level_id, points, time_sec, platform };

    try {
        const response = await fetch(`${apiBase}/api/scores`, {
            method: 'POST',
            headers: {
                'Content-Type': 'application/json',
                'Authorization': `Bearer ${token}`
            },
            body: JSON.stringify(payload)
        });

        const data = await response.json().catch(() => ({}));
        if (!response.ok) {
            console.error('Failed to submit score:', response.status, data.error || data);
            return;
        }
        this.scoreSubmitted = true;
    } catch (err) {
        console.error('Network error submitting score:', err);
    }
}

drawScene(timestamp, { blackOutPlayer = false } = {}) {
    updatePlasmaBackground(timestamp, this.plasmaImgData, this.plasmaCtx);
    this.ctx.imageSmoothingEnabled = true;
    this.ctx.drawImage(this.plasmaCanvas, 0, 0, SCREEN_WIDTH, SCREEN_HEIGHT);
    this.ctx.drawImage(this.traceCanvas, 0, 0);

    if (this.backgroundCleared && !this.gameLost) {
        this.ctx.fillStyle = 'rgb(0, 255, 100)';
        this.ctx.fillRect(this.squareRect.x, this.squareRect.y, this.squareRect.w, this.squareRect.h);
        this.ctx.strokeStyle = '#FFFFFF';
        this.ctx.lineWidth = 2;
        this.ctx.strokeRect(this.squareRect.x, this.squareRect.y, this.squareRect.w, this.squareRect.h);
    }

    const playerPts = getRotatedPolygonPoints(this.posX, this.posY, this.polygonRadius, this.numSides, this.angle);
    stampPolygon(this.ctx, playerPts, blackOutPlayer ? '#000000' : '#FFFFFF');
    this.ctx.strokeStyle = '#000000';
    this.ctx.lineWidth = 1;
    this.ctx.beginPath();
    this.ctx.moveTo(playerPts[0].x, playerPts[0].y);
    for (let i = 1; i < playerPts.length; i++) this.ctx.lineTo(playerPts[i].x, playerPts[i].y);
    this.ctx.closePath();
    this.ctx.stroke();
}

renderForSnapshot({ blackOutPlayer = true } = {}) {
    const ts = this.pausedAt ?? performance.now();
    this.drawScene(ts, { blackOutPlayer });
}

    togglePause() {
        this.swipeStart = null;
        this.tiltNeutral = null; // recalibrate after resuming
        if (!this.isRunning || this.gameWon || this.gameLost) return;

        if (!this.isPaused) {
            this.isPaused = true;
            this.pausedAt = performance.now();
            this.keysPressed = {};
            if (this.rafId) {
                cancelAnimationFrame(this.rafId);
                this.rafId = null;
            }
            document.getElementById('pauseMenu')?.classList.add('active');
            this.rafId = requestAnimationFrame((ts) => this.update(ts));
        } else {
            const now = performance.now();
            const pauseDelta = this.pausedAt !== null ? now - this.pausedAt : 0;

            if (this.startTime !== null) this.startTime += pauseDelta;
            if (this.parkStartTime !== null) this.parkStartTime += pauseDelta;
            for (const k of Object.keys(this.keyTimers)) {
                if (this.keyTimers[k] > 0) this.keyTimers[k] += pauseDelta;
            }

            this.pausedAt = null;
            this.isPaused = false;
            document.getElementById('pauseMenu')?.classList.remove('active');
            this.rafId = requestAnimationFrame((ts) => this.update(ts));
        }
    }

    showGameOverOverlay(title, subtitle, soundName) {
        if (this.gameOverShown) return;
        this.gameOverShown = true;
        this.isPaused = false;
        //if (soundName) sounds.play(soundName);

        document.getElementById('pauseMenu')?.classList.remove('active');
        const titleEl = document.getElementById('gameOverTitle');
        const reasonEl = document.getElementById('gameOverReason');
        if (titleEl) titleEl.textContent = title;
        if (reasonEl) reasonEl.textContent = subtitle;
        document.getElementById('gameOverMenu')?.classList.add('active');
    }

    resolveWallCollisions() {
        const walls = [
            { nx:  1, ny:  0, depth: p => -p.x },                  // left
            { nx: -1, ny:  0, depth: p =>  p.x - SCREEN_WIDTH },   // right
            { nx:  0, ny:  1, depth: p => -p.y },                  // top
            { nx:  0, ny: -1, depth: p =>  p.y - SCREEN_HEIGHT }   // bottom
        ];
        const I = this.inertia;

        for (const w of walls) {
            const pts = getRotatedPolygonPoints(this.posX, this.posY, this.polygonRadius, this.numSides, this.angle);

            let maxDepth = 0;
            for (const p of pts) maxDepth = Math.max(maxDepth, w.depth(p));
            if (maxDepth <= 0) continue;

            // Contact point = average of the (nearly) deepest vertices
            let cx = 0, cy = 0, count = 0;
            for (const p of pts) {
                if (w.depth(p) > maxDepth - 1) { cx += p.x; cy += p.y; count++; }
            }
            const rx = cx / count - this.posX;
            const ry = cy / count - this.posY;

            // Push out of the wall
            this.posX += w.nx * maxDepth;
            this.posY += w.ny * maxDepth;

            // Velocity of the contact point: v + ω × r
            const cvx = this.vx - this.angularVelocity * ry;
            const cvy = this.vy + this.angularVelocity * rx;
            const vn = cvx * w.nx + cvy * w.ny;
            if (vn >= 0) continue; // already separating

            // Normal impulse
            const rn = rx * w.ny - ry * w.nx;                 // r × n
            const j = -(1 + this.restitution) * vn / (1 + rn * rn / I);
            this.vx += j * w.nx;
            this.vy += j * w.ny;
            this.angularVelocity += rn * j / I;

            // Friction impulse along the wall tangent
            const tx = -w.ny, ty = w.nx;
            const cvx2 = this.vx - this.angularVelocity * ry;
            const cvy2 = this.vy + this.angularVelocity * rx;
            const vt = cvx2 * tx + cvy2 * ty;
            const rt = rx * ty - ry * tx;                     // r × t
            let jt = -vt / (1 + rt * rt / I);
            jt = Math.max(-this.friction * j, Math.min(this.friction * j, jt)); // Coulomb limit
            this.vx += jt * tx;
            this.vy += jt * ty;
            this.angularVelocity += rt * jt / I;
        }
    }

    checkCompletion() {
        const imgData = this.traceCtx.getImageData(0, 0, SCREEN_WIDTH, SCREEN_HEIGHT);
        const data = imgData.data;
        let unpainted = 0;
        for (let i = 3; i < data.length; i += 4) {
            if (data[i] === 0) unpainted++;
        }
        const totalPixels = SCREEN_WIDTH * SCREEN_HEIGHT;
        this.completionPct = ((totalPixels - unpainted) / totalPixels) * 100;
        if (unpainted <= 20 || this.completionPct >= 99.999) {
            this.backgroundCleared = true;
            this.completionPct = 100.0;
            this.traceCtx.fillStyle = 'rgb(0,0,0)';
            this.traceCtx.fillRect(0, 0, SCREEN_WIDTH, SCREEN_HEIGHT);
        }
    }

    update(timestamp) {
        if (!this.isRunning) return;

        if (this.isPaused) {
            const elapsedPaused = this.pausedAt !== null ? timestamp - this.pausedAt : 0;
            const visualTs = (this.startTime ?? timestamp) + elapsedPaused;
            this.drawScene(visualTs, { blackOutPlayer: false });
            this.rafId = requestAnimationFrame((ts) => this.update(ts));
            drawCanvasPauseButton(this.ctx, SCREEN_WIDTH, SCREEN_HEIGHT, this.isPaused);
            return;
        }

        // Run at 60 steps per second, whatever the screen's refresh rate
        const STEP_MS = 1000 / 60;
        this.stepAcc = (this.stepAcc ?? 0) + (timestamp - (this.lastFrameTs ?? timestamp - STEP_MS));
        this.lastFrameTs = timestamp;
        if (this.stepAcc < STEP_MS - 1) {
            this.rafId = requestAnimationFrame((ts) => this.update(ts));
            return;
        }
        this.stepAcc = Math.min(this.stepAcc - STEP_MS, STEP_MS);

        const elapsedSeconds = Math.floor((timestamp - this.startTime) / 1000);
        const timeLeft = Math.max(0, this.timeLimit - elapsedSeconds);

        if (timeLeft === 0) this.gameLost = true;

        if (!this.gameWon && !this.gameLost) {
            // 1. Keyboard Input
           const cd = this.keyRepeatCooldownMs;
const left_bool  = (this.keysPressed['ArrowLeft']  && timestamp - this.keyTimers['ArrowLeft']  > cd) || (this.keysPressed['KeyA'] && timestamp - this.keyTimers['KeyA'] > cd);
const right_bool = (this.keysPressed['ArrowRight'] && timestamp - this.keyTimers['ArrowRight'] > cd) || (this.keysPressed['KeyD'] && timestamp - this.keyTimers['KeyD'] > cd);
const up_bool    = (this.keysPressed['ArrowUp']    && timestamp - this.keyTimers['ArrowUp']    > cd) || (this.keysPressed['KeyW'] && timestamp - this.keyTimers['KeyW'] > cd);
const down_bool  = (this.keysPressed['ArrowDown']  && timestamp - this.keyTimers['ArrowDown']  > cd) || (this.keysPressed['KeyS'] && timestamp - this.keyTimers['KeyS'] > cd);
            if (left_bool) {
                this.vx -= this.speedStep; this.keyTimers['ArrowLeft'] = timestamp; this.keyTimers['KeyA'] = timestamp;
            }
            if (right_bool) {
                this.vx += this.speedStep; this.keyTimers['ArrowRight'] = timestamp; this.keyTimers['KeyD'] = timestamp;
            }
            if (up_bool) {
                this.vy -= this.speedStep; this.keyTimers['ArrowUp'] = timestamp; this.keyTimers['KeyW'] = timestamp;
            }
            if (down_bool) {
                this.vy += this.speedStep; this.keyTimers['ArrowDown'] = timestamp; this.keyTimers['KeyS'] = timestamp;
            }

            // 2. Clamp Input Velocity Before Moving
            const preBounceSpeed = Math.hypot(this.vx, this.vy);
            if (preBounceSpeed > this.maxSpeed) {
                this.vx = (this.vx / preBounceSpeed) * this.maxSpeed;
                this.vy = (this.vy / preBounceSpeed) * this.maxSpeed;
            }

            this.prevX = this.posX;
            this.prevY = this.posY;

            // 2. Movement & Orientation Bounce Physics
            this.posX += this.vx;
            this.posY += this.vy;
            this.angle += this.angularVelocity;

            this.resolveWallCollisions();

            this.angularVelocity = Math.max(-0.4, Math.min(0.4, this.angularVelocity));
            this.angularVelocity *= 0.999;

            // 3. Multi-Step Interpolation Stamping
            const dist = Math.hypot(this.posX - this.prevX, this.posY - this.prevY);
            const steps = Math.max(1, Math.floor(dist / 4));
            for (let i = 0; i <= steps; i++) {
                const stepT = i / steps;
                const ix = this.prevX + (this.posX - this.prevX) * stepT;
                const iy = this.prevY + (this.posY - this.prevY) * stepT;
                const pts = getRotatedPolygonPoints(ix, iy, this.polygonRadius, this.numSides, this.angle);
                stampPolygon(this.traceCtx, pts, 'rgb(0,0,0)');
            }

            this.frameCount++;
            if (this.frameCount % 5 === 0 && !this.backgroundCleared) {
                this.checkCompletion();
            }

            // 4. Parking Win Condition
            if (this.backgroundCleared) {
                const inside = (
                    this.posX - this.polygonRadius >= this.squareRect.x &&
                    this.posX + this.polygonRadius <= this.squareRect.x + this.squareRect.w &&
                    this.posY - this.polygonRadius >= this.squareRect.y &&
                    this.posY + this.polygonRadius <= this.squareRect.y + this.squareRect.h
                );

                if (inside) {
                    if (this.parkStartTime === null) this.parkStartTime = timestamp;
                    if (timestamp - this.parkStartTime >= this.parkDurationMs) {
                        this.gameWon = true;
                    }
                } else {
                    this.parkStartTime = null;
                }
            }
        }

        // Render
        updatePlasmaBackground(timestamp, this.plasmaImgData, this.plasmaCtx);
        this.ctx.imageSmoothingEnabled = true;
        this.ctx.drawImage(this.plasmaCanvas, 0, 0, SCREEN_WIDTH, SCREEN_HEIGHT);
        this.ctx.drawImage(this.traceCanvas, 0, 0);

        if (this.backgroundCleared && !this.gameLost) {
            this.ctx.fillStyle = 'rgb(0, 255, 100)';
            this.ctx.fillRect(this.squareRect.x, this.squareRect.y, this.squareRect.w, this.squareRect.h);
            this.ctx.strokeStyle = '#FFFFFF';
            this.ctx.lineWidth = 2;
            this.ctx.strokeRect(this.squareRect.x, this.squareRect.y, this.squareRect.w, this.squareRect.h);
        }
        drawCanvasPauseButton(this.ctx, SCREEN_WIDTH, SCREEN_HEIGHT, this.isPaused);

        const playerPts = getRotatedPolygonPoints(this.posX, this.posY, this.polygonRadius, this.numSides, this.angle);
        stampPolygon(this.ctx, playerPts, '#FFFFFF');
        this.ctx.strokeStyle = '#000000';
        this.ctx.lineWidth = 1;
        this.ctx.beginPath();
        this.ctx.moveTo(playerPts[0].x, playerPts[0].y);
        for (let i = 1; i < playerPts.length; i++) this.ctx.lineTo(playerPts[i].x, playerPts[i].y);
        this.ctx.closePath();
        this.ctx.stroke();

        this.ctx.fillStyle = '#FFFFFF';
        this.ctx.font = '24px Arial';
        this.ctx.textAlign = 'left';
        this.ctx.fillText(`Time: ${Math.floor(timeLeft / 60).toString().padStart(2, '0')}:${(timeLeft % 60).toString().padStart(2, '0')}`, 15, 35);
        this.ctx.fillText(`Cleared: ${this.completionPct.toFixed(2)}%`, 15, 65);

        if (this.backgroundCleared && !this.gameWon && !this.gameLost) {
            this.ctx.textAlign = 'center';
            this.ctx.fillStyle = 'rgb(0, 255, 100)';
            if (this.parkStartTime !== null) {
                const remainingPark = Math.max(0, (this.parkDurationMs - (timestamp - this.parkStartTime)) / 1000);
                this.ctx.fillText(`HOLD POSITION! ${remainingPark.toFixed(1)}s`, SCREEN_WIDTH / 2, 35);
            } else {
                this.ctx.fillText('STAY IN THE GREEN SQUARE FOR 2s!', SCREEN_WIDTH / 2, 105);
            }
        }
        const timeSpentSec = Math.max(0, this.timeLimit - timeLeft);
        if (this.gameWon) {
            const score = Math.floor(timeLeft * 2);
            this.submitScore({ level_id:this.numSides-2, points: score, time_sec: timeSpentSec, platform: 'webapp' });
            this.ctx.textAlign = 'center';
            this.ctx.fillStyle = 'rgb(200, 200, 0)';
            this.ctx.font = 'bold 48px Arial';
            this.ctx.fillText('YOU WIN!', SCREEN_WIDTH / 2, SCREEN_HEIGHT / 2);
            this.ctx.fillText(`Score: ${score}`, SCREEN_WIDTH / 2, SCREEN_HEIGHT / 2 + 50);
            this.showGameOverOverlay('YOU WIN!', `Score: ${score}`, 'win');
            return;
        } else if (this.gameLost) {
            this.ctx.textAlign = 'center';
            this.ctx.fillStyle = 'rgb(255, 50, 50)';
            this.ctx.font = 'bold 48px Arial';
            this.ctx.fillText('GAME OVER - TIME EXPIRED!', SCREEN_WIDTH / 2, SCREEN_HEIGHT / 2);
            this.showGameOverOverlay('GAME OVER', 'TIME EXPIRED!', 'lose');
            return;
        }

        this.rafId = requestAnimationFrame((ts) => this.update(ts));
    }

    destroy() {
        this.isRunning = false;
        this.isPaused = false;
        this.padAbort.abort();
        this.canvas.parentElement.classList.remove('has-dpad');
        if (this.rafId) {
            cancelAnimationFrame(this.rafId);
            this.rafId = null;
        }
        window.removeEventListener('keydown', this.boundKeyDown);
        window.removeEventListener('keyup', this.boundKeyUp);
        window.removeEventListener('deviceorientation', this.boundDeviceOrientation);
this.swipeStart = null;
this.canvas.removeEventListener('pointerdown', this.boundPointerDown);
this.canvas.removeEventListener('pointermove', this.boundPointerMove);
this.canvas.removeEventListener('pointerup', this.boundPointerUp);
this.canvas.removeEventListener('pointercancel', this.boundPointerCancel);
window.removeEventListener('touchmove', this.boundTouchMoveGuard)
    }
}