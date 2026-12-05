package com.resync.app.media.video;

import android.net.Uri;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.upstream.HttpDataSource;
import java.util.List;

public final class RedditPlayback {
    private RedditPlayback() {}
    private static Uri redditUri(String url) {
        if (url == null) return null;
        Uri uri = Uri.parse(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                !"v.redd.it".equalsIgnoreCase(uri.getHost())) return null;
        List<String> parts = uri.getPathSegments();
        return !parts.isEmpty() && parts.get(0).matches("[A-Za-z0-9]+") ? uri : null;
    }
    public static String dashUrl(String url) {
        Uri uri = redditUri(url);
        return uri == null ? null : "https://v.redd.it/" +
                uri.getPathSegments().get(0) + "/DASHPlaylist.mpd";
    }
    public static String initialUrl(String url) {
        Uri uri = redditUri(url);
        if (uri == null) return url;
        String path = uri.getPath();
        if (path != null && path.endsWith(".mpd")) return url;
        if (path != null && path.endsWith(".m3u8") &&
                uri.getEncodedQuery() != null && !uri.getEncodedQuery().isEmpty()) return url;
        return dashUrl(url);
    }
    public static String fallbackUrl(String attemptedUrl) {
        Uri uri = redditUri(attemptedUrl);
        return uri != null && uri.getPath() != null && uri.getPath().endsWith(".m3u8")
                ? dashUrl(attemptedUrl) : null;
    }
    public static String redact(String text) {
        if (text == null) return "";
        return text.replaceAll("(?i)(https?://[^\\s?#<>\"']+)\\?[^\\s<>\"']+", "$1?[REDACTED]")
                .replaceAll("(?i)(Bearer\\s+)\\S+", "$1[REDACTED]")
                .replaceAll("(?i)((?:cookie|authorization|access_token|refresh_token|reddit_session|api_key|client_secret)\\s*[:=]\\s*)[^\\r\\n]+", "$1[REDACTED]");
    }
    public static String describe(Throwable error) {
        StringBuilder out = new StringBuilder();
        if (error instanceof PlaybackException) {
            PlaybackException playback = (PlaybackException) error;
            out.append("ExoPlayer error: ").append(playback.getErrorCodeName())
                    .append(" (").append(playback.errorCode).append(")\n");
        }
        Throwable cause = error;
        for (int i = 0; cause != null && i < 10; i++, cause = cause.getCause()) {
            out.append("Cause ").append(i).append(": ").append(cause.getClass().getName()).append("\n");
            if (cause instanceof HttpDataSource.HttpDataSourceException) {
                HttpDataSource.HttpDataSourceException http = (HttpDataSource.HttpDataSourceException) cause;
                if (http.dataSpec != null) {
                    out.append("Failed request: ").append(redact(http.dataSpec.uri.toString())).append("\n");
                }
            }
            if (cause instanceof HttpDataSource.InvalidResponseCodeException) {
                HttpDataSource.InvalidResponseCodeException http = (HttpDataSource.InvalidResponseCodeException) cause;
                out.append("HTTP status: ").append(http.responseCode).append("\n");
            }
        }
        return out.toString();
    }
}
