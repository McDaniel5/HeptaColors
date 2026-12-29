package com.heptacolors.app.network;

import com.heptacolors.app.data.SessionManager;
import com.heptacolors.app.model.LevelInfo;
import com.heptacolors.app.model.ScoreRecord;
import com.heptacolors.app.model.UserSession;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * REST client for the HeptaColors Node.js backend.
 * Always queries and posts under platform = "android".
 */
public class ApiClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final String PLATFORM = "android";

    private final SessionManager session;

    public ApiClient(SessionManager session) {
        this.session = session;
    }

    public OkHttpClient buildHttpClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .writeTimeout(8, TimeUnit.SECONDS);

        if (session.isTrustDevCert()) {
            try {
                final TrustManager[] trustAll = new TrustManager[]{
                        new X509TrustManager() {
                            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
                        }
                };
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, trustAll, new SecureRandom());
                builder.sslSocketFactory(sslContext.getSocketFactory(), (X509TrustManager) trustAll[0]);
                builder.hostnameVerifier((hostname, sslSession) -> true);
            } catch (Exception ignored) {
            }
        }
        return builder.build();
    }

    public UserSession login(String email, String password) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("email", email);
        payload.put("password", password);

        JSONObject data = postJson("/api/auth/login", payload, null);
        JSONObject user = data.getJSONObject("user");
        String token = data.getString("token");
        return new UserSession(user.getInt("user_id"), user.getString("name"), user.getString("email"), token);
    }

    public UserSession register(String name, String email, String password) throws Exception {
        JSONObject payload = new JSONObject();
        payload.put("name", name);
        payload.put("email", email);
        payload.put("password", password);

        JSONObject data = postJson("/api/auth/register", payload, null);
        JSONObject user = data.getJSONObject("user");
        String token = data.getString("token");
        return new UserSession(user.getInt("user_id"), user.getString("name"), user.getString("email"), token);
    }

    /**
     * Matches backends/routes/authRoutes.js: PUT /api/auth/profile
     * currentPassword is required for any change; name, email, and newPassword are optional.
     */
    public UserSession updateProfile(String currentPassword, String name, String email, String newPassword) throws Exception {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) {
            throw new IllegalStateException("Please sign in to update your online profile.");
        }
        JSONObject payload = new JSONObject();
        payload.put("currentPassword", currentPassword);
        if (name != null && !name.trim().isEmpty()) {
            payload.put("name", name.trim());
        }
        if (email != null && !email.trim().isEmpty()) {
            payload.put("email", email.trim());
        }
        if (newPassword != null && !newPassword.isEmpty()) {
            payload.put("newPassword", newPassword);
        }

        JSONObject data = putJson("/api/auth/profile", payload, active.token);
        JSONObject user = data.optJSONObject("user");
        String updatedName = user != null ? user.optString("name", active.name) : active.name;
        String updatedEmail = user != null ? user.optString("email", active.email) : active.email;
        int updatedId = user != null ? user.optInt("user_id", active.userId) : active.userId;
        String updatedToken = data.optString("token", active.token);
        return new UserSession(updatedId, updatedName, updatedEmail, updatedToken);
    }

    public boolean submitAndroidScore(int levelId, int points, double timeSec) throws Exception {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) return false;

        JSONObject payload = new JSONObject();
        payload.put("level_id", levelId);
        payload.put("points", points);
        payload.put("time_sec", timeSec);
        payload.put("platform", PLATFORM);

        postJson("/api/scores", payload, active.token);
        return true;
    }

    public Map<Integer, List<ScoreRecord>> fetchAndroidUserScores(int userId) throws Exception {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) {
            throw new IllegalStateException("Not signed in");
        }
        JSONObject data = getJson("/api/scores/android/" + userId, active.token);
        Map<Integer, List<ScoreRecord>> grouped = new LinkedHashMap<>();
        JSONObject scoresByLevel = data.optJSONObject("scores_by_level");
        if (scoresByLevel == null) return grouped;

        Iterator<String> keys = scoresByLevel.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject grp = scoresByLevel.getJSONObject(key);
            int levelId = grp.getInt("level_id");
            String levelMode = grp.getString("level_mode");
            int numSides = grp.getInt("num_sides");
            JSONArray scores = grp.optJSONArray("scores");
            if (scores == null) continue;
            List<ScoreRecord> list = new ArrayList<>();
            for (int i = 0; i < scores.length(); i++) {
                JSONObject s = scores.getJSONObject(i);
                list.add(new ScoreRecord(
                        s.optLong("score_id", i),
                        userId,
                        active.name,
                        levelId,
                        levelMode,
                        numSides,
                        s.getInt("points"),
                        s.getDouble("time_sec"),
                        PLATFORM,
                        s.optString("created_at", ""),
                        true
                ));
            }
            grouped.put(levelId, list);
        }
        return grouped;
    }

    public List<ScoreRecord> fetchAndroidLeaderboard(int levelId, int limit) throws Exception {
        UserSession active = session.getSession();
        if (active == null || !active.isOnlineAuthenticated()) {
            throw new IllegalStateException("Not signed in");
        }
        String path = "/api/scores/android?level_id=" + levelId + "&limit=" + Math.max(1, Math.min(100, limit));
        JSONObject data = getJson(path, active.token);
        JSONArray rows = data.optJSONArray("leaderboard");
        LevelInfo lvl = LevelInfo.findById(levelId);
        List<ScoreRecord> list = new ArrayList<>();
        if (rows == null) return list;

        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            list.add(new ScoreRecord(
                    r.optLong("score_id", i),
                    r.optInt("user_id", 0),
                    r.optString("user", "Player"),
                    levelId,
                    lvl.name,
                    lvl.numSides,
                    r.getInt("points"),
                    r.getDouble("time_sec"),
                    PLATFORM,
                    r.optString("created_at", ""),
                    true
            ));
        }
        return list;
    }

    private JSONObject postJson(String path, JSONObject body, String bearerToken) throws Exception {
        Request.Builder rb = new Request.Builder()
                .url(session.getServerUrl() + path)
                .post(RequestBody.create(body.toString(), JSON));
        if (bearerToken != null && !bearerToken.isEmpty()) {
            rb.header("Authorization", "Bearer " + bearerToken);
        }
        try (Response res = buildHttpClient().newCall(rb.build()).execute()) {
            String raw = res.body() != null ? res.body().string() : "{}";
            JSONObject json = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (!res.isSuccessful()) {
                throw new Exception(extractError(json, "Request failed (" + res.code() + ")"));
            }
            return json;
        }
    }

    private JSONObject putJson(String path, JSONObject body, String bearerToken) throws Exception {
        Request.Builder rb = new Request.Builder()
                .url(session.getServerUrl() + path)
                .put(RequestBody.create(body.toString(), JSON));
        if (bearerToken != null && !bearerToken.isEmpty()) {
            rb.header("Authorization", "Bearer " + bearerToken);
        }
        try (Response res = buildHttpClient().newCall(rb.build()).execute()) {
            String raw = res.body() != null ? res.body().string() : "{}";
            JSONObject json = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (!res.isSuccessful()) {
                throw new Exception(extractError(json, "Request failed (" + res.code() + ")"));
            }
            return json;
        }
    }

    private JSONObject getJson(String path, String bearerToken) throws Exception {
        Request.Builder rb = new Request.Builder()
                .url(session.getServerUrl() + path)
                .get();
        if (bearerToken != null && !bearerToken.isEmpty()) {
            rb.header("Authorization", "Bearer " + bearerToken);
        }
        try (Response res = buildHttpClient().newCall(rb.build()).execute()) {
            String raw = res.body() != null ? res.body().string() : "{}";
            JSONObject json = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (!res.isSuccessful()) {
                throw new Exception(extractError(json, "Request failed (" + res.code() + ")"));
            }
            return json;
        }
    }

    private String extractError(JSONObject json, String fallback) {
        if (json.has("error")) return json.optString("error", fallback);
        JSONArray errs = json.optJSONArray("errors");
        if (errs != null && errs.length() > 0) {
            JSONObject first = errs.optJSONObject(0);
            if (first != null && first.has("msg")) return first.optString("msg", fallback);
        }
        return fallback;
    }

    public String getWebSocketUrl() {
        String base = session.getServerUrl();
        if (base.startsWith("https://")) {
            return "wss://" + base.substring("https://".length()) + "/ws/competitive";
        } else if (base.startsWith("http://")) {
            return "ws://" + base.substring("http://".length()) + "/ws/competitive";
        }
        return "wss://" + base + "/ws/competitive";
    }
}
