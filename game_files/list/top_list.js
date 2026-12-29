import { getAuthToken, getStoredUser, logoutToAuth } from '/auth.js';

const SCORES_BASE_URL = `${window.location.protocol}//${window.location.hostname}:3001/api/scores`;

const statusEl = document.getElementById('status');
const authBtn = document.getElementById('auth-btn');
const leaderboardForm = document.getElementById('leaderboard-form');
const leaderboardResult = document.getElementById('leaderboard-result');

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
        ? `Authenticated as ${user.name} #${user.user_id}.`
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

function renderLeaderboard(data) {
    const rows = Array.isArray(data.leaderboard) ? data.leaderboard : [];
    //console.log('Leaderboard data:', data);
    const levelInfo = data.level
        ? `${data.level.level_mode}` //(ID ${data.level.level_id}, ${data.level.num_sides} sides, ${data.level.time_limit}s)
        : '';

    if (rows.length === 0) {
        leaderboardResult.innerHTML = `<p>No ${data.platform} scores found for ${levelInfo}.</p>`;
        return;
    }

    const bodyHtml = rows
        .map(
            (entry, idx) => `
            <tr>
                <td>${idx + 1}</td>
                <td>${escapeHtml(entry.user)} #${escapeHtml(entry.user_id)}</td>
                <td>${entry.points}</td>
                <td>${entry.time_sec}</td>
                <td>${escapeHtml(entry.created_at || '')}</td>
            </tr>
        `
        )
        .join('');

        //| <strong>Level:</strong> ${escapeHtml(levelInfo)}
    leaderboardResult.innerHTML = `
        <p><strong>Platform:</strong> ${escapeHtml(data.platform)} </p>
        <table>
            <thead>
                <tr>
                    <th>#</th>
                    <th>Username&ID</th>
                    <th>Points</th>
                    <th>Time (s)</th>
                    <th>Created At</th>
                </tr>
            </thead>
            <tbody>${bodyHtml}</tbody>
        </table>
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

leaderboardForm.addEventListener('submit', async (event) => {
    event.preventDefault();
    const formData = new FormData(leaderboardForm);
    const platform = "webapp";//formData.get('platform');
    const levelId = formData.get('level_id');
    const limit = formData.get('limit');

    const params = new URLSearchParams({ level_id: String(levelId) });
    if (limit) params.set('limit', String(limit));

    leaderboardResult.textContent = 'Loading leaderboard...';
    try {
        const data = await fetchProtectedJson(`${SCORES_BASE_URL}/${platform}?${params.toString()}`);
        renderLeaderboard(data);
    } catch (err) {
        leaderboardResult.textContent = `Error: ${err.message}`;
    }
});

if (renderSessionBanner()) {
    leaderboardForm.requestSubmit();
}