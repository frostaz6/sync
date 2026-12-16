package com.resync.app.net.oauth;

import android.util.Log;

import com.android.volley.VolleyError;

/**
 * Safe, user-copyable thread diagnostics. Never include bearer tokens, cookies,
 * response bodies or HTTP headers.
 */
public final class CommentsDiagnostics {
    private static volatile String latest;

    public static void clear() {
        latest = null;
    }

    public static void record(String stage, String endpoint, VolleyError error) {
        int status = error != null && error.networkResponse != null
                ? error.networkResponse.statusCode : -1;
        String type = error == null ? "unknown" : error.getClass().getSimpleName();
        latest = "ReSync comments diagnostics v1"
                + "\nStage: " + stage
                + "\nEndpoint: " + endpoint
                + "\nHTTP status: " + (status < 0 ? "no HTTP response" : status)
                + "\nError type: " + type;
        Log.e("ReSyncComments", latest);
    }

    public static void recordTokenFailure(String reason) {
        // Failure text from the token exchange is a status, never its response body.
        latest = "ReSync comments diagnostics v1"
                + "\nStage: Android anonymous comments token"
                + "\nEndpoint: https://www.reddit.com/auth/v2/oauth/access-token/loid"
                + "\nReason: " + (reason == null ? "Unknown token failure" : reason);
        Log.e("ReSyncComments", latest);
    }

    public static String getReport() {
        return latest;
    }

    private CommentsDiagnostics() {}
}
