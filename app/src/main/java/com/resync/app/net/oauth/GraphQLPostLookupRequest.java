package com.resync.app.net.oauth;

import android.content.Context;
import android.util.Log;

import com.android.volley.AuthFailureError;
import com.android.volley.NetworkResponse;
import com.android.volley.ParseError;
import com.android.volley.Response;
import com.android.volley.VolleyError;
import com.android.volley.toolbox.HttpHeaderParser;
import com.resync.app.net.OAuthRequestManager;
import com.resync.app.net.RedditRequest;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Last-resort post metadata lookup when /duplicates and /by_id both fail.
 * Uses Reddit's Android PostsByIds persisted GraphQL operation. A response is
 * adapted to the legacy one-post Listing consumed by both albums and comments.
 * No token, cookie, GraphQL response body, or private headers are logged.
 */
final class GraphQLPostLookupRequest extends RedditRequest<JSONObject> {
    private static final String TAG = "ReSyncPostLookup";
    private static final String URL = "https://gql-fed.reddit.com/";
    private static final String HASH =
            "0e471495bcba33554b6c540b3cf1cae23dd5432a8b741dddc7fd6717dc2520a7";
    private final String postId;
    private final byte[] body;
    private final MobileCommentsAuth.Credentials androidCredentials;

    static void lookup(Context context, String id, Response.Listener<JSONObject> listener,
            Response.ErrorListener errorListener) {
        OAuthRequestManager.sendWithAppContext(new GraphQLPostLookupRequest(
                context, id, listener, errorListener, null));
    }

    private GraphQLPostLookupRequest(Context context, String postId,
            Response.Listener<JSONObject> listener, Response.ErrorListener errorListener,
            MobileCommentsAuth.Credentials credentials) {
        super(context, Method.POST, URL, listener, error -> {
            int status = error != null && error.networkResponse != null
                    ? error.networkResponse.statusCode : -1;
            Log.w(TAG, "PostsByIds " + (credentials == null ? "web" : "Android")
                    + " request failed: HTTP " + status + " "
                    + (error == null ? "unknown" : error.getClass().getSimpleName()));
            if (credentials == null && (status == 401 || status == 403)) {
                MobileCommentsAuth.getAsync(new MobileCommentsAuth.Callback() {
                    @Override public void onReady(MobileCommentsAuth.Credentials mobile) {
                        GraphQLPostLookupRequest retry = new GraphQLPostLookupRequest(
                                context, postId, listener, errorListener, mobile);
                        retry.setToken(mobile.token);
                        OAuthRequestManager.enqueueDirect(retry);
                    }
                    @Override public void onFailure(String reason) {
                        if (errorListener != null) errorListener.onErrorResponse(
                                new VolleyError("PostsByIds Android token unavailable: " + reason, error));
                    }
                });
            } else if (errorListener != null) {
                errorListener.onErrorResponse(error);
            }
        });
        this.postId = postId.startsWith("t3_") ? postId.substring(3) : postId;
        this.androidCredentials = credentials;
        try {
            JSONObject vars = new JSONObject();
            vars.put("ids", new JSONArray().put("t3_" + this.postId));
            vars.put("includePostContentPostHint", true);
            vars.put("includePostContentThumbnailEnabled", true);
            JSONObject persisted = new JSONObject()
                    .put("version", 1).put("sha256Hash", HASH);
            JSONObject query = new JSONObject()
                    .put("operationName", "PostsByIds")
                    .put("variables", vars)
                    .put("extensions", new JSONObject().put("persistedQuery", persisted));
            body = query.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            throw new IllegalStateException("Could not create PostsByIds GraphQL query", e);
        }
        setShouldCache(false);
    }

    @Override public Map<String, String> getHeaders() throws AuthFailureError {
        return androidCredentials != null ? androidCredentials.headers() : super.getHeaders();
    }

    @Override public String getBodyContentType() {
        return "application/json; charset=utf-8";
    }

    @Override public byte[] getBody() {
        return body;
    }

    @Override public Response<JSONObject> parseNetworkResponse(NetworkResponse response) {
        try {
            JSONObject result = new JSONObject(new String(response.data, StandardCharsets.UTF_8));
            JSONObject data = result.optJSONObject("data");
            JSONArray posts = data == null ? null : data.optJSONArray("postsInfoByIds");
            if (posts == null || posts.length() < 1 || posts.isNull(0)) {
                JSONArray errors = result.optJSONArray("errors");
                String reason = errors != null && errors.length() > 0
                        ? errors.optJSONObject(0).optString("message", "post unavailable")
                        : "post unavailable (may require a signed-in or age-verified session)";
                throw new JSONException("PostsByIds returned no accessible post: " + reason);
            }
            JSONObject node = posts.getJSONObject(0);
            JSONObject legacy = GraphQLPostSearch.adapt(node);
            String returnedId = legacy.optString("id", "");
            if (!postId.equals(returnedId)) {
                throw new JSONException("Post ID mismatch from PostsByIds");
            }
            JSONObject listing = new JSONObject().put("kind", "Listing")
                    .put("data", new JSONObject().put("children", new JSONArray()
                            .put(new JSONObject().put("kind", "t3").put("data", legacy))));
            Log.i(TAG, "PostsByIds lookup succeeded, post=" + postId
                    + ", gallery=" + legacy.optBoolean("is_gallery"));
            return Response.success(listing, HttpHeaderParser.parseCacheHeaders(response));
        } catch (Exception e) {
            Log.e(TAG, "Could not adapt PostsByIds post: " + e.getMessage());
            return Response.error(new ParseError(e));
        }
    }

    @Override public VolleyError parseNetworkError(VolleyError error) {
        int status = error != null && error.networkResponse != null
                ? error.networkResponse.statusCode : -1;
        Log.w(TAG, "GraphQL PostsByIds HTTP " + status);
        return super.parseNetworkError(error);
    }
}
