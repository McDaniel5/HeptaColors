package com.heptacolors.app.model;

public class UserSession {
    public final int userId;
    public final String name;
    public final String email;
    public final String token;

    public UserSession(int userId, String name, String email, String token) {
        this.userId = userId;
        this.name = name;
        this.email = email;
        this.token = token;
    }

    public boolean isOnlineAuthenticated() {
        return token != null && !token.trim().isEmpty();
    }
}
