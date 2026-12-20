package com.resync.app.media.video;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import com.google.android.exoplayer2.ExoPlayer;
import com.google.android.exoplayer2.MediaItem;
import com.google.android.exoplayer2.PlaybackException;
import com.google.android.exoplayer2.Player;
import com.google.android.exoplayer2.ext.okhttp.OkHttpDataSource;
import com.google.android.exoplayer2.source.MediaSource;
import com.google.android.exoplayer2.source.ProgressiveMediaSource;
import com.google.android.exoplayer2.source.dash.DashMediaSource;
import com.google.android.exoplayer2.source.hls.HlsMediaSource;
import com.google.android.exoplayer2.upstream.HttpDataSource;
import com.resync.app.net.OkHttpHelper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

/** Reddit media URLs are opaque, signed when supplied, and may expire. */
public final class RedditPlayback {
    private static final String TAG = "ReSyncRedditVideo";
    private static final Pattern POST_PATH = Pattern.compile("(?:^|/)comments/([a-zA-Z0-9]+)(?:/|$|[?#])");
    private static final LinkedHashMap<String, Metadata> KNOWN = new LinkedHashMap<>(32, .75f, true);
    private static final OkHttpClient REFRESH = new OkHttpClient.Builder()
            .callTimeout(12, TimeUnit.SECONDS).connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS).build();

    private RedditPlayback() {}

    private static final class Metadata {
        String postId, hls, dash;
        final LinkedHashSet<String> mp4 = new LinkedHashSet<>();
    }

    public static String videoId(String url) {
        if (url == null || url.isEmpty()) return null;
        Uri uri = Uri.parse(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
        String host = uri.getHost();
        if (!"v.redd.it".equalsIgnoreCase(host) && !"packaged-media.redd.it".equalsIgnoreCase(host)) return null;
        List<String> parts = uri.getPathSegments();
        return !parts.isEmpty() && parts.get(0).matches("[A-Za-z0-9]+") ? parts.get(0) : null;
    }

    public static boolean isReddit(String url) { return videoId(url) != null; }

    private static boolean matches(String id, String url) { return id != null && id.equals(videoId(url)); }
    private static boolean hasExtension(String url, String ext) {
        String path = url == null ? null : Uri.parse(url).getPath();
        return path != null && path.endsWith(ext);
    }
    private static boolean hasQuery(String url) {
        return url != null && Uri.parse(url).getEncodedQuery() != null;
    }
    private static boolean packagedMp4(String url) {
        return url != null && "packaged-media.redd.it".equalsIgnoreCase(Uri.parse(url).getHost())
                && hasExtension(url, ".mp4");
    }
    private static String postId(String raw) {
        if (raw == null) return null;
        if (raw.matches("(?:t3_)?[A-Za-z0-9]+")) return raw.startsWith("t3_") ? raw.substring(3) : raw;
        Matcher matcher = POST_PATH.matcher(raw);
        return matcher.find() ? matcher.group(1) : null;
    }
    private static synchronized Metadata metadata(String id) {
        Metadata m = KNOWN.get(id);
        if (m == null) {
            m = new Metadata();
            KNOWN.put(id, m);
            if (KNOWN.size() > 256) KNOWN.remove(KNOWN.keySet().iterator().next());
        }
        return m;
    }
    public static synchronized void rememberPost(String source, String post) {
        String id = videoId(source);
        String p = postId(post);
        if (id != null && p != null) metadata(id).postId = p;
    }
    public static synchronized void remember(String source, String post, JSONObject video) {
        String id = videoId(source);
        if (id == null) return;
        rememberPost(source, post);
        if (video == null) return;
        Metadata m = metadata(id);
        String hls = org.jsoup.parser.Parser.unescapeEntities(video.optString("hls_url", ""), false);
        String dash = org.jsoup.parser.Parser.unescapeEntities(video.optString("dash_url", ""), false);
        String mp4 = video.optString("fallback_url", "");
        if (matches(id, hls) && hasExtension(hls, ".m3u8")
                && (m.hls == null || hasQuery(hls) || !hasQuery(m.hls))) m.hls = hls;
        if (matches(id, dash) && hasExtension(dash, ".mpd")
                && (m.dash == null || hasQuery(dash) || !hasQuery(m.dash))) m.dash = dash;
        // DASH_720.mp4 is often video-only; never silently substitute it for audio+video.
        if (matches(id, mp4) && packagedMp4(mp4)) m.mp4.add(mp4);
    }

    private static String standard(String id, String file) {
        return "https://v.redd.it/" + id + "/" + file;
    }

    public static synchronized String initialUrl(String source) {
        source = source == null ? null : org.jsoup.parser.Parser.unescapeEntities(source, false);
        String id = videoId(source);
        if (id == null) return source;
        Metadata m = metadata(id);
        // Prefer a signed URL as returned by Reddit. Do not discard its query or rewrite it.
        if (hasQuery(source) && (hasExtension(source, ".m3u8") || hasExtension(source, ".mpd") || packagedMp4(source))) return source;
        if (m.hls != null && hasQuery(m.hls)) return m.hls;
        if (m.dash != null && hasQuery(m.dash)) return m.dash;
        if (hasExtension(source, ".m3u8") || hasExtension(source, ".mpd") || packagedMp4(source)) return source;
        return m.hls != null ? m.hls : standard(id, "HLSPlaylist.m3u8");
    }

    private static synchronized List<String> alternatives(String id) {
        Metadata m = metadata(id);
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        if (m.hls != null) urls.add(m.hls);
        if (m.dash != null) urls.add(m.dash);
        urls.add(standard(id, "DASHPlaylist.mpd"));
        urls.add(standard(id, "HLSPlaylist.m3u8"));
        urls.addAll(m.mp4);
        return new ArrayList<>(urls);
    }

    private static synchronized String lookupPost(String id) { return metadata(id).postId; }

    // Read only the matching public video player. Never log the HTML or signed URLs.
    static synchronized boolean parsePage(String id, String html) {
        for (Element player : Jsoup.parse(html).select("shreddit-player[src]")) {
            String hls = player.attr("src");
            if (!matches(id, hls)) continue;
            Metadata m = metadata(id);
            if (hasExtension(hls, ".m3u8")) m.hls = hls;
            if (hasExtension(hls, ".mpd")) m.dash = hls;
            if (player.hasAttr("packaged-media-json")) {
                try {
                    JSONObject json = new JSONObject(player.attr("packaged-media-json"));
                    JSONObject playback = json.optJSONObject("playbackMp4s");
                    JSONArray variants = playback == null ? null : playback.optJSONArray("permutations");
                    // Keep up to two actual packaged H.264 renditions (mid and best).
                    ArrayList<String> urls = new ArrayList<>();
                    for (int i = 0; variants != null && i < variants.length(); i++) {
                        JSONObject variant = variants.optJSONObject(i);
                        JSONObject source = variant == null ? null : variant.optJSONObject("source");
                        if (source == null) continue;
                        String url = source.optString("url");
                        if (matches(id, url) && packagedMp4(url)
                                && "H264".equalsIgnoreCase(source.optString("videoCodec", variant.optString("videoCodec", "H264")))) urls.add(url);
                    }
                    if (!urls.isEmpty()) {
                        m.mp4.clear();
                        m.mp4.add(urls.get(urls.size() / 2));
                        m.mp4.add(urls.get(urls.size() - 1));
                    }
                } catch (Exception ignored) { /* HLS still usable. */ }
            }
            return true;
        }
        return false;
    }

    public static String redact(String text) {
        if (text == null) return "";
        return text.replaceAll("(?i)(https?://[^\\s?#<>\\\"']+)\\?[^\\s<>\\\"']+", "$1?[REDACTED]")
                .replaceAll("(?i)(Bearer\\s+)\\S+", "$1[REDACTED]")
                .replaceAll("(?i)((?:cookie|authorization|access_token|refresh_token|reddit_session|api_key|client_secret)\\s*[:=]\\s*)[^\\r\\n]+", "$1[REDACTED]");
    }

    public static void showDiagnostics(android.content.Context context, String diagnostics) {
        new androidx.appcompat.app.AlertDialog.Builder(context)
                .setTitle("Video playback diagnostics").setMessage(diagnostics)
                .setPositiveButton("Copy", (dialog, which) -> {
                    android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                            context.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Video diagnostics", diagnostics));
                }).setNegativeButton("Close", null).show();
    }

    public static String describe(PlaybackException error) {
        if (error == null) return "Buffering timed out (20 seconds)";
        StringBuilder out = new StringBuilder(error.getErrorCodeName()).append(" (").append(error.errorCode).append(")");
        Throwable cause = error;
        for (int i = 0; cause != null && i < 10; i++, cause = cause.getCause()) {
            out.append("\nCause: ").append(cause.getClass().getSimpleName());
            if (cause instanceof HttpDataSource.HttpDataSourceException) {
                HttpDataSource.HttpDataSourceException http = (HttpDataSource.HttpDataSourceException) cause;
                if (http.dataSpec != null) out.append(" ").append(redact(http.dataSpec.uri.toString()));
            }
            if (cause instanceof HttpDataSource.InvalidResponseCodeException)
                out.append(" HTTP ").append(((HttpDataSource.InvalidResponseCodeException) cause).responseCode);
        }
        return out.toString();
    }

    public static MediaSource mediaSource(String url) {
        // Bypass the long-lived manifest cache on Reddit: old playlists may have expired signatures.
        OkHttpDataSource.Factory factory = new OkHttpDataSource.Factory(OkHttpHelper.getUserAgentClient());
        MediaItem item = MediaItem.fromUri(url);
        if (hasExtension(url, ".m3u8")) return new HlsMediaSource.Factory(factory).createMediaSource(item);
        if (hasExtension(url, ".mpd")) return new DashMediaSource.Factory(factory).createMediaSource(item);
        return new ProgressiveMediaSource.Factory(factory).createMediaSource(item);
    }

    public interface Events {
        void update(String message);
        void failed(String diagnostics);
    }

    /** One bounded recovery sequence per player/source. All player calls occur on its UI looper. */
    public static final class Session implements Player.Listener {
        private final ExoPlayer player;
        private final String id, original;
        private final Events events;
        private final Handler handler;
        private final LinkedHashSet<String> tried = new LinkedHashSet<>();
        private final StringBuilder trace = new StringBuilder("ReSync Reddit video diagnostics v2\n");
        private final Runnable timeout;
        private Call call;
        private boolean closed, refreshing, refreshed, terminal;
        private long position;

        public Session(ExoPlayer player, String source, Events events) {
            this.player = player;
            this.original = source;
            this.id = videoId(source);
            this.events = events;
            this.handler = new Handler(player.getApplicationLooper());
            this.timeout = () -> {
                if (player.getPlaybackState() == Player.STATE_BUFFERING || player.getPlaybackState() == Player.STATE_IDLE) recover(null);
            };
            record("Media ID: " + id);
            player.addListener(this);
        }
        private void record(String s) {
            String safe = redact(s);
            trace.append(safe).append('\n');
            Log.i(TAG, safe);
            events.update(safe);
        }
        public void start() { attempt(initialUrl(original)); }
        private void attempt(String url) {
            if (closed || terminal) return;
            if (url == null || !matches(id, url) || tried.size() >= 7 || !tried.add(url)) {
                finish();
                return;
            }
            record("Attempt " + tried.size() + ": " + url);
            handler.removeCallbacks(timeout);
            try {
                player.setMediaSource(mediaSource(url), Math.max(0, position));
                player.prepare();
                handler.postDelayed(timeout, 20000);
            } catch (RuntimeException e) {
                record("Source setup failed: " + e.getClass().getSimpleName());
                handler.post(() -> recover(null));
            }
        }
        @Override public void onPlaybackStateChanged(int state) {
            if (closed || terminal || refreshing) return;
            handler.removeCallbacks(timeout);
            if (state == Player.STATE_BUFFERING) handler.postDelayed(timeout, 20000);
            else if (state == Player.STATE_READY) record("Player ready");
        }
        @Override public void onRenderedFirstFrame() {
            handler.removeCallbacks(timeout);
            if (!closed && !terminal) record("First video frame rendered");
        }
        @Override public void onPlayerError(PlaybackException error) { recover(error); }
        private void recover(PlaybackException error) {
            if (closed || terminal || refreshing) return;
            handler.removeCallbacks(timeout);
            position = Math.max(position, player.getCurrentPosition());
            record(describe(error));
            if (!refreshed) {
                refreshed = true;
                String post = lookupPost(id);
                if (post != null) {
                    refreshing = true;
                    record("Refreshing public video metadata for post " + post);
                    Request request = new Request.Builder().url("https://www.reddit.com/comments/" + post + "/")
                            .header("Accept", "text/html").header("User-Agent", "ReSync/1.0 (Android; video metadata)").build();
                    call = REFRESH.newCall(request);
                    call.enqueue(new Callback() {
                        @Override public void onFailure(Call c, IOException e) {
                            handler.post(() -> refreshFinished("Metadata request failed: " + e.getClass().getSimpleName()));
                        }
                        @Override public void onResponse(Call c, Response response) {
                            String result;
                            try (Response r = response) {
                                if (!r.isSuccessful()) result = "Metadata HTTP " + r.code();
                                else {
                                    boolean found = parsePage(id, r.peekBody(2L * 1024 * 1024).string());
                                    result = found ? "Updated playback URLs from public post" : "Matching video metadata not present";
                                }
                            } catch (Exception e) { result = "Metadata parse: " + e.getClass().getSimpleName(); }
                            final String status = result;
                            handler.post(() -> refreshFinished(status));
                        }
                    });
                    return;
                }
                record("No post ID available for URL refresh");
            }
            next();
        }
        private void refreshFinished(String result) {
            if (closed || terminal) return;
            call = null;
            refreshing = false;
            record(result);
            next();
        }
        private void next() {
            if (tried.size() < 7) for (String url : alternatives(id)) {
                if (!tried.contains(url)) { attempt(url); return; }
            }
            finish();
        }
        private void finish() {
            if (closed || terminal) return;
            terminal = true;
            handler.removeCallbacks(timeout);
            player.setPlayWhenReady(false);
            player.stop();
            record("All available playback sources failed");
            events.failed(trace.toString());
        }
        public void close() {
            if (closed) return;
            closed = true;
            handler.removeCallbacksAndMessages(null);
            if (call != null) call.cancel();
            player.removeListener(this);
        }
    }
}
