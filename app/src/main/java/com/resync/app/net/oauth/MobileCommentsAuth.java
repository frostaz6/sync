package com.resync.app.net.oauth;

import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Read-only, anonymous Android-client token for Reddit's PostComments GraphQL operation.
 * The app's normal web-session OAuth token continues to be used for all other requests.
 * Tokens and session values are held in memory only and never logged or copied to UI.
 */
final class MobileCommentsAuth {
    private static final String TAG = "ReSyncComments";
    private static final String ENDPOINT =
            "https://www.reddit.com/auth/v2/oauth/access-token/loid";
    // Android OAuth public client identifier; not a user credential or private secret.
    private static final String CLIENT_ID = "ohXpoqrZYub1kg";
    // An Android app version documented in redlib's oauth_resources.rs.
    private static final String USER_AGENT =
            "Reddit/Version 2024.22.1/Build 1652272/Android 14";
    private static final String DEVICE_ID = UUID.randomUUID().toString();
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .callTimeout(20, TimeUnit.SECONDS).build();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static Credentials cached;
    private static long validUntilMs;

    interface Callback {
        void onReady(Credentials credentials);
        void onFailure(String reason);
    }

    static final class Credentials {
        final String token;
        final String loid;
        final String session;

        Credentials(String token, String loid, String session) {
            this.token = token;
            this.loid = loid;
            this.session = session;
        }

        Map<String, String> headers() {
            Map<String, String> h = deviceHeaders();
            h.put("Authorization", "Bearer " + token);
            if (loid != null && !loid.isEmpty()) h.put("x-reddit-loid", loid);
            if (session != null && !session.isEmpty()) h.put("x-reddit-session", session);
            return h;
        }
    }

    private static Map<String, String> deviceHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", USER_AGENT);
        headers.put("x-reddit-retry", "algo=no-retries");
        headers.put("x-reddit-compression", "1");
        headers.put("x-reddit-qos", "12.345");
        headers.put("x-reddit-media-codecs", "available-codecs=video/avc, video/hevc");
        headers.put("client-vendor-id", DEVICE_ID);
        headers.put("X-Reddit-Device-Id", DEVICE_ID);
        headers.put("Content-Type", "application/json; charset=UTF-8");
        return headers;
    }

    static void getAsync(Callback callback) {
        Credentials fresh;
        synchronized (LOCK) {
            fresh = System.currentTimeMillis() < validUntilMs ? cached : null;
        }
        if (fresh != null) {
            MAIN.post(() -> callback.onReady(fresh));
            return;
        }
        // Network I/O must not block the main thread. At most one fallback is
        // initiated per failed GraphQL request; subsequent calls use the cache.
        new Thread(() -> {
            Credentials result = null;
            String failure = null;
            try {
                result = mint();
            } catch (Exception e) {
                failure = e.getMessage();
                Log.w(TAG, "Anonymous comments token exchange failed: "
                        + (failure == null ? e.getClass().getSimpleName() : failure));
            }
            final Credentials delivered = result;
            final String reason = failure == null ? "anonymous mobile token unavailable" : failure;
            MAIN.post(() -> {
                if (delivered != null) callback.onReady(delivered);
                else callback.onFailure(reason);
            });
        }, "ReSyncCommentsMobileAuth").start();
    }

    private static Credentials mint() throws Exception {
        String basic = Base64.encodeToString((CLIENT_ID + ":").getBytes(
                java.nio.charset.StandardCharsets.UTF_8), Base64.NO_WRAP);
        RequestBody body = RequestBody.create(
                MediaType.parse("application/json; charset=UTF-8"),
                "{\"scopes\":[\"*\",\"email\",\"pii\"]}");
        Request.Builder request = new Request.Builder()
                .url(ENDPOINT)
                .post(body)
                .header("Authorization", "Basic " + basic);
        for (Map.Entry<String, String> header : deviceHeaders().entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        try (Response response = CLIENT.newCall(request.build()).execute()) {
            if (!response.isSuccessful()) {
                throw new IOException("mobile token endpoint HTTP " + response.code());
            }
            if (response.body() == null) throw new IOException("mobile token endpoint returned no body");
            JSONObject json = new JSONObject(response.body().string());
            String token = json.optString("access_token", "");
            if (token.isEmpty()) throw new IOException("mobile token endpoint returned no access_token");
            long ttl = json.optLong("expires_in", 0L);
            if (ttl <= 0) ttl = 3600L;
            Credentials credentials = new Credentials(token,
                    response.header("x-reddit-loid", ""),
                    response.header("x-reddit-session", ""));
            synchronized (LOCK) {
                cached = credentials;
                validUntilMs = System.currentTimeMillis() + Math.max(60, ttl - 120) * 1000L;
            }
            Log.i(TAG, "Anonymous comments token obtained (expires in seconds=" + ttl + ")");
            return credentials;
        }
    }

    private MobileCommentsAuth() {}
}
