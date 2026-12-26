const { validationResult } = require('express-validator');
const db = require('../config/database');

// Helper to resolve a user by nickname (name), email, or numeric user_id
function findUserByIdentifier(identifier, callback) {
    const clean = decodeURIComponent(identifier || '').trim();
    if (!clean) {
        return callback(null, null);
    }

    if (/^\d+$/.test(clean)) {
        return db.get(
            `SELECT user_id, name, email FROM users WHERE user_id = ?`,
            [parseInt(clean, 10)],
            callback
        );
    }

    db.get(
        `SELECT user_id, name, email FROM users WHERE LOWER(name) = LOWER(?) OR LOWER(email) = LOWER(?)`,
        [clean, clean],
        callback
    );
}

// Helper to resolve a single level by level_id or level name (level_mode)
function findSingleLevel(req, callback) {
    const rawId = req.query.level_id;
    const rawMode = req.query.level_mode || req.query.level;

    if (rawId !== undefined && String(rawId).trim() !== '') {
        if (!/^\d+$/.test(String(rawId).trim())) {
            return callback({ status: 400, error: 'level_id must be a positive integer.' }, null);
        }
        return db.get(
            `SELECT * FROM levels WHERE level_id = ?`,
            [parseInt(rawId, 10)],
            (err, row) => {
                if (err) return callback({ status: 500, error: 'Database error looking up level.' }, null);
                if (!row) return callback({ status: 404, error: `Level with ID ${rawId} not found.` }, null);
                callback(null, row);
            }
        );
    }

    if (rawMode !== undefined && String(rawMode).trim() !== '') {
        const modeStr = String(rawMode).trim();
        if (/^\d+$/.test(modeStr)) {
            return db.get(
                `SELECT * FROM levels WHERE level_id = ?`,
                [parseInt(modeStr, 10)],
                (err, row) => {
                    if (err) return callback({ status: 500, error: 'Database error looking up level.' }, null);
                    if (!row) return callback({ status: 404, error: `Level ${modeStr} not found.` }, null);
                    callback(null, row);
                }
            );
        }
        return db.get(
            `SELECT * FROM levels WHERE LOWER(name) = LOWER(?)`,
            [modeStr],
            (err, row) => {
                if (err) return callback({ status: 500, error: 'Database error looking up level.' }, null);
                if (!row) return callback({ status: 404, error: `Level mode '${modeStr}' not found.` }, null);
                callback(null, row);
            }
        );
    }

    return callback({ status: 400, error: 'Specify a single level via ?level_id=<id> or ?level_mode=<name>.' }, null);
}

exports.createScore = (req, res) => {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }

    const userId = req.user.user_id;
    const { level_id, points, time_sec, platform } = req.body;

    db.get(`SELECT level_id FROM levels WHERE level_id = ?`, [level_id], (err, level) => {
        if (err) {
            return res.status(500).json({ error: 'Database error validating level.' });
        }
        if (!level) {
            return res.status(404).json({ error: `Level with ID ${level_id} does not exist.` });
        }

        const sql = `
            INSERT INTO scores (user_id, level_id, points, time_sec, platform)
            VALUES (?, ?, ?, ?, ?)
        `;

        db.run(sql, [userId, level_id, points, time_sec, platform], function (insertErr) {
            if (insertErr) {
                return res.status(500).json({ error: 'Failed to save score.' });
            }

            res.status(201).json({
                message: 'Score recorded successfully.',
                score: {
                    score_id: this.lastID,
                    user_id: userId,
                    level_id,
                    points,
                    time_sec,
                    platform
                }
            });
        });
    });
};

exports.getScores = (req, res) => {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }

    const { platform, level_id, limit } = req.query;
    const conditions = [];
    const params = [];

    if (platform) {
        conditions.push(`s.platform = ?`);
        params.push(platform);
    }

    if (level_id) {
        conditions.push(`s.level_id = ?`);
        params.push(level_id);
    }

    const whereClause = conditions.length > 0 ? `WHERE ${conditions.join(' AND ')}` : '';
    const rowLimit = limit ? parseInt(limit, 10) : 50;

    const sql = `
        SELECT
            s.score_id,
            u.name AS player_name,
            l.name AS level_name,
            l.num_sides,
            s.points,
            s.time_sec,
            s.platform,
            datetime(s.created_at, 'localtime') AS created_at
        FROM scores s
        JOIN users u ON s.user_id = u.user_id
        JOIN levels l ON s.level_id = l.level_id
        ${whereClause}
        ORDER BY s.points DESC, s.time_sec ASC
        LIMIT ?
    `;

    params.push(rowLimit);

    db.all(sql, params, (err, rows) => {
        if (err) {
            return res.status(500).json({ error: 'Failed to retrieve leaderboard scores.' });
        }
        res.json({ count: rows.length, scores: rows });
    });
};

// Shared handler for GET /api/scores/webapp/:user and GET /api/scores/android/:user
exports.getUserScoresByPlatform = (platform) => (req, res) => {
    const rawUserParam = req.params.user;
    // Allow "user" literal as a convenience alias for the authenticated user's nickname
    const targetIdentifier =
        rawUserParam && rawUserParam.toLowerCase() === 'user'
            ? (req.user.name || req.user.email || String(req.user.user_id))
            : rawUserParam;

    findUserByIdentifier(targetIdentifier, (userErr, user) => {
        if (userErr) {
            return res.status(500).json({ error: 'Database error looking up user.' });
        }
        if (!user) {
            return res.status(404).json({ error: `User '${targetIdentifier}' not found.` });
        }

        const sql = `
            SELECT
                s.score_id,
                s.level_id,
                l.name AS level_mode,
                l.num_sides,
                s.points,
                s.time_sec,
                s.platform,
                datetime(s.created_at, 'localtime') AS created_at
            FROM scores s
            JOIN levels l ON s.level_id = l.level_id
            WHERE s.user_id = ? AND s.platform = ?
            ORDER BY s.level_id ASC, s.points DESC, s.time_sec ASC
        `;

        db.all(sql, [user.user_id, platform], (err, rows) => {
            if (err) {
                return res.status(500).json({ error: `Failed to retrieve ${platform} scores for user.` });
            }

            const groupedByLevel = rows.reduce((acc, row) => {
                const key = String(row.level_id);
                if (!acc[key]) {
                    acc[key] = {
                        level_id: row.level_id,
                        level_mode: row.level_mode,
                        num_sides: row.num_sides,
                        scores: []
                    };
                }
                acc[key].scores.push({
                    score_id: row.score_id,
                    points: row.points,
                    time_sec: row.time_sec,
                    platform: row.platform,
                    created_at: row.created_at
                });
                return acc;
            }, {});

            // Ensure scores inside every level_id group are strictly ordered by points DESC
            for (const key of Object.keys(groupedByLevel)) {
                groupedByLevel[key].scores.sort((a, b) => b.points - a.points || a.time_sec - b.time_sec);
            }

            res.json({
                user: user.name,
                platform,
                total_scores: rows.length,
                scores_by_level: groupedByLevel
            });
        });
    });
};

// Shared handler for GET /api/scores/webapp and GET /api/scores/android (single level leaderboard)
exports.getPlatformLeaderboardForLevel = (platform) => (req, res) => {
    findSingleLevel(req, (lvlErr, level) => {
        if (lvlErr) {
            return res.status(lvlErr.status || 400).json({ error: lvlErr.error });
        }

        const rowLimit = req.query.limit ? Math.min(100, Math.max(1, parseInt(req.query.limit, 10))) : 25;

        const sql = `
            SELECT
                s.score_id,
                u.user_id,
                u.name AS user,
                s.points,
                s.time_sec,
                s.platform,
                datetime(s.created_at, 'localtime') AS created_at
            FROM scores s
            JOIN users u ON s.user_id = u.user_id
            WHERE s.level_id = ? AND s.platform = ?
            ORDER BY s.points DESC, s.time_sec ASC
            LIMIT ?
        `;

        db.all(sql, [level.level_id, platform, rowLimit], (err, rows) => {
            if (err) {
                return res.status(500).json({ error: `Failed to retrieve ${platform} leaderboard.` });
            }

            res.json({
                platform,
                level: {
                    level_id: level.level_id,
                    level_mode: level.name,
                    num_sides: level.num_sides,
                    time_limit: level.time_limit
                },
                count: rows.length,
                leaderboard: rows
            });
        });
    });
};