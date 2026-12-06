package com.resync.app.util;

import java.util.ArrayDeque;
import java.util.Locale;

/** Small in-memory, opt-in copyable trace. Never record request headers, bodies or tokens. */
public final class FeedTrace {
    private static final ArrayDeque<String> EVENTS = new ArrayDeque<>();
    private static final long START = android.os.SystemClock.elapsedRealtime();
    private FeedTrace() {}
    public static String feed(String value) {
        return value != null && value.matches("[A-Za-z0-9_+]{1,100}") ? value : "(special feed)";
    }
    public static synchronized void add(String event) {
        while (EVENTS.size() >= 120) EVENTS.removeFirst();
        EVENTS.addLast(String.format(Locale.US, "%6.1fs %s", (android.os.SystemClock.elapsedRealtime()-START)/1000.0, event));
    }
    public static synchronized String snapshot() {
        StringBuilder text = new StringBuilder("ReSync feed trace\nAndroid: ")
                .append(android.os.Build.VERSION.RELEASE).append("\n");
        for (String event : EVENTS) text.append(event).append("\n");
        return text.append("No request headers, bodies or authentication tokens recorded.").toString();
    }
}
