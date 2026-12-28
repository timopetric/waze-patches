package io.github.forsigh.waze.extension.audioapps.drive;

import io.github.forsigh.waze.extension.audioapps.radars.RadarApi;
import io.github.forsigh.waze.extension.audioapps.settings.Tr;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** The few words around a camera picture. A picture taken before a jam says so, or a clear road would read as "no jam". */
final class PrometCameraWords {
    private PrometCameraWords() {
    }

    /** "Čez 6 km zastoj, +12 min": the distance first, so it cannot be read as the jam's length. */
    static String ahead(PrometTrouble t, double metres) {
        String in = far(metres);
        int min = t.delayS / 60;
        if (t.kind == PrometItem.CLOSURE) return Tr.f("In %1$s: road closed", in);
        if (t.kind == PrometItem.ACCIDENT) {
            return min > 0 ? Tr.f("In %1$s: accident, +%2$d min", in, min) : Tr.f("In %1$s: accident", in);
        }
        return min > 0 ? Tr.f("In %1$s: jam, +%2$d min", in, min) : Tr.f("In %1$s: jam", in);
    }

    static String avoided(PrometTrouble t) {
        if (t.kind == PrometItem.CLOSURE) return Tr.t("The new route avoids a closed road");
        if (t.kind == PrometItem.ACCIDENT) return Tr.t("The new route avoids an accident");
        return t.delayS >= 60 ? Tr.f("The new route avoids a %1$d-minute jam", t.delayS / 60)
                : Tr.t("The new route avoids a jam");
    }

    /** "Vransko, 800 m pred zastojem". */
    static String place(PrometCameraWatch.Shot s) {
        return name(s.cam) + ", " + where(s);
    }

    /** "800 m pred zastojem", "v koloni". */
    static String where(PrometCameraWatch.Shot s) {
        String at = beside(s);
        return s.cam.back ? at + ", " + Tr.t("looking back") : at;
    }

    private static String beside(PrometCameraWatch.Shot s) {
        double past = s.fromTrouble(), queue = s.trouble.lengthM;
        boolean jam = s.trouble.kind == PrometItem.JAM, accident = s.trouble.kind == PrometItem.ACCIDENT;
        if (queue >= 200 && past >= 0 && past <= queue) return Tr.t("in the queue");
        double metres = past < 0 ? -past : queue >= 200 ? past - queue : past;
        if (metres < 100) return Tr.t(jam ? "at the jam" : accident ? "at the accident" : "at the closure");
        String d = RadarApi.distance((int) Math.round(metres / 100) * 100);
        if (past < 0) {
            return Tr.f(jam ? "%1$s before the jam" : accident ? "%1$s before the accident" : "%1$s before the closure", d);
        }
        return Tr.f(jam ? "%1$s after the jam" : accident ? "%1$s after the accident" : "%1$s after the closure", d);
    }

    /** The source writes "razcep Slivnica"; here it starts a line. */
    private static String name(PrometRoadCams.Cam c) {
        String s = c.item.road;
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    static String upcoming(PrometRoadCams.Cam c, double metres) {
        return Tr.f("%1$s, in %2$s", name(c), far(metres));
    }

    /**
     * How old the picture is; under a minute, the time it carries. Many cameras are stamped with the
     * moment of the request, so "now" would promise more than is known.
     */
    static String age(long takenAt, long now) {
        if (takenAt <= 0) return "";
        long min = (now - takenAt) / 60_000;
        if (min >= 1) return Tr.f("picture %1$d min old", min);
        return Tr.f("picture at %1$s", DateTimeFormatter.ofPattern("H:mm", Locale.ROOT)
                .format(Instant.ofEpochMilli(takenAt).atZone(ZoneId.of("Europe/Ljubljana"))));
    }

    /** Whole kilometres from ten on: more would be false precision. */
    private static String far(double metres) {
        int m = (int) metres;
        if (m < 10_000 || RadarApi.imperial()) return RadarApi.distance(m);
        return RadarApi.distance((m + 500) / 1000 * 1000).replaceFirst("[.,]0(?=\\D)", "");
    }
}
