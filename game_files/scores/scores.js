import { getAuthToken, getStoredUser, logoutToAuth } from '/auth.js';

const SCORES_BASE_URL = 'https://192.168.1.103:3001/api/scores';

const statusEl = document.getElementById('status');
const authBtn = document.getElementById('auth-btn');
const userScoresForm = document.getElementById('user-scores-form');
const userScoresResult = document.getElementById('user-scores-result');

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

    if (!isLoggedIn) {
        statusEl.textContent = 'Not signed in. Please log in on auth.html first so a JWT token is available.';
        return false;
    }

    statusEl.textContent = user
        ? `Authenticated as ${user.name} (${user.email}) user_id: ${user.user_id}.`
        : 'Authenticated — using stored JWT.';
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

async function fetchProtectedJson(url) {
    const token = getAuthToken();
    if (!token) {
        throw new Error('Missing JWT token. Sign in on auth.html first.');
    }

    const response = await fetch(url, {
        method: 'GET',
        headers: {
            'Authorization': `Bearer ${token}`
        }
    });

    const data = await response.json().catch(() => ({}));
    if (!response.ok) {
        throw new Error(formatApiError(data, `Request failed (${response.status})`));
    }
    return data;
}

function renderUserScores(data) {
    const groups = data.scores_by_level ? Object.values(data.scores_by_level) : [];

    if (groups.length === 0) {
        userScoresResult.innerHTML = `<p>No ${escapeHtml(data.platform)} scores recorded for ${escapeHtml(data.user)}.</p>`;
        return;
    }

    const sectionsHtml = groups
        .map((grp) => {
            const rowsHtml = (grp.scores || [])
                .map(
                    (s) => `
                    <tr>
                        <td>${s.points}</td>
                        <td>${s.time_sec}</td>
                        <td>${escapeHtml(s.created_at || '')}</td>
                    </tr>
                `
                )
                .join('');

            return `
                <div class="level-group">
                    <h4>${escapeHtml(grp.level_mode)} (Level ID: ${grp.level_id}, ${grp.num_sides} sides)</h4>
                    <table>
                        <thead>
                            <tr>
                                <th>Points</th>
                                <th>Time (s)</th>
                                <th>Created At</th>
                            </tr>
                        </thead>
                        <tbody>${rowsHtml}</tbody>
                    </table>
                </div>
            `;
        })
        .join('');

    userScoresResult.innerHTML = `
        <p><strong>User:</strong> ${escapeHtml(data.user)} | <strong>Platform:</strong> ${escapeHtml(data.platform)} | <strong>Total Scores:</strong> ${data.total_scores}</p>
        ${sectionsHtml}
    `;
}

function escapeHtml(value) {
    return String(value)
        .replaceAll('&', '&amp;')
        .replaceAll('<', '&lt;')
        .replaceAll('>', '&gt;')
        .replaceAll('"', '&quot;')
        .replaceAll("'", '&#39;');
}

userScoresForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    const formData = new FormData(userScoresForm);
    const platform = "webapp"; //formData.get('platform');
    const user = getStoredUser();
    const userParam = user.user_id; //encodeURIComponent(String(formData.get('user') || '').trim());

    userScoresResult.textContent = 'Loading user scores...';
    try {
        const data = await fetchProtectedJson(`${SCORES_BASE_URL}/${platform}/${userParam}`);
        renderUserScores(data);
    } catch (err) {
        userScoresResult.textContent = `Error: ${err.message}`;
    }
});

if (renderSessionBanner()) {
    userScoresForm.requestSubmit();
}