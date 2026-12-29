package com.heptacolors.app.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.heptacolors.app.model.UserSession;

public class SessionManager {
    private static final String PREF_NAME = "hepta_colors_prefs";
    private static final String KEY_TOKEN = "hepta_jwt_token";
    private static final String KEY_USER_ID = "hepta_user_id";
    private static final String KEY_USER_NAME = "hepta_user_name";
    private static final String KEY_USER_EMAIL = "hepta_user_email";
    private static final String KEY_OFFLINE_NAME = "hepta_offline_name";
    private static final String KEY_SERVER_URL = "hepta_server_url";
    private static final String KEY_TRUST_DEV_CERT = "hepta_trust_dev_cert";
    private static final String KEY_TOUCH_MODE = "hepta_touch_mode";
    private static final String KEY_SHOW_DPAD = "hepta_show_dpad";
    private static final String KEY_MUTED = "hepta_muted";

    private static final String DEFAULT_SERVER_URL = "https://192.168.1.103:3001";

    private final SharedPreferences prefs;

    public SessionManager(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public void saveSession(int userId, String name, String email, String token) {
        prefs.edit()
                .putInt(KEY_USER_ID, userId)
                .putString(KEY_USER_NAME, name)
                .putString(KEY_USER_EMAIL, email)
                .putString(KEY_TOKEN, token)
                .putString(KEY_OFFLINE_NAME, name)
                .apply();
    }

    public void clearSession() {
        prefs.edit()
                .remove(KEY_TOKEN)
                .remove(KEY_USER_ID)
                .remove(KEY_USER_NAME)
                .remove(KEY_USER_EMAIL)
                .apply();
    }

    public UserSession getSession() {
        String token = prefs.getString(KEY_TOKEN, null);
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        return new UserSession(
                prefs.getInt(KEY_USER_ID, 0),
                prefs.getString(KEY_USER_NAME, "Player"),
                prefs.getString(KEY_USER_EMAIL, ""),
                token
        );
    }

    public String getEffectivePlayerName() {
        UserSession session = getSession();
        if (session != null && session.name != null && !session.name.trim().isEmpty()) {
            return session.name;
        }
        String local = prefs.getString(KEY_OFFLINE_NAME, "Offline Player");
        return (local == null || local.trim().isEmpty()) ? "Offline Player" : local.trim();
    }

    public int getEffectiveUserId() {
        UserSession session = getSession();
        return session != null ? session.userId : 0;
    }

    public void setOfflineName(String name) {
        prefs.edit().putString(KEY_OFFLINE_NAME, name == null ? "Offline Player" : name.trim()).apply();
    }

    public String getServerUrl() {
        String raw = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL);
        if (raw == null || raw.trim().isEmpty()) return DEFAULT_SERVER_URL;
        return raw.trim().replaceAll("/+$", "");
    }

    public void setServerUrl(String url) {
        String clean = (url == null || url.trim().isEmpty()) ? DEFAULT_SERVER_URL : url.trim().replaceAll("/+$", "");
        prefs.edit().putString(KEY_SERVER_URL, clean).apply();
    }

    public boolean isTrustDevCert() {
        return prefs.getBoolean(KEY_TRUST_DEV_CERT, true);
    }

    public void setTrustDevCert(boolean trust) {
        prefs.edit().putBoolean(KEY_TRUST_DEV_CERT, trust).apply();
    }

    public String getTouchMode() {
        return prefs.getString(KEY_TOUCH_MODE, "swipe");
    }

    public void setTouchMode(String mode) {
        prefs.edit().putString(KEY_TOUCH_MODE, "tilt".equals(mode) ? "tilt" : "swipe").apply();
    }

    public boolean isShowDpad() {
        return prefs.getBoolean(KEY_SHOW_DPAD, false);
    }

    public void setShowDpad(boolean show) {
        prefs.edit().putBoolean(KEY_SHOW_DPAD, show).apply();
    }

    public boolean isMuted() {
        return prefs.getBoolean(KEY_MUTED, false);
    }

    public void setMuted(boolean muted) {
        prefs.edit().putBoolean(KEY_MUTED, muted).apply();
    }
}
