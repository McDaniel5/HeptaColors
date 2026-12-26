// --- Shared Configuration & Utilities ---
const SCREEN_WIDTH = 800;
const SCREEN_HEIGHT = 600;
const BORDER_THICKNESS = 10;
const PLASMA_WIDTH = 160;
const PLASMA_HEIGHT = 120;

function getRotatedPolygonPoints(x, y, radius, numSides, currentAngle) {
    const points = [];
    for (let i = 0; i < numSides; i++) {
        const a = currentAngle + i * (2 * Math.PI / numSides);
        points.push({
            x: x + radius * Math.cos(a),
            y: y + radius * Math.sin(a)
        });
    }
    return points;
}

function updatePlasmaBackground(time, plasmaImgData, plasmaCtx) {
    const t = time * 0.0008;
    const data = plasmaImgData.data;
    let ptr = 0;

    for (let y = 0; y < PLASMA_HEIGHT; y++) {
        const yVal = (y / PLASMA_HEIGHT) * 4;
        for (let x = 0; x < PLASMA_WIDTH; x++) {
            const xVal = (x / PLASMA_WIDTH) * 4;

            const w1 = Math.sin(xVal + t);
            const w2 = Math.sin(yVal + t * 1.3);
            const w3 = Math.sin(xVal + yVal + t * 0.7);
            const v = (w1 + w2 + w3) / 3.0;

            data[ptr]     = Math.min(255, Math.max(0, Math.sin(v * Math.PI + t * 1.0) * 100 + 128));
            data[ptr + 1] = Math.min(255, Math.max(0, Math.sin(v * Math.PI + t * 1.5 + 2.0) * 100 + 128));
            data[ptr + 2] = Math.min(255, Math.max(0, Math.sin(v * Math.PI + t * 2.0 + 4.0) * 100 + 128));
            data[ptr + 3] = 255;
            ptr += 4;
        }
    }
    plasmaCtx.putImageData(plasmaImgData, 0, 0);
}

function stampPolygon(context, points, color) {
    context.fillStyle = color;
    context.beginPath();
    context.moveTo(points[0].x, points[0].y);
    for (let i = 1; i < points.length; i++) {
        context.lineTo(points[i].x, points[i].y);
    }
    context.closePath();
    context.fill();
}

function restartReusedZenGame(gameInstance, sides) {
        gameInstance.numSides = Math.max(3, Math.min(9, sides));
        gameInstance.resetRunState();
        gameInstance.isRunning = true;
        document.getElementById('gameOverMenu')?.classList.remove('active');
        document.getElementById('pauseMenu')?.classList.remove('active');
        gameInstance.rafId = requestAnimationFrame((ts) => gameInstance.update(ts));
}

function attachSwipeControls(canvas, {
    canSteer = () => true,
    onSwipe = () => {},
    canCharge = () => false,
    onChargeStart = () => {},
    onChargeRelease = () => {},
    threshold = 22,
    cooldownMs = 90
} = {}) {
    if (!canvas) return () => {};

    canvas.style.touchAction = 'none';
    let swipeStart = null;
    let lastSwipeTs = 0;
    let charging = false;

    const onPointerDown = (e) => {
        if (e.pointerType === 'mouse' && e.button !== 0) return;
        try { canvas.setPointerCapture(e.pointerId); } catch {}

        swipeStart = { x: e.clientX, y: e.clientY, pointerId: e.pointerId };

        if (canCharge() && !charging) {
            charging = true;
            onChargeStart(performance.now());
        }
    };

    const onPointerMove = (e) => {
        if (!swipeStart || e.pointerId !== swipeStart.pointerId) return;
        if (!canSteer()) return;

        const now = performance.now();
        if (now - lastSwipeTs < cooldownMs) return;

        const dx = e.clientX - swipeStart.x;
        const dy = e.clientY - swipeStart.y;
        if (Math.hypot(dx, dy) < threshold) return;

        onSwipe(dx, dy, now);
        lastSwipeTs = now;
        swipeStart.x = e.clientX;
        swipeStart.y = e.clientY;
    };

    const finishPointer = (e) => {
        if (!swipeStart || e.pointerId !== swipeStart.pointerId) return;

        const now = performance.now();
        const dx = e.clientX - swipeStart.x;
        const dy = e.clientY - swipeStart.y;

        if (canSteer() && Math.hypot(dx, dy) >= threshold && now - lastSwipeTs >= cooldownMs) {
            onSwipe(dx, dy, now);
            lastSwipeTs = now;
        }

        if (charging) {
            charging = false;
            onChargeRelease(now);
        }

        swipeStart = null;
    };

    canvas.addEventListener('pointerdown', onPointerDown);
    canvas.addEventListener('pointermove', onPointerMove);
    canvas.addEventListener('pointerup', finishPointer);
    canvas.addEventListener('pointercancel', finishPointer);

    return () => {
        if (charging) {
            charging = false;
            onChargeRelease(performance.now());
        }
        canvas.removeEventListener('pointerdown', onPointerDown);
        canvas.removeEventListener('pointermove', onPointerMove);
        canvas.removeEventListener('pointerup', finishPointer);
        canvas.removeEventListener('pointercancel', finishPointer);
    };
}

function getPauseButtonRect(width, height) {
    const size = 40;
    const pad = 12;
    return { x: width - size - pad, y: pad, w: size, h: size };
}

function isPointInPauseButton(canvas, clientX, clientY) {
    const rect = canvas.getBoundingClientRect();
    if (!rect.width || !rect.height) return false;

    const scaleX = canvas.width / rect.width;
    const scaleY = canvas.height / rect.height;
    const x = (clientX - rect.left) * scaleX;
    const y = (clientY - rect.top) * scaleY;

    const btn = getPauseButtonRect(canvas.width, canvas.height);
    return x >= btn.x && x <= btn.x + btn.w && y >= btn.y && y <= btn.y + btn.h;
}

function drawCanvasPauseButton(ctx, width, height, isPaused) {
    const btn = getPauseButtonRect(width, height);

    ctx.save();
    ctx.fillStyle = 'rgba(24, 24, 27, 0.72)';
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.85)';
    ctx.lineWidth = 2;

    ctx.beginPath();
    ctx.roundRect(btn.x, btn.y, btn.w, btn.h, 8);
    ctx.fill();
    ctx.stroke();

    ctx.fillStyle = '#FFFFFF';
        // Pause bars
        ctx.fillRect(btn.x + 12, btn.y + 11, 5, 18);
        ctx.fillRect(btn.x + 23, btn.y + 11, 5, 18);
    
    ctx.restore();
}