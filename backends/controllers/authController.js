const bcrypt = require('bcrypt');
const jwt = require('jsonwebtoken');
const { validationResult } = require('express-validator');
const db = require('../config/database');

const dns = require('dns').promises;

const SALT_ROUNDS = 10;

function signUserToken(payload) {
    return jwt.sign(payload, process.env.JWT_SECRET, { expiresIn: '24h' });
}

exports.register = async (req, res) => {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }

    const { name, email, password } = req.body;

    try {
        try { await dns.resolveMx(email.split('@')[1]); } catch { return res.status(400).json({ error: 'Email domain cannot receive emails.' }); }
        const passwordHash = await bcrypt.hash(password, SALT_ROUNDS);

        const sql = `INSERT INTO users (name, email, password_hash) VALUES (?, ?, ?)`;
        db.run(sql, [name, email, passwordHash], function (err) {
            if (err) {
                if (err.message.includes('UNIQUE constraint failed')) {
                    return res.status(409).json({ error: 'Email is already registered.' });
                }
                return res.status(500).json({ error: 'Database error during registration.' });
            }

            let token;
            try {
                token = signUserToken({ user_id: this.lastID, email, name });
            } catch (tokenErr) {
                console.error('JWT signing error:', tokenErr);
                return res.status(500).json({ error: 'Failed to generate authentication token.' });
            }

            res.status(201).json({
                message: 'User registered successfully.',
                user: { user_id: this.lastID, name, email },
                token
            });
        });
    } catch (err) {
        res.status(500).json({ error: 'Server error while hashing password.' });
    }
};

exports.login = (req, res) => {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }

    const { email, password } = req.body;

    db.get(`SELECT * FROM users WHERE email = ?`, [email], async (err, user) => {
        if (err) {
            return res.status(500).json({ error: 'Database error during login.' });
        }
        if (!user) {
            return res.status(401).json({ error: 'Invalid email or password.' });
        }

        const isMatch = await bcrypt.compare(password, user.password_hash);
        if (!isMatch) {
            return res.status(401).json({ error: 'Invalid email or password.' });
        }

        let token;
        try {
            token = signUserToken({ user_id: user.user_id, email: user.email, name: user.name });
        } catch (tokenErr) {
            console.error('JWT signing error:', tokenErr);
            return res.status(500).json({ error: 'Failed to generate authentication token.' });
        }

        res.json({
            message: 'Login successful.',
            user: { user_id: user.user_id, name: user.name, email: user.email },
            token
        });
    });
};

exports.updateProfile = (req, res) => {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }

    const userId = req.user.user_id;
    const { currentPassword, name, email, newPassword } = req.body;

    if (!name && !email && !newPassword) {
        return res.status(400).json({
            error: 'Provide at least one field to update: name, email, or newPassword.'
        });
    }

    db.get(`SELECT * FROM users WHERE user_id = ?`, [userId], async (err, user) => {
        if (err) {
            return res.status(500).json({ error: 'Database error fetching user.' });
        }
        if (!user) {
            return res.status(404).json({ error: 'User not found.' });
        }

        const passwordMatches = await bcrypt.compare(currentPassword, user.password_hash);
        if (!passwordMatches) {
            return res.status(401).json({ error: 'Current password is incorrect.' });
        }

        const updatedName = name || user.name;
        const updatedEmail = email || user.email;
        let updatedPasswordHash = user.password_hash;

        if (newPassword) {
            try {
                updatedPasswordHash = await bcrypt.hash(newPassword, SALT_ROUNDS);
            } catch (hashErr) {
                return res.status(500).json({ error: 'Server error while hashing new password.' });
            }
        }

        const updateSql = `
            UPDATE users
            SET name = ?, email = ?, password_hash = ?
            WHERE user_id = ?
        `;

        db.run(updateSql, [updatedName, updatedEmail, updatedPasswordHash, userId], function (updateErr) {
            if (updateErr) {
                if (updateErr.message.includes('UNIQUE constraint failed')) {
                    return res.status(409).json({ error: 'That email address is already in use.' });
                }
                return res.status(500).json({ error: 'Failed to update user profile.' });
            }

            let token;
            try {
                token = signUserToken({
                    user_id: userId,
                    name: updatedName,
                    email: updatedEmail
                });
            } catch (tokenErr) {
                console.error('JWT signing error:', tokenErr);
                return res.status(500).json({ error: 'Profile updated, but failed to refresh token.' });
            }

            res.json({
                message: 'Profile updated successfully.',
                user: {
                    user_id: userId,
                    name: updatedName,
                    email: updatedEmail
                },
                token
            });
        });
    });
};