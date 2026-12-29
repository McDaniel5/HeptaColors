const AUTH_BASE_URL = `${window.location.protocol}//${window.location.hostname}:3001/api/auth`;
const TOKEN_STORAGE_KEY = 'hepta_jwt_token';
const USER_STORAGE_KEY = 'hepta_user_info';

const statusEl = document.getElementById('status');
const registerForm = document.getElementById('register-form');
const loginForm = document.getElementById('login-form');
const logoutBtn = document.getElementById('logout-btn');

export function getAuthToken() {
    return localStorage.getItem(TOKEN_STORAGE_KEY);
}

export function getStoredUser() {
    const raw = localStorage.getItem(USER_STORAGE_KEY);
    return raw ? JSON.parse(raw) : null;
}

function setSession(data) {
    if (!data?.token) {
        console.warn('No token found in login response');
        return;
    }

    localStorage.setItem(TOKEN_STORAGE_KEY, data.token);
    if (data.user) {
        localStorage.setItem(USER_STORAGE_KEY, JSON.stringify(data.user));
    }

    renderSession();
    window.location.replace('game/game.html');
}

function clearSession() {
    localStorage.removeItem(TOKEN_STORAGE_KEY);
    localStorage.removeItem(USER_STORAGE_KEY);
    renderSession();
}

function renderSession() {
    if (!statusEl) return;

    const user = getStoredUser();
    const token = getAuthToken();

    if (user && token) {
        /*statusEl.textContent =
            `Signed in as: ${user.name} (ID: ${user.user_id})\n` +
            `Email: ${user.email}\n` +
            `JWT saved: ${token.slice(0, 24)}...`;*/
    } else {
        statusEl.textContent = 'Not signed in. Please log in or register.';
    }
}

function formatApiError(data, fallback) {
    if (data?.error) return data.error;
    if (Array.isArray(data?.errors) && data.errors.length > 0) {
        return data.errors.map((e) => e.msg).join('\n');
    }
    return fallback;
}

async function postAuth(endpoint, body) {
    const response = await fetch(`${AUTH_BASE_URL}${endpoint}`, {
        method: 'POST',
        headers: {
            'Content-Type': 'application/json'
        },
        body: JSON.stringify(body)
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        throw new Error(formatApiError(data, `Request failed (${response.status})`));
    }
    return data;
}

registerForm?.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (statusEl) statusEl.textContent = 'Registering...';

    const formData = new FormData(registerForm);
    const payload = {
        name: String(formData.get('name') || '').trim(),
        email: String(formData.get('email') || '').trim(),
        password: String(formData.get('password') || '')
    };

    try {
        const data = await postAuth('/register', payload);
        registerForm.reset();
        setSession(data);
    } catch (err) {
        if (statusEl) statusEl.textContent = `Registration error:\n${err.message}`;
    }
});

loginForm?.addEventListener('submit', async (event) => {
    event.preventDefault();
    if (statusEl) statusEl.textContent = 'Logging in...';

    const formData = new FormData(loginForm);
    const payload = {
        email: String(formData.get('email') || '').trim(),
        password: String(formData.get('password') || '')
    };

    try {
        const data = await postAuth('/login', payload);
        loginForm.reset();
        setSession(data);
    } catch (err) {
        if (statusEl) statusEl.textContent = `Login error:\n${err.message}`;
    }
});

export function logoutToAuth() {
    localStorage.removeItem(TOKEN_STORAGE_KEY);
    localStorage.removeItem(USER_STORAGE_KEY);
    window.location.replace('/auth.html');
}

logoutBtn?.addEventListener('click', () => {
    clearSession();
});

renderSession();