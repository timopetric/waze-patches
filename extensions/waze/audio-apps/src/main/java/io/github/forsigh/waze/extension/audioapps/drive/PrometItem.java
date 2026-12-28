package io.github.forsigh.waze.extension.audioapps.drive;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One promet.si event, roadwork or camera that matters to a car. Pure Java. */
final class PrometItem {
    static final int CLOSURE = 0, ACCIDENT = 1, JAM = 2, BREAKDOWN = 3, OBSTACLE = 4, ROADWORK = 5, CAMERA = 6;
    /** A jam this long is worth leaving the motorway for. */
    static final int LONG_JAM_S = 300;

    int kind;
    double lat, lon;
    String id = "";
    /** Road number ("A1", "R3-634"); a camera's place name. */
    String road = "";
    /** promet.si's own words, Slovenian. */
    String text = "";
    boolean motorway;
    int delayS;
    /** Metres of queue from the item's place on, in the driving direction; 0 when there is none. */
    int queueM;
    /** Epoch milliseconds, 0 when promet.si gives none. */
    long from, to, expectedEnd;
    /** "v smeri Kopra" / "proti Hočam" as the text says it, or null. */
    String direction;
    /** Where that is {lat, lon}, or null when the name is not one we know. */
    double[] toward;
    /** The text says both directions: on a motorway too it is every driver's. */
    boolean bothWays;
    /** Camera picture, only ever on kamere.dars.si over HTTPS. */
    String image;
    /** Cameras that share a mast. */
    String group = "";

    private PrometItem() {
    }

    /** The item, or null when it is unreadable or nothing a car cares about (rest areas, lorry bans). */
    static PrometItem of(PrometDecoder.Feature f, String layer) {
        try {
            PrometItem item = new PrometItem();
            item.lat = f.lat;
            item.lon = f.lon;
            // Slovenia and a margin; NaN fails too
            if (!(f.lat > 45 && f.lat < 47.2 && f.lon > 13 && f.lon < 17)) return null;
            item.id = string(f, "Id");
            item.text = clean(string(f, "Description"), 600);
            if (item.id.isEmpty()) return null;
            if ("kamere".equals(layer)) return camera(item, f);
            String icon = string(f, "Icon").toLowerCase(Locale.ROOT);
            if (icon.startsWith("pocivalisce") || icon.startsWith("izlocanje")) return null;
            item.road = clean(string(f, "Cesta"), 80).replaceFirst("-E\\d+$", ""); // drivers know it as A1
            String category = string(f, "Kategorija");
            item.motorway = category.startsWith("A") || category.startsWith("H");
            item.delayS = (int) Math.max(0, Math.min(86_400, number(f, "DelaySeconds")));
            item.queueM = (int) Math.max(0, Math.min(100_000, number(f, "QueueLength")));
            item.from = time(string(f, "VeljavnostOd"));
            item.to = time(string(f, "VeljavnostDo"));
            item.expectedEnd = time(string(f, "PredvidenKonec"));
            String cause = (string(f, "VzrokShortName") + " " + string(f, "Title") + " " + icon).toLowerCase(Locale.ROOT);
            // an accident that closes the road is a closure first; its text has the reason
            if (flag(f, "IsRoadClosed")) item.kind = CLOSURE;
            else if (cause.contains("nesreč") || cause.contains("nesreca")) item.kind = ACCIDENT;
            else if (flag(f, "IsZastoj") || cause.contains("zastoj")) item.kind = JAM;
            else if (cause.contains("okvara")) item.kind = BREAKDOWN;
            else if ("delo".equals(layer) || flag(f, "IsDelo")) item.kind = ROADWORK;
            else item.kind = OBSTACLE;
            item.readDirection();
            return item;
        } catch (RuntimeException unreadable) { // a date that is none, a value of another type
            return null;
        }
    }

    private static PrometItem camera(PrometItem item, PrometDecoder.Feature f) {
        item.kind = CAMERA;
        item.road = clean(string(f, "Title"), 80);
        item.group = string(f, "GroupId");
        if (item.group.isEmpty()) item.group = item.id;
        item.image = imageUrl(string(f, "Image"));
        return item.image == null ? null : item;
    }

    /**
     * The picture's address with spaces and non-ASCII letters encoded (promet.si sends both raw, some
     * names already encoded), or null when it is not an HTTPS file on kamere.dars.si.
     */
    static String imageUrl(String raw) {
        String prefix = "https://kamere.dars.si/";
        if (raw == null || !raw.startsWith(prefix) || raw.length() > 500) return null;
        StringBuilder out = new StringBuilder(prefix);
        for (byte b : raw.substring(prefix.length()).getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            if (b > 0x20 && b < 0x7f && "\"<>\\^`{|}#".indexOf(b) < 0) out.append((char) b);
            else out.append(String.format(Locale.ROOT, "%%%02X", b & 0xff));
        }
        return out.toString();
    }

    /** True from the item's start to its end, as promet.si states them. */
    boolean valid(long now) {
        return (from == 0 || from <= now + 60_000) && (to == 0 || to > now);
    }

    /** Worth an early word. */
    boolean major() {
        return kind == CLOSURE || kind == ACCIDENT || kind == JAM && delayS >= LONG_JAM_S;
    }

    // Places promet.si's texts head for, as the start of their (declined) names.
    private static final String[][] PLACES = {
            {"maribor", "46.554", "15.646"}, {"ljubljan", "46.056", "14.506"}, {"kopr", "45.548", "13.730"},
            {"koper", "45.548", "13.730"}, {"celj", "46.231", "15.260"}, {"lendav", "46.562", "16.451"},
            {"pinc", "46.528", "16.548"}, {"murske sobot", "46.662", "16.166"}, {"murski sobot", "46.662", "16.166"},
            {"ptuj", "46.420", "15.870"},
            {"gruškovj", "46.311", "15.915"}, {"šentilj", "46.684", "15.649"}, {"hoč", "46.500", "15.645"},
            {"karavank", "46.435", "14.065"}, {"jesenic", "46.437", "14.060"}, {"kranj", "46.239", "14.356"},
            {"obrežj", "45.848", "15.687"}, {"novega mest", "45.804", "15.169"}, {"novemu mest", "45.804", "15.169"},
            {"vrtojb", "45.904", "13.628"}, {"nove goric", "45.956", "13.648"}, {"novi goric", "45.956", "13.648"},
            {"razdrteg", "45.760", "14.059"}, {"razdrtem", "45.760", "14.059"}, {"postojn", "45.776", "14.214"},
            {"sežan", "45.707", "13.873"}, {"vransk", "46.245", "14.952"}, {"domžal", "46.138", "14.594"},
    };
    private static final Pattern TOWARD = Pattern.compile("(?:^|\\s)(proti|v smeri)\\s+([^,.;()]+)");

    private void readDirection() {
        // the detour's own "v smeri" says nothing about where the event is
        int detour = text.indexOf("Obvoz");
        String event = detour < 0 ? text : text.substring(0, detour);
        bothWays = event.contains("obe smeri") || event.contains("obeh smereh");
        Matcher m = TOWARD.matcher(event);
        List<String[]> found = new ArrayList<>();
        while (m.find()) found.add(new String[] {m.group(1), m.group(2).trim()});
        if (found.isEmpty()) return;
        String[] best = found.get(0);
        for (String[] phrase : found) {
            if ("proti".equals(phrase[0])) best = phrase; // "iz smeri A proti B" heads for B
        }
        direction = best[0] + " " + best[1];
        toward = place(best[1]);
    }

    /** {lat, lon} of the place a (declined) name starts with, or null when it is not one we know. */
    static double[] place(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("dolenjsk")) return null; // Jesenice na Dolenjskem is not the Jesenice above
        for (String[] place : PLACES) {
            // at most a two-letter ending: "Kranja" is Kranj, "Kranjske Gore" is not
            if (lower.startsWith(place[0]) && lower.substring(place[0].length()).matches("\\p{L}{0,2}(\\P{L}.*)?")) {
                return new double[] {Double.parseDouble(place[1]), Double.parseDouble(place[2])};
            }
        }
        return null;
    }

    private static String clean(String s, int max) {
        if (s.length() > 2 * max) s = s.substring(0, 2 * max);
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    private static long time(String iso) {
        return iso.isEmpty() ? 0 : OffsetDateTime.parse(iso).toInstant().toEpochMilli();
    }

    private static String string(PrometDecoder.Feature f, String key) {
        Object v = f.props.get(key);
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static boolean flag(PrometDecoder.Feature f, String key) {
        return "true".equalsIgnoreCase(string(f, key));
    }

    private static long number(PrometDecoder.Feature f, String key) {
        String s = string(f, key);
        try {
            return s.isEmpty() ? 0 : (long) Double.parseDouble(s);
        } catch (NumberFormatException none) {
            return 0;
        }
    }
}
