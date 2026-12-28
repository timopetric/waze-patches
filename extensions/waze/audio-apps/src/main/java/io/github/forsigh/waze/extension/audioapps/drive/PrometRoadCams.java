package io.github.forsigh.waze.extension.audioapps.drive;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which of promet.si's road cameras look at the driver's own road, in driving order, and which of them
 * explains a jam, an accident or a closure ahead. Pure Java.
 */
final class PrometRoadCams {
    /** Lateral metres. A motorway camera's mast may stand well off the carriageway, the others must be on the road. */
    private static final double MOTORWAY_M = 60, ROAD_M = 30, NEAR_M = 120;
    /** Two cameras of one motorway this close, one before and one after: the route stays on it between them. */
    private static final double STRETCH_M = 25_000;

    private static final Pattern MOTORWAY = Pattern.compile("^\\s*([AH]\\d+)\\b");
    private static final Pattern ROAD = Pattern.compile("^\\s*([GR]\\d|[A-Z]{2})\\s*[-/,]\\s*(\\d{1,6})\\b");

    /** One view of a road camera on the route. */
    static final class Cam {
        final PrometItem item;
        /** "A1", "R2-430", "" when the text does not say. */
        final String road;
        /** Metres along the route, and beside it. */
        final double along, lateral;
        /** 0 a fixed view of the road; higher is less likely to show it. */
        final int doubt;
        /** promet.si says it looks back, towards where the driver comes from. */
        final boolean back;

        Cam(PrometItem item, String road, double along, double lateral, int doubt, boolean back) {
            this.back = back;
            this.item = item;
            this.road = road;
            this.along = along;
            this.lateral = lateral;
            this.doubt = doubt;
        }
    }

    private PrometRoadCams() {
    }

    /** The road's number without its European one: "A1-E61" and "A1/E57, …" are A1. Empty when there is none. */
    static String road(String text) {
        if (text == null) return "";
        Matcher m = MOTORWAY.matcher(text);
        if (m.find()) return m.group(1);
        m = ROAD.matcher(text);
        return m.find() ? m.group(1) + "-" + m.group(2) : "";
    }

    private static boolean motorway(String road) {
        return road.startsWith("A") || road.startsWith("H");
    }

    /**
     * A camera that turns may look elsewhere; one in a tunnel or at a rest area often shows no traffic.
     * A "portal" is a sign gantry over the open road, and as good as any.
     */
    static int doubt(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (t.contains(", predor") || t.contains("galerij") || t.contains("vkop")) return 3;
        if (t.contains("počivališč")) return 2;
        if (t.contains("pred predorom")) return 1;
        return t.contains("vrtljiv") || t.contains("vtrljiv") ? 1 : 0; // both spellings are theirs
    }

    /** "pogled proti Ljubljani" in the text, "smer_NM" in the picture's file name. */
    private static final Pattern VIEW = Pattern.compile("pogled\\s+proti\\s+([^,.;()]+)");
    private static final Pattern VIEW_FILE = Pattern.compile("(?i)smer(?:_|%20| )+([^._/%]+)[^/]*$");
    /** How their file names shorten the places. */
    private static final String[][] SHORT = {{"LJ", "ljubljana"}, {"MB", "maribor"}, {"KP", "koper"},
            {"CE", "celje"}, {"NM", "novo mest"}, {"NG", "nova goric"}, {"GO", "nova goric"}};
    /** Heads for places only camera texts name, then as {@link PrometItem#place} knows them. */
    private static final String[][] ALSO = {{"novemu mest", "novega mest"}, {"novo mest", "novega mest"},
            {"novi goric", "nove goric"}, {"nova goric", "nove goric"}, {"razdrt", "razdrteg"}};

    /** Where the view looks {lat, lon}, or null when promet.si does not say or names a place we do not know. */
    static double[] looksTo(PrometItem i) {
        Matcher m = VIEW.matcher(i.text);
        String name;
        if (m.find()) {
            name = m.group(1).trim();
        } else {
            m = VIEW_FILE.matcher(i.image == null ? "" : i.image);
            if (!m.find()) return null;
            name = m.group(1).replace("%C5%A0", "Š").replace("%C5%BD", "Ž").replace("%C4%8C", "Č");
        }
        for (String[] s : SHORT) if (name.equalsIgnoreCase(s[0])) name = s[1];
        String lower = name.toLowerCase(Locale.ROOT);
        for (String[] s : ALSO) if (lower.startsWith(s[0])) return PrometItem.place(s[1]);
        return PrometItem.place(lower);
    }

    /** This very view among a route's cameras, when it is still ahead, or null. */
    static Cam find(List<Cam> cams, String id, double along) {
        for (Cam c : cams) if (c.item.id.equals(id) && c.along > along + 200) return c;
        return null;
    }

    /**
     * The cameras of the route's own road, first to last. The route is only points, so a camera counts
     * when it is close and its road number does not speak against it: one of another road standing
     * between two of the same motorway is on a road the route merely crosses.
     */
    static List<Cam> onRoute(double[] lat, double[] lon, double[] cum, List<PrometItem> cameras) {
        List<Cam> close = new ArrayList<>(), beside = new ArrayList<>(), out = new ArrayList<>();
        if (lat.length < 2) return out;
        for (PrometItem i : cameras) {
            if (i.kind != PrometItem.CAMERA) continue;
            String road = road(i.text);
            boolean motorway = motorway(road);
            for (double along : PrometRoute.alongs(lat, lon, cum, i.lat, i.lon, motorway ? NEAR_M : ROAD_M)) {
                boolean back = PrometRoute.direction(lat, lon, cum, along, looksTo(i)) == PrometRoute.OPPOSITE;
                Cam c = new Cam(i, road, along, lateral(lat, lon, cum, along, i), doubt(i.text), back);
                (c.lateral <= (motorway ? MOTORWAY_M : ROAD_M) ? close : beside).add(c);
            }
        }
        Collections.sort(close, ALONG);
        for (Cam c : close) {
            String around = motorwayAround(close, c.along);
            if (around.isEmpty() || motorway(c.road) || c.road.equals(around)) out.add(c);
        }
        for (Cam c : beside) {
            if (c.road.equals(motorwayAround(close, c.along))) out.add(c);
        }
        Collections.sort(out, ALONG);
        return out;
    }

    private static final Comparator<Cam> ALONG = new Comparator<Cam>() {
        @Override
        public int compare(Cam a, Cam b) {
            return Double.compare(a.along, b.along);
        }
    };

    /** The motorway whose cameras stand both before and after this place, or empty. */
    private static String motorwayAround(List<Cam> sorted, double along) {
        String before = "", after = "";
        for (Cam c : sorted) {
            if (!motorway(c.road) || Math.abs(c.along - along) > STRETCH_M || c.along == along) continue;
            if (c.along < along) {
                before = c.road;
            } else {
                after = c.road;
                break;
            }
        }
        return before.equals(after) ? before : "";
    }

    private static double lateral(double[] lat, double[] lon, double[] cum, double along, PrometItem p) {
        int i = java.util.Arrays.binarySearch(cum, along);
        if (i < 0) i = Math.max(0, Math.min(cum.length - 2, -i - 2));
        if (i > cum.length - 2) i = cum.length - 2;
        double len = cum[i + 1] - cum[i];
        double t = len <= 0 ? 0 : (along - cum[i]) / len;
        return PrometRoute.metres(lat[i] + t * (lat[i + 1] - lat[i]), lon[i] + t * (lon[i + 1] - lon[i]), p.lat, p.lon);
    }

    /**
     * The cameras worth trying for a trouble, best first: in the queue near its end, then up to a
     * kilometre before it, then just past it. Without a queue, from a kilometre before the place to
     * 300 m past it. A camera that turns, or stands in a tunnel, has to be that much closer to win, and
     * so does one that looks back: on the same mast the forward view wins.
     */
    static List<Cam> forTrouble(final PrometTrouble t, List<Cam> cams) {
        List<Cam> out = new ArrayList<>();
        for (Cam c : cams) {
            if (score(t, c) < Double.MAX_VALUE) out.add(c);
        }
        Collections.sort(out, new Comparator<Cam>() {
            @Override
            public int compare(Cam a, Cam b) {
                return Double.compare(score(t, a), score(t, b));
            }
        });
        return out;
    }

    private static double score(PrometTrouble t, Cam c) {
        if (!t.road.isEmpty() && !c.road.isEmpty() && !t.road.equals(c.road)) return Double.MAX_VALUE;
        double past = c.along - t.along;
        double doubt = c.doubt * 600.0 + (c.back ? 700 : 0);
        if (t.lengthM < 200) return past < -1000 || past > 300 ? Double.MAX_VALUE : Math.abs(past) + doubt;
        if (past < -1000 || past > t.lengthM + 500) return Double.MAX_VALUE;
        if (past < 0) return 10_000 - past + doubt;
        if (past > t.lengthM) return 20_000 + past - t.lengthM + doubt;
        return Math.abs(past - Math.min(500, t.lengthM / 2)) + doubt;
    }
}
