package io.github.forsigh.waze.extension.audioapps.drive;

/**
 * When to ask promet.si for what: one request at a time, each content at its own pace, errors backing
 * off, a refusal (403, 429) stopping everything for half an hour. Times are any monotonic
 * milliseconds. Pure Java; one thread.
 */
final class PrometSchedule {
    static final int EVENTS = 0, WORKS = 1, CAMERAS = 2;
    static final String[] CONTENT = {"dogodki", "delo", "kamere"};
    private static final long MIN = 60_000L;
    private static final long[] EVERY = {3 * MIN, 15 * MIN, 24 * 60 * MIN};
    /** Older than this without news, the data is dropped. */
    private static final long[] STALE = {15 * MIN, 60 * MIN, 7 * 24 * 60 * MIN};
    static final long REFUSED_MS = 30 * MIN, MAX_BACKOFF_MS = 30 * MIN;

    private final long[] ok = {-1, -1, -1};
    private final long[] due = new long[3];
    private final int[] fails = new int[3];
    private long refusedUntil;
    private boolean busy;

    /** The content to fetch now (marked in flight), or -1. */
    int next(long now, boolean[] wanted) {
        if (busy || now < refusedUntil) return -1;
        for (int i = 0; i < EVERY.length; i++) {
            if (wanted[i] && now >= due[i]) {
                busy = true;
                return i;
            }
        }
        return -1;
    }

    void succeeded(int feed, long now) {
        busy = false;
        fails[feed] = 0;
        ok[feed] = now;
        due[feed] = now + EVERY[feed];
    }

    /** {@code code} is the HTTP status, 0 when there was none (network, unreadable answer). */
    void failed(int feed, long now, int code) {
        busy = false;
        if (code == 403 || code == 429) refusedUntil = now + REFUSED_MS;
        fails[feed] = Math.min(fails[feed] + 1, 16);
        due[feed] = now + Math.min(MAX_BACKOFF_MS, MIN << (fails[feed] - 1));
    }

    /** True while the last good answer may still be shown. */
    boolean fresh(int feed, long now) {
        return ok[feed] >= 0 && now - ok[feed] <= STALE[feed];
    }

    /** Minutes since the last good answer when it missed a turn, else 0. */
    int oldMinutes(int feed, long now) {
        return ok[feed] >= 0 && now - ok[feed] > 2 * EVERY[feed] ? (int) ((now - ok[feed]) / MIN) : 0;
    }
}
