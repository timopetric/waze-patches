package io.github.forsigh.waze.extension.audioapps.drive;

import java.util.Arrays;

/**
 * Where an event lies on the route Waze guides along, and whether it is on the driver's way or on the
 * opposite one. The route is its points and the metres along it at each. A crossing road cannot be told
 * from the route's own at the very point where they meet; the narrow limits keep that rare. Pure Java.
 */
final class PrometRoute {
    /**
     * Lateral metres. promet.si's points lie within 4 m of their road, on a motorway of their own
     * carriageway; the rest is for how Waze draws it. Side streets and rest areas are farther.
     */
    static final double MOTORWAY_M = 15, ROAD_M = 10;
    /** A motorway point farther left of the route than this is on the other carriageway (10 to 15 m away). */
    static final double OTHER_SIDE_M = 6;
    static final int UNKNOWN = 0, SAME = 1, OPPOSITE = -1;

    private PrometRoute() {
    }

    /**
     * Every place the route passes within {@code maxM} of the point, two numbers each: the metres along
     * the route, and how far to its left the point lies (negative: to its right).
     */
    static double[] passes(double[] lat, double[] lon, double[] cum, double pLat, double pLon, double maxM) {
        double k = Math.cos(Math.toRadians(pLat)) * 111_320.0, m = 110_574.0;
        double[] out = new double[4];
        int n = 0;
        double best = Double.MAX_VALUE, bestAlong = 0, bestLeft = 0;
        for (int i = 0; i + 1 < lat.length; i++) {
            double ax = (lon[i] - pLon) * k, ay = (lat[i] - pLat) * m;
            double dx = (lon[i + 1] - lon[i]) * k, dy = (lat[i + 1] - lat[i]) * m;
            double len2 = dx * dx + dy * dy;
            double t = len2 < 1e-4 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
            double px = ax + t * dx, py = ay + t * dy;
            double d2 = px * px + py * py;
            if (d2 <= maxM * maxM) {
                if (d2 < best) {
                    best = d2;
                    bestAlong = cum[i] + t * (cum[i + 1] - cum[i]);
                    bestLeft = dy * px > dx * py ? Math.sqrt(d2) : -Math.sqrt(d2);
                }
            } else if (best != Double.MAX_VALUE) { // the route left the point: one pass done
                if (n == out.length) out = Arrays.copyOf(out, n * 2);
                out[n++] = bestAlong;
                out[n++] = bestLeft;
                best = Double.MAX_VALUE;
            }
        }
        if (best != Double.MAX_VALUE) {
            if (n == out.length) out = Arrays.copyOf(out, n + 2);
            out[n++] = bestAlong;
            out[n++] = bestLeft;
        }
        return Arrays.copyOf(out, n);
    }

    /** The metres along the route of every pass, without the sides: for what stands beside either carriageway. */
    static double[] alongs(double[] lat, double[] lon, double[] cum, double pLat, double pLon, double maxM) {
        double[] passes = passes(lat, lon, cum, pLat, pLon, maxM);
        double[] out = new double[passes.length / 2];
        for (int i = 0; i < out.length; i++) out[i] = passes[2 * i];
        return out;
    }

    /** Metres from the car to the next of {@code alongs}, or -1 when the place is behind (or not on the route). */
    static double ahead(double[] alongs, double carAlong) {
        for (double a : alongs) {
            if (a > carAlong + 30) return a - carAlong;
        }
        return -1;
    }

    /** The index in {@code passes} of the next one, or -1 when the event is behind (or not on the route). */
    static int next(double[] passes, double carAlong) {
        for (int i = 0; i < passes.length; i += 2) {
            if (passes[i] > carAlong + 30) return i;
        }
        return -1;
    }

    /**
     * True when a motorway event is on the other carriageway: by the place its text heads for where that
     * is clear, else by the side of the route it lies on.
     */
    static boolean otherSide(int direction, double leftM) {
        return direction == OPPOSITE || direction == UNKNOWN && leftM > OTHER_SIDE_M;
    }

    /**
     * Whether the route around the event heads for the place the event's text heads for. Only a clear
     * answer counts: the place must be far (8 km), and the route must close in on it (or draw away)
     * at more than half its own length. promet.si's own stationing direction does not tell this.
     */
    static int direction(double[] lat, double[] lon, double[] cum, double along, double[] toward) {
        if (toward == null || lat.length < 2) return UNKNOWN;
        double[] before = at(lat, lon, cum, along - 8000);
        double[] after = at(lat, lon, cum, along + 3000);
        double span = after[2] - before[2];
        double[] here = at(lat, lon, cum, along);
        if (span < 2000 || metres(here[0], here[1], toward[0], toward[1]) < 8000) return UNKNOWN;
        double closer = metres(before[0], before[1], toward[0], toward[1])
                - metres(after[0], after[1], toward[0], toward[1]);
        return closer > span / 2 ? SAME : closer < -span / 2 ? OPPOSITE : UNKNOWN;
    }

    /** {lat, lon, along} at that many metres, clamped to the route. */
    private static double[] at(double[] lat, double[] lon, double[] cum, double along) {
        int i = Arrays.binarySearch(cum, Math.max(0, Math.min(cum[cum.length - 1], along)));
        if (i < 0) i = Math.min(cum.length - 1, -i - 1);
        return new double[] {lat[i], lon[i], cum[i]};
    }

    /** {lat, lon} at that many metres, between the route's points; clamped to the route. */
    static double[] point(double[] lat, double[] lon, double[] cum, double along) {
        int i = Arrays.binarySearch(cum, along);
        if (i < 0) i = -i - 2;
        i = Math.max(0, Math.min(cum.length - 2, i));
        double len = cum[i + 1] - cum[i];
        double t = len <= 0 ? 0 : Math.max(0, Math.min(1, (along - cum[i]) / len));
        return new double[] {lat[i] + t * (lat[i + 1] - lat[i]), lon[i] + t * (lon[i + 1] - lon[i])};
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double x = (lon2 - lon1) * 111_320.0 * Math.cos(Math.toRadians((lat1 + lat2) / 2));
        double y = (lat2 - lat1) * 110_574.0;
        return Math.sqrt(x * x + y * y);
    }
}
