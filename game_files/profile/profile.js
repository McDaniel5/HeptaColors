import { getAuthToken, getStoredUser, logoutToAuth } from '/auth.js';

const AUTH_BASE_URL = `${window.location.protocol}//${window.location.hostname}:3001/api/auth`;
const TOKEN_STORAGE_KEY = 'hepta_jwt_token';
const USER_STORAGE_KEY = 'hepta_user_info';

const statusEl = document.getElementById('status');
const authBtn = document.getElementById('auth-btn');
const profileForm = document.getElementById('profile-form');

function syncAuthButton(isLoggedIn) {
    if (!authBtn) return;
    authBtn.textContent = isLoggedIn ? 'Logout' : 'Login';
    authBtn.classList.toggle('is-logout', isLoggedIn);
    authBtn.classList.toggle('is-login', !isLoggedIn);
}

function renderSessionBanner() {
    const token = getAuthToken();
    const user = getStoredUser();
    const isLoggedIn = Boolean(token);

    syncAuthButton(isLoggedIn);

    if (!isLoggedIn || !user) {
        statusEl.textContent = 'Not signed in. Please log in on auth.html first.';
        return false;
    }

    statusEl.textContent = `Signed in as ${user.name} (${user.email})`;
    return true;
}

authBtn?.addEventListener('click', () => {
    if (getAuthToken()) {
        logoutToAuth();
    } else {
        window.location.assign('/auth.html');
    }
});

function formatApiError(data, fallback) {
    if (data?.error) return data.error;
    if (Array.isArray(data?.errors) && data.errors.length > 0) {
        return data.errors.map((e) => e.msg).join('\n');
    }
    return fallback;
}

profileForm?.addEventListener('submit', async (event) => {
    event.preventDefault();

    const token = getAuthToken();
    if (!token) {
        statusEl.textContent = 'Not signed in. Please log in on auth.html first.';
        return;
    }

    const formData = new FormData(profileForm);
    const currentPassword = String(formData.get('currentPassword') || '');
    const newPassword = String(formData.get('newPassword') || '');
    const name = String(formData.get('name') || '').trim();
    const email = String(formData.get('email') || '').trim();

    const payload = { currentPassword };
    if (newPassword) payload.newPassword = newPassword;
    if (name) payload.name = name;
    if (email) payload.email = email;

    if (!newPassword && !name && !email) {
        statusEl.textContent = 'Enter a new password, nickname, or email to update.';
        return;
    }

    statusEl.textContent = 'Updating profile...';

    try {
        const response = await fetch(`${AUTH_BASE_URL}/profile`, {
            method: 'PUT',
            headers: {
                'Content-Type': 'application/json',
                'Authorization': `Bearer ${token}`
            },
            body: JSON.stringify(payload)
        });

        const data = await response.json().catch(() => ({}));
        if (!response.ok) {
            throw new Error(formatApiError(data, `Update failed (${response.status})`));
        }

        if (data.token) {
            localStorage.setItem(TOKEN_STORAGE_KEY, data.token);
        }
        if (data.user) {
            localStorage.setItem(USER_STORAGE_KEY, JSON.stringify(data.user));
        }

        profileForm.reset();
        const updatedUser = getStoredUser();
        statusEl.textContent =
            `${data.message || 'Profile updated.'}\n` +
            `Signed in as ${updatedUser?.name ?? ''} (${updatedUser?.email ?? ''})`;
    } catch (err) {
        statusEl.textContent = `Update error:\n${err.message}`;
    }
});

renderSessionBanner();