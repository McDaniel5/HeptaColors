package com.heptacolors.app.network;

import org.json.JSONObject;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * WebSocket signaling & state relay matching backends/server.js /ws/competitive.
 */
public class CompetitiveSocketClient {
    public interface Listener {
        void onMessage(JSONObject msg);
        void onDisconnected(String reason);
    }

    private final OkHttpClient client;
    private final String wsUrl;
    private final Listener listener;
    private WebSocket socket;

    public CompetitiveSocketClient(ApiClient apiClient, Listener listener) {
        this.client = apiClient.buildHttpClient();
        this.wsUrl = apiClient.getWebSocketUrl();
        this.listener = listener;
    }

    public void connect(String roomCodeToJoin, int sides) {
        Request request = new Request.Builder().url(wsUrl).build();
        socket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket webSocket, Response response) {
                try {
                    JSONObject msg = new JSONObject();
                    if (roomCodeToJoin == null || roomCodeToJoin.isEmpty()) {
                        msg.put("type", "create_room");
                        msg.put("sides", sides);
                    } else {
                        msg.put("type", "join_room");
                        msg.put("code", roomCodeToJoin);
                    }
                    webSocket.send(msg.toString());
                } catch (Exception e) {
                    listener.onDisconnected(e.getMessage());
                }
            }

            @Override
            public void onMessage(WebSocket webSocket, String text) {
                try {
                    listener.onMessage(new JSONObject(text));
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                listener.onDisconnected(t.getMessage() != null ? t.getMessage() : "Connection failed");
            }

            @Override
            public void onClosed(WebSocket webSocket, int code, String reason) {
                listener.onDisconnected(reason != null && !reason.isEmpty() ? reason : "Disconnected");
            }
        });
    }

    public void send(JSONObject msg) {
        if (socket != null) {
            socket.send(msg.toString());
        }
    }

    public void close() {
        if (socket != null) {
            socket.close(1000, "closed");
            socket = null;
        }
    }
}
