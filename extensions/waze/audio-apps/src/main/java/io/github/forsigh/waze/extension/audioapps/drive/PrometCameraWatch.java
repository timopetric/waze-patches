package io.github.forsigh.waze.extension.audioapps.drive;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides which camera picture is worth showing now, and never twice for the same trouble. It knows
 * the route, the car's place on it, the troubles ahead and the cameras; it fetches and draws nothing.
 * One picture is asked for at a time: {@link #next} names it, the caller answers with {@link #shown},
 * {@link #rejected} or {@link #postponed}. Pure Java.
 */
final class PrometCameraWatch {
    /** The driver's choice. NEXT includes what JAMS shows. */
    static final int OFF = 0, JAMS = 1, NEXT = 2;
    /** Why a picture is shown. */
    static final int AHEAD = 0, AVOIDED = 1, UPCOMING = 2;

    static final long WINDOW_S = 20 * 60, OFFER_WINDOW_S = 45 * 60;
    /** Too close to do anything about it; the last exit before it is not known. */
    static final long LATE_S = 90;
    static final double LATE_M = 2000;
    /** After Waze offered other routes, a trouble further on is the reason and may show too. */
    static final long OFFER_MS = 60_000;
    /** A picture for a trouble the new route leaves out is only news for a moment. */
    private static final long AVOIDED_MS = 40_000;
    /** Waze reshapes its route a few times while it settles. */
    private static final long SETTLE_MS = 3_000;
    private static final long RETRY_MS = 3 * 60_000;
    private static final int MAX_ROUNDS = 2;
    /** Views tried for one trouble in one round. */
    private static final int MAX_VIEWS = 3;
    /** A view that failed is worth another look by the time its trouble is tried again. */
    private static final long BAD_VIEW_MS = RETRY_MS - 10_000;
    private static final double SAME_PLACE_M = 1500;
    /** The next camera's picture is fetched when it is this near, and renewed only when a newer one can exist. */
    static final double UPCOMING_M = 10_000;
    static final long RENEW_MS = 120_000;
    /** A card up, or a car alert, for this long has been read; one cut short before that has not. */
    static final long READ_MS = 4_000;
    /** A trouble's picture cut short this often is left to promet.si's own words. */
    private static final int MAX_CUTS = 2;
    /** Spacing of the points along a trouble's stretch. */
    private static final double STRETCH_STEP_M = 150;

    /** The trip as it is now. */
    static final class Trip {
        long now;
        int mode;
        /** Changes with every route Waze sends. */
        Object route;
        double[] lat, lon, cum;
        double along;
        List<PrometTrouble> troubles = new ArrayList<>();
        List<PrometRoadCams.Cam> cams = new ArrayList<>();
        /** When Waze last offered other routes during this drive, or a negative number. */
        long offeredAt = -1;
        /** Only words can be shown (a car screen without room for a picture): no camera is needed. */
        boolean words;
    }

    /** One picture to fetch and show. */
    static final class Shot {
        final int why;
        /** Null for {@link #UPCOMING}. */
        final PrometTrouble trouble;
        /** Null when only words are wanted. */
        final PrometRoadCams.Cam cam;

        Shot(int why, PrometTrouble trouble, PrometRoadCams.Cam cam) {
            this.why = why;
            this.trouble = trouble;
            this.cam = cam;
        }

        /** Metres from the trouble's near end to the camera: negative before it. */
        double fromTrouble() {
            return trouble == null || cam == null ? 0 : cam.along - trouble.along;
        }
    }

    /** What was known of a trouble on the route that was left. */
    private static final class Left {
        final PrometTrouble trouble;
        final List<PrometRoadCams.Cam> cams;

        Left(PrometTrouble trouble, List<PrometRoadCams.Cam> cams) {
            this.trouble = trouble;
            this.cams = cams;
        }
    }

    private final List<PrometTrouble> done = new ArrayList<>();
    private final Map<String, long[]> failed = new HashMap<>();
    private final Map<String, Long> badViews = new HashMap<>();
    private final Map<String, Integer> cuts = new HashMap<>();
    /** The mast whose next-camera card the driver closed. */
    private String dismissed = "";
    private Object route;
    private long routeAt;
    /** Where the route on the screen, and the one before it, lead. */
    private double[] end, endBefore;
    private List<Left> before = new ArrayList<>();
    private List<Left> ahead = new ArrayList<>();
    private double pace = 20;
    private String upcoming = "";
    private long upcomingAt;

    /** Navigation is over: the next drive starts afresh. */
    void reset() {
        done.clear();
        failed.clear();
        badViews.clear();
        cuts.clear();
        dismissed = "";
        route = null;
        before = new ArrayList<>();
        ahead = new ArrayList<>();
        pace = 20;
        upcoming = "";
    }

    /** Once a second: the pace the time ahead is worked out with. Standing in a queue says nothing about the road. */
    void speed(float ms) {
        if (ms > 5) pace += (Math.max(8, Math.min(36, ms)) - pace) / 120;
    }

    double secondsTo(double metres) {
        return metres / pace;
    }

    /** The picture wanted now, or null. */
    Shot next(Trip d) {
        if (d.mode == OFF || d.lat == null || d.lat.length < 2) return null;
        if (d.route != route) {
            // the same trouble may outlive several quick reshapes: keep what the last settled route had
            if (route != null && d.now - routeAt >= SETTLE_MS) {
                before = ahead;
                endBefore = end;
            }
            route = d.route;
            end = new double[] {d.lat[d.lat.length - 1], d.lon[d.lon.length - 1]};
            routeAt = d.now;
        }
        if (d.now - routeAt < SETTLE_MS) return null;
        remember(d);
        Shot s = avoided(d);
        if (s == null) s = ahead(d);
        if (s == null && d.mode == NEXT) s = upcoming(d);
        return s;
    }

    private void remember(Trip d) {
        ahead = new ArrayList<>();
        for (PrometTrouble t : d.troubles) {
            if (t.matters() && t.along > d.along && secondsTo(t.along - d.along) <= OFFER_WINDOW_S) {
                if (t.path == null) t.path = stretch(d, t);
                ahead.add(new Left(t, PrometRoadCams.forTrouble(t, d.cams)));
            }
        }
    }

    private Shot avoided(Trip d) {
        if (before.isEmpty()) return null;
        // another destination avoids nothing
        if (d.now - routeAt > AVOIDED_MS || PrometRoute.metres(end[0], end[1], endBefore[0], endBefore[1]) > 1000) {
            before = new ArrayList<>();
            return null;
        }
        for (Left l : before) {
            if (stillAhead(d, l.trouble)) continue;
            Shot s = shot(d, AVOIDED, l.trouble, l.cams);
            if (s != null) return s;
        }
        return null;
    }

    private static double[][] stretch(Trip d, PrometTrouble t) {
        int n = (int) Math.ceil(t.lengthM / STRETCH_STEP_M);
        double[][] out = new double[n + 1][];
        out[0] = new double[] {t.lat, t.lon};
        for (int i = 1; i <= n; i++) out[i] = PrometRoute.point(d.lat, d.lon, d.cum, t.along + t.lengthM * i / n);
        return out;
    }

    /**
     * Whether the new route still leads through any of it: a detour may rejoin in the middle of a queue.
     * A jam of unknown length cannot be called avoided.
     */
    private static boolean stillAhead(Trip d, PrometTrouble t) {
        if (t.kind == PrometItem.JAM && t.lengthM < 200) return true;
        for (double[] p : t.path) {
            if (PrometRoute.ahead(PrometRoute.alongs(d.lat, d.lon, d.cum, p[0], p[1], 100), d.along) >= 0) return true;
        }
        for (PrometTrouble now : d.troubles) {
            if (now.id.equals(t.id) || PrometRoute.metres(now.lat, now.lon, t.lat, t.lon) < SAME_PLACE_M) return true;
        }
        return false;
    }

    private Shot ahead(Trip d) {
        long window = d.offeredAt >= 0 && d.now - d.offeredAt < OFFER_MS ? OFFER_WINDOW_S : WINDOW_S;
        for (Left l : ahead) {
            double metres = l.trouble.along - d.along, seconds = secondsTo(metres);
            if (seconds < LATE_S || metres < LATE_M || seconds > window) continue;
            Shot s = shot(d, AHEAD, l.trouble, l.cams);
            if (s != null) return s;
        }
        return null;
    }

    private Shot shot(Trip d, int why, PrometTrouble t, List<PrometRoadCams.Cam> cams) {
        if (known(t)) return null;
        long[] f = failed.get(t.id);
        if (f != null && (f[0] >= MAX_ROUNDS || d.now < f[1])) return null;
        if (d.words) return new Shot(why, t, null);
        int views = 0;
        for (PrometRoadCams.Cam c : cams) {
            if (++views > MAX_VIEWS) break;
            if (!bad(c, d.now)) return new Shot(why, t, c);
        }
        if (!cams.isEmpty()) failed(t, d.now);
        return null;
    }

    private Shot upcoming(Trip d) {
        for (PrometRoadCams.Cam c : d.cams) {
            double metres = c.along - d.along;
            if (metres < 300 || c.doubt >= 3 || bad(c, d.now)) continue;
            if (metres > UPCOMING_M) return null;
            // closed by the driver: nothing until that mast is passed
            if (c.item.group.equals(dismissed)) return null;
            if (c.back) c = forward(d, c);
            boolean same = c.item.group.equals(upcoming);
            if (same && d.now - upcomingAt < RENEW_MS) return null;
            return new Shot(UPCOMING, null, c);
        }
        return null;
    }

    /** A view on the same mast that looks the driver's way, else the one given. */
    private PrometRoadCams.Cam forward(Trip d, PrometRoadCams.Cam back) {
        for (PrometRoadCams.Cam c : d.cams) {
            if (!c.back && c.item.group.equals(back.item.group) && c.along - d.along >= 300 && c.doubt < 3
                    && !bad(c, d.now)) {
                return c;
            }
        }
        return back;
    }

    /** Told already: the same report, or one whose stretch overlaps or touches a told one (a jam that grew). */
    private boolean known(PrometTrouble t) {
        for (PrometTrouble x : done) {
            if (x.id.equals(t.id)) return true;
            for (double[] a : x.path) {
                for (double[] b : t.path) {
                    if (PrometRoute.metres(a[0], a[1], b[0], b[1]) < SAME_PLACE_M) return true;
                }
            }
        }
        return false;
    }

    private boolean bad(PrometRoadCams.Cam c, long now) {
        Long until = badViews.get(c.item.id);
        return until != null && now < until;
    }

    private void failed(PrometTrouble t, long now) {
        long[] f = failed.get(t.id);
        failed.put(t.id, new long[] {f == null ? 1 : f[0] + 1, now + RETRY_MS});
    }

    /** The picture is on the screen: this trouble is done. */
    void shown(Shot s, long now) {
        if (s.trouble != null) {
            done.add(s.trouble);
        } else {
            upcoming = s.cam.item.group;
            upcomingAt = now;
        }
    }

    /** No picture, an old one, or one that shows nothing: the next view is tried. */
    void rejected(Shot s, long now) {
        badViews.put(s.cam.item.id, now + BAD_VIEW_MS);
    }

    /**
     * The trouble's card or alert went before it could be read. True when it may come again; false when
     * it has been cut short too often and is not offered any more.
     */
    boolean cut(Shot s) {
        Integer before = cuts.get(s.trouble.id);
        int n = before == null ? 1 : before + 1;
        cuts.put(s.trouble.id, n);
        if (n < MAX_CUTS) return true;
        done.add(s.trouble);
        return false;
    }

    /** The driver closed the next camera's card: that mast stays quiet. */
    void dismissed(PrometRoadCams.Cam c) {
        dismissed = c.item.group;
    }

    /** The next camera's card went away for something else: it may come back at once. */
    void postponed() {
        upcoming = "";
    }

    /** Whether the picture still means what it says when it finally arrives. */
    boolean valid(Shot s, Trip d) {
        if (s.why == UPCOMING) return d.mode == NEXT && s.cam.along - d.along > 200 && d.cams.contains(s.cam);
        if (s.why == AVOIDED) return d.now - routeAt <= AVOIDED_MS && !stillAhead(d, s.trouble);
        for (PrometTrouble t : d.troubles) {
            if (t.id.equals(s.trouble.id)) return t.along - d.along >= LATE_M / 2;
        }
        return false;
    }
}
