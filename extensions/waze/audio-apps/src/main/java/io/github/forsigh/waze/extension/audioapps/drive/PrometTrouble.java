package io.github.forsigh.waze.extension.audioapps.drive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Something ahead on the route a picture may explain: a jam (Waze's or promet.si's), an accident or a
 * closure. Placed along one route; a new route places it again. Pure Java.
 */
final class PrometTrouble {
    /** Shorter waits are not worth a picture. */
    static final int MIN_DELAY_S = 180;
    /** Two reports this close along the route are one trouble. */
    private static final double SAME_M = 2000;

    /** {@link PrometItem#CLOSURE}, {@link PrometItem#ACCIDENT} or {@link PrometItem#JAM}. */
    final int kind;
    final String id;
    /** "A1", or "" when the source does not say. */
    final String road;
    final boolean motorway;
    /** Its near end: where the driver meets it. */
    final double lat, lon;
    /** The same, in metres along the route. */
    final double along;
    /** Metres of queue from there on, 0 when unknown or none. */
    final double lengthM;
    final int delayS;
    /** Points along its whole stretch, {lat, lon}: set by {@link PrometCameraWatch} from the route it is on. */
    double[][] path;

    PrometTrouble(int kind, String id, String road, boolean motorway, double lat, double lon, double along,
                  double lengthM, int delayS) {
        this.kind = kind;
        this.id = id;
        this.road = road;
        this.motorway = motorway;
        this.lat = lat;
        this.lon = lon;
        this.along = along;
        this.lengthM = lengthM;
        this.delayS = delayS;
    }

    /** Worth a picture: closures and accidents always, a jam from three minutes, or from its length when no delay is given. */
    boolean matters() {
        if (kind != PrometItem.JAM) return true;
        return delayS > 0 ? delayS >= MIN_DELAY_S : lengthM >= (motorway ? 1500 : 800);
    }

    /** One of Waze's jams on a route it offered: {lat, lon} of both ends (one place twice when it gives no ends). */
    static final class WazeJam {
        final String id;
        final double[] start, end;
        final int lengthM, delayS;
        /** Elapsed milliseconds when Waze said so. */
        final long at;
        /** Way of travel (compass degrees) on the first route it was found on, NaN until then. */
        double heading = Double.NaN;

        WazeJam(String id, double[] start, double[] end, int lengthM, int delayS, long at) {
            this.id = id;
            this.start = start;
            this.end = end;
            this.lengthM = lengthM;
            this.delayS = delayS;
            this.at = at;
        }
    }

    /**
     * What lies ahead of {@code carAlong} on this route, nearest first. On a motorway a promet.si event
     * that names a direction must be the driver's: where the text's place tells nothing, only when a jam
     * of Waze's lies there too. A jam that names none but its stretch ("Maribor - Ljubljana") is taken to
     * head for the second place. On other roads the direction is not checked. A Waze jam belongs to this
     * route when both its ends do and the route passes it the way it did when it was first found.
     */
    static List<PrometTrouble> ahead(double[] lat, double[] lon, double[] cum, double carAlong,
                                     List<PrometItem> events, List<WazeJam> jams) {
        List<PrometTrouble> waze = new ArrayList<>(), out = new ArrayList<>();
        for (int n = jams.size() - 1; n >= 0; n--) { // the newest word on a jam counts
            PrometTrouble t = of(lat, lon, cum, carAlong, jams.get(n));
            if (t != null) waze.add(t);
        }
        for (PrometItem i : events) {
            if (i.kind != PrometItem.CLOSURE && i.kind != PrometItem.ACCIDENT && i.kind != PrometItem.JAM) continue;
            double[] passes = PrometRoute.passes(lat, lon, cum, i.lat, i.lon,
                    i.motorway ? PrometRoute.MOTORWAY_M : PrometRoute.ROAD_M);
            int pass = PrometRoute.next(passes, carAlong);
            if (pass < 0) continue;
            double along = passes[pass];
            PrometTrouble same = near(waze, along, i.queueM);
            if (i.motorway) {
                double[] toward = i.toward;
                if (toward == null && i.direction == null && i.kind == PrometItem.JAM) toward = headsFor(i.text);
                int way = PrometRoute.direction(lat, lon, cum, along, toward);
                boolean unsure = way == PrometRoute.UNKNOWN && i.direction != null && same == null;
                // the other carriageway, as the pill decides it
                if (unsure || !i.bothWays && PrometRoute.otherSide(way, passes[pass + 1])) continue;
            }
            // Waze measures its own route now; promet.si says what it is
            double start = i.kind == PrometItem.JAM && same != null ? same.along : along;
            double length = same == null ? i.queueM : Math.max(i.queueM, same.lengthM);
            int delay = same == null || same.delayS == 0 ? i.delayS : same.delayS;
            out.add(new PrometTrouble(i.kind, i.id, PrometRoadCams.road(i.road), i.motorway,
                    start == along ? i.lat : same.lat, start == along ? i.lon : same.lon, start, length, delay));
            if (same != null) waze.remove(same);
        }
        for (PrometTrouble t : waze) {
            if (near(out, t.along, t.lengthM) == null) out.add(t);
        }
        Collections.sort(out, new Comparator<PrometTrouble>() {
            @Override
            public int compare(PrometTrouble a, PrometTrouble b) {
                return Double.compare(a.along, b.along);
            }
        });
        return out;
    }

    private static final Pattern STRETCH = Pattern.compile("^\\s*[AH]\\d+[^,]*,\\s*[^,]+?\\s+-\\s+([^,]+)");

    /** Where a motorway text's stretch "X - Y" leads, or null. */
    private static double[] headsFor(String text) {
        Matcher m = STRETCH.matcher(text);
        return m.find() ? PrometItem.place(m.group(1).trim()) : null;
    }

    private static PrometTrouble of(double[] lat, double[] lon, double[] cum, double carAlong, WazeJam j) {
        double from = PrometRoute.ahead(PrometRoute.alongs(lat, lon, cum, j.start[0], j.start[1], 40), carAlong);
        double to = PrometRoute.ahead(PrometRoute.alongs(lat, lon, cum, j.end[0], j.end[1], 40), carAlong);
        if (from < 0 || to < 0) return null; // not on this route, passed, or being driven through
        double length = Math.abs(to - from);
        if (length > 1.5 * j.lengthM + 500) return null; // the route only touches it at two places
        double[] tail = to < from ? j.end : j.start;
        double near = carAlong + Math.min(from, to);
        double[] a = PrometRoute.point(lat, lon, cum, near);
        double[] b = PrometRoute.point(lat, lon, cum, near + Math.max(300, length));
        double way = Math.toDegrees(Math.atan2((b[1] - a[1]) * Math.cos(Math.toRadians(a[0])), b[0] - a[0]));
        if (Double.isNaN(j.heading)) j.heading = way;
        else if (Math.abs(Math.IEEEremainder(way - j.heading, 360)) > 100) return null; // the way back
        return new PrometTrouble(PrometItem.JAM, j.id, "", false, tail[0], tail[1], near,
                Math.max(j.lengthM, length), j.delayS);
    }

    private static PrometTrouble near(List<PrometTrouble> list, double along, double lengthM) {
        for (PrometTrouble t : list) {
            if (along < t.along + t.lengthM + SAME_M && along + lengthM > t.along - SAME_M) return t;
        }
        return null;
    }
}
