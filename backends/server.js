const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const https = require('https');
const express = require('express');
const cors = require('cors');
const { WebSocketServer } = require('ws');
require('dotenv').config();

require('./config/database');

const authRoutes = require('./routes/authRoutes');
const scoreRoutes = require('./routes/scoreRoutes');

const app = express();
const PORT = process.env.PORT || 3001;

// Allow localhost + private LAN origins during development
const allowedOrigins = new Set([
    'http://localhost:3000',
    'https://localhost:3000',
    'http://127.0.0.1:3000',
    'https://127.0.0.1:3000'
]);

function isLanOrigin(origin) {
    if (!origin) return true;
    if (allowedOrigins.has(origin)) return true;
    return /^https?:\/\/(192\.168\.\d+\.\d+|10\.\d+\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+):3000$/.test(origin);
}

app.use(cors({
    origin(origin, cb) {
        if (isLanOrigin(origin)) return cb(null, true);
        cb(new Error('Not allowed by CORS'));
    },
    methods: ['GET', 'POST', 'PUT'],
    allowedHeaders: ['Content-Type', 'Authorization']
}));
app.use(express.json());

app.use('/api/auth', authRoutes);
app.use('/api/scores', scoreRoutes);

app.get('/api/health', (req, res) => {
    res.json({ status: 'OK', protocol: 'HTTPS', timestamp: new Date().toISOString() });
});

const sslOptions = {
    key: fs.readFileSync(path.join(__dirname, 'certs', 'key.pem')),
    cert: fs.readFileSync(path.join(__dirname, 'certs', 'cert.pem'))
};

const server = https.createServer(sslOptions, app);

// --- Competitive Mode Room Signaling & State Relay ---
const rooms = new Map(); // code -> { code, seed, sides, lives, durationSec, players: Map<role, ws> }
const ROOM_CHARS = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

function generateRoomCode(length = 6) {
    const min = 10 ** (length - 1);
    const max = 10 ** length;
    const code = String(crypto.randomInt(min, max));
    return rooms.has(code) ? generateRoomCode(length) : code;
}

function sendJson(ws, payload) {
    if (ws && ws.readyState === ws.OPEN) {
        ws.send(JSON.stringify(payload));
    }
}

const RELAY_TYPES = new Set([
    'player_state',
    'hazard_hit',
    'hazard_sync',
    'dot_sync',
    'dot_collected',
    'coverage_update'
]);

const wss = new WebSocketServer({ server, path: '/ws/competitive' });

wss.on('connection', (ws) => {
    ws.roomCode = null;
    ws.role = null;

    ws.on('message', (raw) => {
        let msg;
        try {
            msg = JSON.parse(raw.toString());
        } catch {
            return sendJson(ws, { type: 'error', message: 'Invalid JSON' });
        }

        if (msg.type === 'create_room') {
            const code = generateRoomCode();
            const room = {
                code,
                seed: crypto.randomInt(1, 2 ** 31),
                sides: Number(msg.sides) || 7,
                lives: 3,
                durationSec: 90,
                players: new Map([['blue', ws]])
            };
            rooms.set(code, room);
            ws.roomCode = code;
            ws.role = 'blue';
            return sendJson(ws, {
                type: 'room_created',
                code,
                role: 'blue',
                config: { seed: room.seed, sides: room.sides, lives: room.lives, durationSec: room.durationSec, greenDots: false }
            });
        }

        if (msg.type === 'join_room') {
            const code = String(msg.code || '').trim().replace(/\D+/g, '').slice(0, 6);
            if (code.length !== 6) {
                return sendJson(ws, { type: 'error', message: 'Invalid room code format' });
            }
            const room = rooms.get(code);
            if (!room) return sendJson(ws, { type: 'error', message: 'Room not found' });
            if (room.players.size >= 2) return sendJson(ws, { type: 'error', message: 'Room is full' });

            room.players.set('orange', ws);
            ws.roomCode = code;
            ws.role = 'orange';

            const matchPayload = {
                type: 'match_start',
                code,
                config: { seed: room.seed, sides: room.sides, lives: room.lives, durationSec: room.durationSec, greenDots: false }
            };
            for (const [role, client] of room.players.entries()) {
                sendJson(client, { ...matchPayload, role });
            }
            return;
        }

        const room = ws.roomCode ? rooms.get(ws.roomCode) : null;
        if (!room) return;

        if (RELAY_TYPES.has(msg.type)) {
            for (const [role, client] of room.players.entries()) {
                if (role !== ws.role) {
                    sendJson(client, { ...msg, from: ws.role });
                }
            }
        }
    });

    ws.on('close', () => {
        const room = ws.roomCode ? rooms.get(ws.roomCode) : null;
        if (!room) return;

        // A room ends as soon as either player leaves, so nobody can join a dead one
        rooms.delete(room.code);
        room.players.delete(ws.role);
        for (const [, client] of room.players.entries()) {
            client.roomCode = null;
            sendJson(client, { type: 'opponent_disconnected' });
        }
    });
});

server.listen(PORT, '0.0.0.0', () => {
    console.log(`Hepta Colors REST API + WS running at https://0.0.0.0:${PORT}`);
});