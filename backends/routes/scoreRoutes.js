const express = require('express');
const { body, param, query, validationResult } = require('express-validator');
const scoreController = require('../controllers/scoreController');
const authenticateToken = require('../middleware/authMiddleware');

const router = express.Router();

// Reusable middleware to return formatted 400 validation errors
function handleValidationErrors(req, res, next) {
    const errors = validationResult(req);
    if (!errors.isEmpty()) {
        return res.status(400).json({ errors: errors.array() });
    }
    next();
}

// Reusable validator for single-level query parameters (?level_id=... or ?level_mode=... or ?level=...)
const singleLevelQueryValidators = [
    query('level_id')
        .optional()
        .trim()
        .isInt({ min: 1 })
        .withMessage('level_id must be a positive integer.')
        .toInt(),
    query('level_mode')
        .optional()
        .trim()
        .notEmpty()
        .withMessage('level_mode cannot be empty.')
        .isLength({ max: 100 })
        .withMessage('level_mode must be at most 100 characters.'),
    query('level')
        .optional()
        .trim()
        .notEmpty()
        .withMessage('level cannot be empty.')
        .isLength({ max: 100 })
        .withMessage('level must be at most 100 characters.'),
    query('limit')
        .optional()
        .trim()
        .isInt({ min: 1, max: 100 })
        .withMessage('limit must be an integer between 1 and 100.')
        .toInt(),
    query().custom((value, { req }) => {
        const hasId = req.query.level_id !== undefined && String(req.query.level_id).trim() !== '';
        const hasMode = req.query.level_mode !== undefined && String(req.query.level_mode).trim() !== '';
        const hasLevel = req.query.level !== undefined && String(req.query.level).trim() !== '';
        if (!hasId && !hasMode && !hasLevel) {
            throw new Error('Specify a single level via ?level_id=<id> or ?level_mode=<name>.');
        }
        return true;
    })
];

// Reusable validator for :user route parameter
const userParamValidator = [
    param('user')
        .trim()
        .notEmpty()
        .withMessage('User identifier is required.')
        .isLength({ min: 1, max: 100 })
        .withMessage('User identifier must be between 1 and 100 characters.')
];

// Protected: Submit a score
router.post(
    '/',
    authenticateToken,
    [
        body('level_id')
            .isInt({ min: 1 })
            .withMessage('Valid level_id is required.')
            .toInt(),
        body('points')
            .isInt({ min: 0 })
            .withMessage('Points must be a non-negative integer.')
            .toInt(),
        body('time_sec')
            .isFloat({ min: 0 })
            .withMessage('time_sec must be a non-negative number.')
            .toFloat(),
        body('platform')
            .trim()
            .isIn(['webapp', 'android'])
            .withMessage("Platform must be either 'webapp' or 'android'.")
    ],
    handleValidationErrors,
    scoreController.createScore
);

// Protected: General score query endpoint
router.get(
    '/',
    authenticateToken,
    [
        query('platform')
            .optional()
            .trim()
            .isIn(['webapp', 'android'])
            .withMessage("Platform filter must be 'webapp' or 'android'."),
        query('level_id')
            .optional()
            .trim()
            .isInt({ min: 1 })
            .withMessage('level_id filter must be a positive integer.')
            .toInt(),
        query('limit')
            .optional()
            .trim()
            .isInt({ min: 1, max: 100 })
            .withMessage('limit must be between 1 and 100.')
            .toInt()
    ],
    handleValidationErrors,
    scoreController.getScores
);

// Protected: User scores separated by platform, grouped by level_id, ordered by points DESC
router.get(
    '/webapp/:user',
    authenticateToken,
    userParamValidator,
    handleValidationErrors,
    scoreController.getUserScoresByPlatform('webapp')
);

router.get(
    '/android/:user',
    authenticateToken,
    userParamValidator,
    handleValidationErrors,
    scoreController.getUserScoresByPlatform('android')
);

// Protected: Single-level leaderboards separated by platform, ordered by points DESC
router.get(
    '/webapp',
    authenticateToken,
    singleLevelQueryValidators,
    handleValidationErrors,
    scoreController.getPlatformLeaderboardForLevel('webapp')
);

router.get(
    '/android',
    authenticateToken,
    singleLevelQueryValidators,
    handleValidationErrors,
    scoreController.getPlatformLeaderboardForLevel('android')
);

module.exports = router;