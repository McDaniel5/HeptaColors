const sqlite3 = require('sqlite3').verbose();
const path = require('path');
require('dotenv').config();

const dbPath = path.resolve(__dirname, '..', process.env.DB_PATH || 'hepta_colors.db');

const db = new sqlite3.Database(dbPath, (err) => {
    if (err) {
        console.error('Error connecting to SQLite database:', err.message);
    } else {
        console.log('Connected to SQLite database at:', dbPath);
    }
});

db.serialize(() => {
    // Enable foreign key constraints
    db.run('PRAGMA foreign_keys = ON');

    // 1. Users table
    db.run(`
        CREATE TABLE IF NOT EXISTS users (
            user_id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL,
            email TEXT NOT NULL UNIQUE,
            password_hash TEXT NOT NULL
        )
    `);

    // 2. Levels table
    db.run(`
        CREATE TABLE IF NOT EXISTS levels (
            level_id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL UNIQUE,
            num_sides INTEGER NOT NULL,
            time_limit INTEGER NOT NULL
        )
    `);

    // 3. Scores table with platform column
    db.run(`
        CREATE TABLE IF NOT EXISTS scores (
            score_id INTEGER PRIMARY KEY AUTOINCREMENT,
            user_id INTEGER NOT NULL,
            level_id INTEGER NOT NULL,
            points INTEGER NOT NULL,
            time_sec REAL NOT NULL,
            platform TEXT NOT NULL CHECK(platform IN ('webapp', 'android')),
            created_at TEXT NOT NULL DEFAULT (datetime('now', 'localtime')),
            FOREIGN KEY (user_id) REFERENCES users(user_id) ON DELETE CASCADE,
            FOREIGN KEY (level_id) REFERENCES levels(level_id) ON DELETE CASCADE
        )
    `);

    // Seed all Zen Mode polygon variants (3-9 sides) and Arcade levels
    const seedLevels = [
        { id: 1, name: 'Zen Mode (Triangle)', num_sides: 3, time_limit: 180 },
        { id: 2, name: 'Zen Mode (Square)', num_sides: 4, time_limit: 180 },
        { id: 3, name: 'Zen Mode (Pentagon)', num_sides: 5, time_limit: 180 },
        { id: 4, name: 'Zen Mode (Hexagon)', num_sides: 6, time_limit: 180 },
        { id: 5, name: 'Zen Mode (Heptagon)', num_sides: 7, time_limit: 180 },
        { id: 6, name: 'Zen Mode (Octagon)', num_sides: 8, time_limit: 180 },
        { id: 7, name: 'Zen Mode (Nonagon)', num_sides: 9, time_limit: 180 },
        { id: 8, name: 'Arcade Level 1 (Heptagon)', num_sides: 7, time_limit: 120 },
        { id: 9, name: 'Arcade Level 2 (Pentagon)', num_sides: 5, time_limit: 120 },
        { id: 10, name: 'Arcade Level 3 (Triangle)', num_sides: 3, time_limit: 120 }
    ];

    const stmt = db.prepare(`
        INSERT OR IGNORE INTO levels (level_id, name, num_sides, time_limit)
        VALUES (?, ?, ?, ?)
    `);

    for (const lvl of seedLevels) {
        stmt.run(lvl.id, lvl.name, lvl.num_sides, lvl.time_limit);
    }
    stmt.finalize();
});

module.exports = db;