const express = require('express');
const { body } = require('express-validator');
const authController = require('../controllers/authController');
const authenticateToken = require('../middleware/authMiddleware');

const router = express.Router();

// Reusable strict email validation chain
const strictEmailValidation = (fieldName = 'email', isOptional = false) => {
    let chain = body(fieldName);
    if (isOptional) {
        chain = chain.optional();
    }
    return chain
        .trim()
        .isEmail({
            require_tld: true,
            allow_ip_domain: false,
            allow_utf8_local_part: false
        })
        .withMessage('Please provide a valid email address with a domain (e.g., player@example.com).')
        .matches(/^[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/)
        .withMessage('Email must include a valid domain extension (e.g., .com, .si).')
        .isLength({ max: 254 })
        .withMessage('Email address must not exceed 254 characters.')
        .normalizeEmail();
};

router.post(
    '/register',
    [
        body('name').trim().notEmpty().withMessage('Name is required.').isLength({ max: 50 }),
        strictEmailValidation('email', false),
        body('password').isLength({ min: 6 }).withMessage('Password must be at least 6 characters long.')
    ],
    authController.register
);

router.post(
    '/login',
    [
        strictEmailValidation('email', false),
        body('password').notEmpty().withMessage('Password is required.')
    ],
    authController.login
);

router.put(
    '/profile',
    authenticateToken,
    [
        body('currentPassword').notEmpty().withMessage('Current password is required to make changes.'),
        body('name')
            .optional()
            .trim()
            .notEmpty()
            .withMessage('Name cannot be empty.')
            .isLength({ max: 50 }),
        strictEmailValidation('email', true),
        body('newPassword')
            .optional()
            .isLength({ min: 6 })
            .withMessage('New password must be at least 6 characters long.')
    ],
    authController.updateProfile
);

module.exports = router;