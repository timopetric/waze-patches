package io.github.forsigh.waze.extension.audioapps.drive;

import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/** Tells a picture worth showing from an old one, the source's "no picture" picture and a black one. Pure Java. */
final class PrometPicture {
    /** An older picture says nothing about the road now. */
    static final long MAX_AGE_MS = 5 * 60_000;
    /** The picture the server sends for a camera that does not work. */
    private static final int NONE_BYTES = 60_328;
    private static final String NONE_MD5 = "4a5d93a74747c436c29bb6a93ed661b9";
    /** A live camera never sends the same picture for this long, not even at night. */
    private static final long FROZEN_MS = 150_000;

    /** What a camera last sent, and when that was first seen. */
    private final Map<String, long[]> seen = new HashMap<>();

    /** Requests without any HTTP answer in a row before they are spaced out. */
    private static final int SILENT = 3;
    private long blockedUntil;
    private int silent;

    /** Whether a picture may be asked for now. */
    synchronized boolean allowed(long now) {
        return now >= blockedUntil;
    }

    /**
     * What a picture request came back with (0: no HTTP answer). A refusal stops all pictures as long as
     * it stops promet.si's data; a silent server is asked less and less often.
     */
    synchronized void answered(int code, long now) {
        if (code == 0) {
            if (++silent >= SILENT) {
                blockedUntil = now + Math.min(PrometSchedule.REFUSED_MS, 60_000L << Math.min(silent - SILENT, 5));
            }
            return;
        }
        silent = 0;
        if (code == 403 || code == 429) blockedUntil = now + PrometSchedule.REFUSED_MS;
    }

    /**
     * Milliseconds since the picture was taken, from the server's own two clocks, or -1 when it does not
     * say. Many cameras are stamped with the moment of the request: that is 0 and proves nothing, which
     * is what {@link #frozen} is for.
     */
    static long age(long date, long lastModified) {
        return date <= 0 || lastModified <= 0 ? -1 : Math.max(0, date - lastModified);
    }

    static boolean old(long ageMs) {
        return ageMs > MAX_AGE_MS;
    }

    static boolean isNone(byte[] body) {
        if (body.length != NONE_BYTES) return false;
        try {
            StringBuilder hex = new StringBuilder();
            for (byte b : MessageDigest.getInstance("MD5").digest(body)) {
                hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return NONE_MD5.contentEquals(hex);
        } catch (java.security.NoSuchAlgorithmException never) {
            return false;
        }
    }

    /** True for a picture without anything in it (a camera in the dark, a lost signal). ARGB pixels, header strip left out. */
    static boolean blank(int[] argb, int width, int height) {
        int from = height / 10 * width, n = argb.length - from;
        if (n <= 0) return true;
        double sum = 0, squares = 0;
        for (int i = from; i < argb.length; i++) {
            double v = luma(argb[i]);
            sum += v;
            squares += v * v;
        }
        double mean = sum / n;
        return Math.sqrt(Math.max(0, squares / n - mean * mean)) < 4;
    }

    private static double luma(int c) {
        return 0.299 * (c >> 16 & 255) + 0.587 * (c >> 8 & 255) + 0.114 * (c & 255);
    }

    /** True when this camera has been sending the very same picture for too long. The header strip has a clock of its own. */
    boolean frozen(String camera, int[] argb, int width, int height, long now) {
        long print = 1125899906842597L;
        for (int i = height / 10 * width; i < argb.length; i++) print = print * 31 + argb[i];
        long[] last = seen.get(camera);
        if (last == null || last[0] != print) {
            seen.put(camera, new long[] {print, now});
            return false;
        }
        return now - last[1] >= FROZEN_MS;
    }
}
