package io.github.forsigh.waze.extension.audioapps.drive;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.github.forsigh.waze.extension.audioapps.DebugLog;
import io.github.forsigh.waze.extension.audioapps.radars.NavWatch;
import io.github.forsigh.waze.extension.audioapps.radars.RadarApi;
import io.github.forsigh.waze.extension.audioapps.radars.RouteTracker;
import io.github.forsigh.waze.extension.audioapps.settings.ForsighSettings;
import io.github.forsigh.waze.extension.audioapps.settings.PipUi;
import io.github.forsigh.waze.extension.audioapps.settings.Tr;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Official Slovenian road events from promet.si: marks on Waze's maps, a word ahead of those on the
 * route, and on request the road cameras. Its own small hub (location, one-second tick), so it works
 * without the driving assistant and the speed cameras; it shares their pills, car card and map hooks.
 * It fetches only while its switch is on, a Waze screen is up (phone or car) and the car is in or near
 * Slovenia. Main thread, but for the network. Nothing here may throw into Waze.
 */
public final class Promet {
    public static final String KEY_ON = "promet_on";
    public static final String KEY_ROADWORKS = "promet_roadworks";
    /** "0" off, "1" at jams and closures ahead, "2" the next camera as well; see {@link PrometCameras}. */
    public static final String KEY_CAMERAS = "promet_cameras_mode";
    public static final String KEY_CAMERAS_CAR = "promet_cameras_car";

    static final String CREDIT = "Vir: Prometno-informacijski center za državne ceste";
    private static final float STANDING_MS = 5 / 3.6f;
    /** Without a fix for this long (a garage, no signal at home) the last speed says nothing any more. */
    private static final long SPEED_AGE_MS = 10 * 60_000;
    private static final long GAP_MS = 12_000;
    private static final long NO_LOCATION_RETRY_MS = 60_000;
    private static final int RED = 0xFFD32F2F, AMBER = 0xFFE65100, BROWN = 0xFF6D4C41, BLUE = 0xFF1565C0;

    private static Handler main;
    private static ExecutorService io;
    private static boolean started;
    private static boolean ticking;
    private static Activity screen;
    private static LocationListener listener;
    private static Location fix;
    /** Metres per second, NaN until two fixes tell it. */
    private static float speed = Float.NaN;
    private static float bearing = Float.NaN;
    private static long fixAt;
    private static long listenAt;
    private static boolean listenFailed;

    private static final PrometSchedule SCHEDULE = new PrometSchedule();
    private static final List<List<PrometItem>> DATA = new ArrayList<>();
    private static int version;
    private static String shownState = "";
    private static int shownMarks;

    /** Events already announced on this navigation. */
    private static final Set<String> SAID = new HashSet<>();
    private static long saidAt;
    private static RouteTracker.Route matchedRoute;
    private static int matchedVersion;
    private static final Map<PrometItem, double[]> ON_ROUTE = new HashMap<>();

    /** The announcement on the phone, to take away when the switch goes off. */
    private static String pill;

    private static AlertDialog dialog;
    /** The event or camera it is about. */
    private static PrometItem detailed;
    /** The camera view whose picture is wanted; one asked for before it is not fetched any more. */
    private static volatile PrometItem wanted;

    private Promet() {
    }

    // region lifecycle

    /** Hook, MainActivity.onCreate. */
    public static void startNow() {
        post(new Runnable() {
            @Override
            public void run() {
                wake();
            }
        });
    }

    /** The car session started (called by the car card): Waze is in use without the phone screen. */
    public static void carStarted() {
        startNow();
    }

    static void post(Runnable task) {
        try {
            if (main == null) main = new Handler(Looper.getMainLooper());
            main.post(task);
        } catch (Throwable t) {
            DebugLog.log(Drive.TAG, "promet: " + t);
        }
    }

    private static void wake() {
        try {
            Context context = Drive.app();
            if (context == null || !ForsighSettings.carries("promet-si", false)) return;
            if (!started) {
                started = true;
                DebugLog.init(context);
                for (int i = 0; i < 3; i++) DATA.add(new ArrayList<PrometItem>());
                io = Executors.newSingleThreadExecutor(new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "ForsighPromet");
                        t.setDaemon(true);
                        return t;
                    }
                });
                ((Application) context.getApplicationContext()).registerActivityLifecycleCallbacks(LIFECYCLE);
                Activity up = RadarApi.foreground();
                if (up != null) LIFECYCLE.onActivityResumed(up);
                RadarApi.onMapLabelTap(new RadarApi.LabelTap() {
                    @Override
                    public void onTap(String key) {
                        tapped(key);
                    }
                });
                DebugLog.log(Drive.TAG, "promet: up");
            }
            if (!ticking) {
                ticking = true;
                main.post(TICK);
            }
        } catch (Throwable t) {
            DebugLog.log(Drive.TAG, "promet: not started: " + t);
        }
    }

    private static final Application.ActivityLifecycleCallbacks LIFECYCLE = new Application.ActivityLifecycleCallbacks() {
        @Override
        public void onActivityResumed(Activity activity) {
            screen = activity;
            wake();
            // with the driving assistant running, the pills are already on their screen
            if (!Drive.running()) {
                if (Hud.isMapActivity(activity.getClass().getName())) Hud.attach(activity);
                else Hud.detach();
            }
        }

        @Override
        public void onActivityPaused(Activity activity) {
            if (!activity.isInPictureInPictureMode()) leave(activity);
        }

        @Override
        public void onActivityStopped(Activity activity) {
            leave(activity);
        }

        private void leave(Activity activity) {
            if (screen != activity) return;
            screen = null;
            close();
            PrometCameras.leave();
            if (!Drive.running()) Hud.detach();
        }

        @Override
        public void onActivityCreated(Activity a, Bundle b) {
        }

        @Override
        public void onActivityStarted(Activity a) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity a, Bundle b) {
        }

        @Override
        public void onActivityDestroyed(Activity a) {
        }
    };

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            boolean inUse = false;
            try {
                // in the background there is nothing to show an event on: a screen brings the next look
                inUse = screen != null || RadarApi.carActive();
                Context context = Drive.app();
                boolean on = context != null && on(context, KEY_ON, true);
                if (inUse && on) listen(context);
                else unlisten(context);
                if (inUse && on) fetch(context);
                if (context != null) marks(context, on);
                if (!on) hide();
                if (!NavWatch.navigating()) SAID.clear();
                else if (inUse && on) announce(context);
                if (context != null) {
                    PrometCameras.tick(context, inUse && on, screen, fix, fixAt, speed, bearing, version);
                }
                if (dialog != null && !standing()) {
                    PrometItem item = detailed;
                    close();
                    brief(item);
                }
                if (!Drive.running()) Hud.tick();
            } catch (Throwable t) {
                DebugLog.log(Drive.TAG, "promet: " + t);
            }
            if (inUse) main.postDelayed(this, 1000);
            else ticking = false;
        }
    };

    /** Waze's language, read from its screen when one is up (a per-app language counts there). */
    private static void language(Context context) {
        Tr.init(screen != null ? screen : context);
    }

    /** The road camera choice as stored; the on/off switch it replaced (0.30.82.3) counts as "at jams". */
    public static String camerasChoice(Context context) {
        return ForsighSettings.text(context, KEY_CAMERAS,
                ForsighSettings.isEnabled(context, "promet_cameras", false) ? "1" : "0");
    }

    /** The camera marks come with either of the road camera choices. */
    private static boolean camerasOn(Context context) {
        return PrometCameras.mode(context) != PrometCameraWatch.OFF;
    }

    private static boolean on(Context context, String key, boolean fallback) {
        return ForsighSettings.isEnabled(context, key, fallback);
    }

    // endregion

    // region location

    @SuppressLint("MissingPermission")
    private static void listen(Context context) {
        long now = SystemClock.elapsedRealtime();
        if (listener != null || listenFailed && now - listenAt < NO_LOCATION_RETRY_MS) return;
        listenAt = now;
        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null) return;
        LocationListener l = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                onFix(location);
            }

            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };
        try {
            List<String> all = lm.getAllProviders();
            String provider = all.contains(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER : "fused";
            lm.requestLocationUpdates(provider, 1000, 0, l, Looper.getMainLooper());
            listener = l;
            listenFailed = false;
            // a recent position is enough to know the country; it says nothing about speed
            Location last = lm.getLastKnownLocation(provider);
            if (fix == null && last != null && System.currentTimeMillis() - last.getTime() < 15 * 60_000L) {
                fix = last;
            }
        } catch (Throwable t) { // no permission yet, most likely
            if (!listenFailed) DebugLog.log(Drive.TAG, "promet: no location: " + t);
            listenFailed = true;
        }
    }

    private static void unlisten(Context context) {
        if (listener == null || context == null) return;
        try {
            ((LocationManager) context.getSystemService(Context.LOCATION_SERVICE)).removeUpdates(listener);
        } catch (Throwable ignored) {
        }
        listener = null;
        fix = null;
        speed = Float.NaN;
        bearing = Float.NaN;
    }

    private static void onFix(Location f) {
        try {
            if (f.hasAccuracy() && f.getAccuracy() > 80) return;
            long now = SystemClock.elapsedRealtime();
            float sp = f.hasSpeed() ? Math.max(0f, f.getSpeed()) : Float.NaN;
            if (Float.isNaN(sp) && fix != null) {
                long dt = f.getTime() - fix.getTime();
                if (dt > 500 && dt < 5000) sp = fix.distanceTo(f) * 1000f / dt;
            }
            if (f.hasBearing() && sp > 2) bearing = f.getBearing();
            fix = f;
            fixAt = now;
            speed = sp;
            if (!Float.isNaN(sp)) NavWatch.onSpeed(sp);
        } catch (Throwable t) {
            DebugLog.log(Drive.TAG, "promet: fix: " + t);
        }
    }

    /** False while the car moves; in a tunnel its last speed counts on. */
    private static boolean standing() {
        return !(speed >= STANDING_MS) || SystemClock.elapsedRealtime() - fixAt > SPEED_AGE_MS;
    }

    /** Known to be standing or walking pace, from a fix of the last minute. */
    static boolean knownStanding() {
        return fix != null && SystemClock.elapsedRealtime() - fixAt < 60_000 && speed < STANDING_MS;
    }

    // endregion

    // region data

    private static void fetch(Context context) {
        if (fix == null || !RadarApi.countryAt(fix.getLatitude(), fix.getLongitude()).contains("si")) return;
        boolean[] wanted = {true, true, camerasOn(context)};
        // roadworks only matter with their switch on
        wanted[PrometSchedule.WORKS] = on(context, KEY_ROADWORKS, false);
        final int feed = SCHEDULE.next(SystemClock.elapsedRealtime(), wanted);
        if (feed < 0) return;
        io.execute(new Runnable() {
            @Override
            public void run() {
                List<PrometItem> items = null;
                int code = 0;
                try {
                    String content = PrometSchedule.CONTENT[feed];
                    PrometFeed.Answer answer = PrometFeed.content(content);
                    code = answer.code;
                    if (answer.body != null) {
                        List<PrometDecoder.Feature> layer = PrometDecoder.decode(answer.body).get(content);
                        // no events at all is a quiet day; an empty answer for the others is a fault
                        if (layer != null || feed == PrometSchedule.EVENTS) {
                            items = new ArrayList<>();
                            if (layer != null) {
                                for (PrometDecoder.Feature f : layer) {
                                    PrometItem item = PrometItem.of(f, content);
                                    if (item != null) items.add(item);
                                }
                            }
                            // motorways first, then the worst: where marks share a spot the map keeps the first
                            Collections.sort(items, new Comparator<PrometItem>() {
                                @Override
                                public int compare(PrometItem a, PrometItem b) {
                                    return a.motorway == b.motorway ? a.kind - b.kind : a.motorway ? -1 : 1;
                                }
                            });
                        }
                    }
                } catch (Throwable t) {
                    DebugLog.log(Drive.TAG, "promet: unreadable: " + t);
                }
                final List<PrometItem> got = items;
                final int status = code;
                post(new Runnable() {
                    @Override
                    public void run() {
                        long now = SystemClock.elapsedRealtime();
                        if (got == null) {
                            SCHEDULE.failed(feed, now, status);
                            DebugLog.log(Drive.TAG, "promet: " + PrometSchedule.CONTENT[feed] + " failed, " + status);
                            return;
                        }
                        SCHEDULE.succeeded(feed, now);
                        DATA.set(feed, got);
                        version++;
                        DebugLog.log(Drive.TAG, "promet: " + got.size() + " " + PrometSchedule.CONTENT[feed]);
                    }
                });
            }
        });
    }

    /** What may be shown and announced now: switched on, still fresh, within its own times. */
    static List<PrometItem> current(Context context, int feed) {
        List<PrometItem> out = new ArrayList<>();
        if (feed == PrometSchedule.WORKS && !on(context, KEY_ROADWORKS, false)) return out;
        if (feed == PrometSchedule.CAMERAS && !camerasOn(context)) return out;
        if (!SCHEDULE.fresh(feed, SystemClock.elapsedRealtime())) return out;
        long now = System.currentTimeMillis();
        for (PrometItem item : DATA.get(feed)) {
            if (item.valid(now)) out.add(item);
        }
        return out;
    }

    // endregion

    // region map

    private static void marks(Context context, boolean on) {
        // looked at again when the data or a switch changes, and twice a minute for starts and ends
        String state = on + " " + on(context, KEY_ROADWORKS, false) + camerasOn(context)
                + version + " " + SystemClock.elapsedRealtime() / 30_000;
        if (state.equals(shownState)) return;
        shownState = state;
        language(context);
        List<Object[]> labels = new ArrayList<>();
        List<Object[]> cameras = new ArrayList<>();
        if (on) {
            List<PrometItem> items = current(context, PrometSchedule.EVENTS);
            items.addAll(current(context, PrometSchedule.WORKS));
            for (PrometItem i : items) {
                labels.add(label(i, color(i), name(i), "promet|" + i.id));
            }
            Set<String> groups = new HashSet<>();
            for (PrometItem i : current(context, PrometSchedule.CAMERAS)) {
                if (groups.add(i.group)) cameras.add(label(i, BLUE, kind(i), "promet|c|" + i.group));
            }
        }
        StringBuilder all = new StringBuilder();
        for (List<Object[]> list : java.util.Arrays.asList(labels, cameras)) {
            for (Object[] l : list) all.append(l[0]).append(l[1]).append(l[3]).append(l[4]);
            all.append('#');
        }
        if (all.toString().hashCode() == shownMarks) return;
        shownMarks = all.toString().hashCode();
        RadarApi.mapLabels("promet", labels);
        RadarApi.mapLabels("promet-cameras", cameras);
        DebugLog.log(Drive.TAG, "promet: " + labels.size() + " marks, " + cameras.size() + " cameras");
    }

    private static Object[] label(PrometItem i, int color, String text, String key) {
        return new Object[] {(int) Math.round(i.lat * 1e6), (int) Math.round(i.lon * 1e6), color, text, key};
    }

    private static int color(PrometItem i) {
        if (i.kind == PrometItem.CLOSURE || i.kind == PrometItem.ACCIDENT) return RED;
        return i.kind == PrometItem.ROADWORK ? BROWN : AMBER;
    }

    /** The pills' colour, after the mark's. */
    private static int accent(PrometItem i) {
        return color(i) == RED ? Hud.RED : Hud.AMBER;
    }

    /** What a mark reads: the kind, and a jam's delay. */
    private static String name(PrometItem i) {
        return i.kind == PrometItem.JAM && i.delayS >= 60 ? kind(i) + " +" + i.delayS / 60 + " min" : kind(i);
    }

    private static String kind(PrometItem i) {
        switch (i.kind) {
            case PrometItem.CLOSURE:
                return Tr.t("Closed");
            case PrometItem.ACCIDENT:
                return Tr.t("Accident");
            case PrometItem.JAM:
                return Tr.t("Jam");
            case PrometItem.BREAKDOWN:
                return Tr.t("Breakdown");
            case PrometItem.ROADWORK:
                return Tr.t("Roadworks");
            case PrometItem.CAMERA:
                return Tr.t("Camera");
            default:
                return Tr.t("Obstacle");
        }
    }

    // endregion

    // region ahead

    private static void announce(Context context) {
        long now = SystemClock.elapsedRealtime();
        RouteTracker.Route r = RouteTracker.current();
        if (r == null || r.size() < 2 || fix == null || now - fixAt > 10_000 || now - saidAt < GAP_MS) return;
        RouteTracker.Fit me = RouteTracker.locate(r, fix.getLatitude(), fix.getLongitude(), bearing, 60);
        if (me == null) return;
        if (r != matchedRoute || version != matchedVersion) {
            matchedRoute = r;
            matchedVersion = version;
            ON_ROUTE.clear();
        }
        PrometItem next = null;
        double nextAhead = 0;
        List<PrometItem> items = current(context, PrometSchedule.EVENTS);
        items.addAll(current(context, PrometSchedule.WORKS));
        for (PrometItem i : items) {
            if (SAID.contains(i.id)) continue;
            double[] passes = ON_ROUTE.get(i);
            if (passes == null) {
                passes = PrometRoute.passes(r.lat, r.lon, r.cum, i.lat, i.lon,
                        i.motorway ? PrometRoute.MOTORWAY_M : PrometRoute.ROAD_M);
                ON_ROUTE.put(i, passes);
            }
            int pass = PrometRoute.next(passes, me.along);
            if (pass < 0) continue;
            double ahead = passes[pass] - me.along;
            double reach = i.major() ? (i.motorway ? 15_000 : 5_000) : (i.motorway ? 2_500 : 1_200);
            if (ahead > reach) continue;
            // on a motorway an event for the other carriageway is not the driver's; anywhere else both pass it
            if (i.motorway && !i.bothWays && PrometRoute.otherSide(
                    PrometRoute.direction(r.lat, r.lon, r.cum, passes[pass], i.toward), passes[pass + 1])) {
                continue;
            }
            if (next == null || i.major() && !next.major() || i.major() == next.major() && ahead < nextAhead) {
                next = i;
                nextAhead = ahead;
            }
        }
        // the camera offer on the car screen is about this very event: not on top of it
        if (next == null || PrometCameras.offered(next.id)) return;
        language(context);
        String title = title(next, RadarApi.distance((int) nextAhead));
        String detail = where(next);
        if (RadarApi.carActive()) {
            if (!CarNotice.show(title, detail, 10_000)) return; // taken: tried again next second
        } else {
            if (screen == null || !Hud.isMapActivity(screen.getClass().getName()) || PipUi.isInPip()
                    || StopsEtaUi.isDrawerExpanded()) {
                return;
            }
            if (pill != null) Hud.clear(pill); // one at a time
            pill = "promet:" + next.id;
            Hud.set(pill, title + "\n" + detail, accent(next), next.major() ? 65 : 50, 15_000);
        }
        SAID.add(next.id);
        saidAt = now;
        DebugLog.log(Drive.TAG, "promet: announced " + next.road + ", kind " + next.kind + ", in "
                + Math.round(nextAhead) + " m");
    }

    /** The road, the direction as promet.si gives it, and the source. */
    private static String where(PrometItem i) {
        return i.road + (i.direction == null ? "" : " · " + i.direction) + " · promet.si";
    }

    /** The driver has just been told of it another way. */
    static void said(String id) {
        SAID.add(id);
    }

    private static String title(PrometItem i, String distance) {
        switch (i.kind) {
            case PrometItem.CLOSURE:
                return Tr.f("Road closed in %1$s", distance);
            case PrometItem.ACCIDENT:
                return Tr.f("Accident in %1$s", distance);
            case PrometItem.JAM:
                return i.delayS >= 60 ? Tr.f("Jam in %1$s, +%2$d min", distance, i.delayS / 60)
                        : Tr.f("Jam in %1$s", distance);
            case PrometItem.BREAKDOWN:
                return Tr.f("Broken-down vehicle in %1$s", distance);
            case PrometItem.ROADWORK:
                return Tr.f("Roadworks in %1$s", distance);
            default:
                return Tr.f("Obstacle in %1$s", distance);
        }
    }

    // endregion

    // region tap

    /** A mark of ours was tapped on the phone's map (every listener hears every mark). */
    private static void tapped(String key) {
        try {
            Activity a = screen;
            if (a == null || a.isFinishing() || key == null || !key.startsWith("promet|")) return;
            Context context = a.getApplicationContext();
            Tr.init(a);
            if (key.startsWith("promet|c|")) {
                camera(a, key.substring("promet|c|".length()));
                return;
            }
            String id = key.substring("promet|".length());
            for (int feed = PrometSchedule.EVENTS; feed <= PrometSchedule.WORKS; feed++) {
                for (PrometItem i : current(context, feed)) {
                    if (!i.id.equals(id)) continue;
                    if (!standing()) {
                        brief(i);
                        return;
                    }
                    StringBuilder message = new StringBuilder(i.text);
                    message.append("\n\n");
                    if (i.from > 0) message.append(Tr.f("Since %1$s", when(i.from))).append('\n');
                    long end = i.expectedEnd > 0 ? i.expectedEnd : i.to;
                    if (end > 0) message.append(Tr.f("Expected end: %1$s", when(end))).append('\n');
                    int old = SCHEDULE.oldMinutes(feed, SystemClock.elapsedRealtime());
                    if (old > 0) message.append(Tr.f("Data is %1$d min old", old)).append('\n');
                    message.append('\n').append(CREDIT);
                    close();
                    opened(a, new AlertDialog.Builder(a, DriveUi.dialogTheme(a))
                            .setTitle(kind(i) + " · " + i.road)
                            .setMessage(message.toString())
                            .setPositiveButton(Tr.t("Close"), null)
                            .show(), i);
                    return;
                }
            }
        } catch (Throwable t) {
            DebugLog.log(Drive.TAG, "promet: tap: " + t);
        }
    }

    /** What a mark says while the car moves: a pill that goes by itself, not a page to read. */
    private static void brief(PrometItem i) {
        if (i.kind == PrometItem.CAMERA) {
            Hud.set("promet-tap", i.road + "\n" + Tr.t("The picture opens only when you are stopped."), Hud.BLUE, 62, 6_000);
        } else {
            Hud.set("promet-tap", name(i) + "\n" + where(i), accent(i), 62, 6_000);
        }
    }

    private static String when(long at) {
        return DateTimeFormatter.ofPattern("d. M. yyyy, HH:mm", Locale.ROOT)
                .format(Instant.ofEpochMilli(at).atZone(ZoneId.of("Europe/Ljubljana")));
    }

    private static void camera(Activity a, String group) {
        final List<PrometItem> views = new ArrayList<>();
        for (PrometItem i : current(a.getApplicationContext(), PrometSchedule.CAMERAS)) {
            if (i.group.equals(group)) views.add(i);
        }
        if (views.isEmpty()) return;
        if (!standing()) {
            brief(views.get(0));
            return;
        }
        close();
        int pad = DriveUi.dp(a, 24);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        final ImageView image = new ImageView(a);
        image.setAdjustViewBounds(true);
        final TextView caption = new TextView(a, null, android.R.attr.textAppearanceSmall);
        box.addView(image);
        caption.setPadding(0, pad / 3, 0, 0);
        box.addView(caption);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(box);
        AlertDialog.Builder builder = new AlertDialog.Builder(a, DriveUi.dialogTheme(a))
                .setTitle(views.get(0).road)
                .setView(scroll)
                .setPositiveButton(Tr.t("Close"), null);
        if (views.size() > 1) builder.setNeutralButton(Tr.t("Next camera"), null);
        final AlertDialog shown = builder.show();
        opened(a, shown, views.get(0));
        final int[] at = {0};
        picture(shown, views.get(0), image, caption);
        if (views.size() > 1) {
            shown.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    at[0] = (at[0] + 1) % views.size();
                    picture(shown, views.get(at[0]), image, caption);
                }
            });
        }
    }

    /** Fetches one picture, on tap only. */
    private static void picture(final AlertDialog into, final PrometItem view, final ImageView image,
                                final TextView caption) {
        final String about = view.text + "\n" + CREDIT;
        image.setMinimumHeight(image.getHeight()); // the buttons stay under the finger while the next one loads
        image.setImageDrawable(null);
        wanted = view;
        caption.setText(Tr.t("Loading picture…") + "\n" + about);
        Drive.fastIo(new Runnable() {
            @Override
            public void run() {
                if (wanted != view) return; // closed or tapped on meanwhile
                Bitmap decoded = null;
                try {
                    byte[] body = PrometFeed.picture(view.image).body;
                    if (body != null) decoded = decode(body);
                } catch (Throwable t) {
                    DebugLog.log(Drive.TAG, "promet: picture: " + t);
                }
                final Bitmap bitmap = decoded;
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (dialog != into || wanted != view) return;
                        if (bitmap != null) image.setImageBitmap(bitmap);
                        caption.setText(bitmap != null ? about : Tr.t("Picture not available.") + "\n" + about);
                    }
                });
            }
        });
    }

    /** Scaled down on the way in: at most 1280 pixels a side. */
    private static Bitmap decode(byte[] body) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(body, 0, body.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1280) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(body, 0, body.length, o);
    }

    private static void opened(Context context, final AlertDialog shown, PrometItem item) {
        DriveUi.styleDialog(context, shown);
        dialog = shown;
        detailed = item;
        shown.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                if (dialog == shown) close();
            }
        });
    }

    private static void close() {
        AlertDialog d = dialog;
        dialog = null;
        detailed = null;
        wanted = null;
        try {
            if (d != null) d.dismiss();
        } catch (Throwable ignored) {
        }
    }

    /** The switch went off: nothing of ours stays on the screen. */
    private static void hide() {
        close();
        Hud.clear("promet-tap");
        if (pill != null) Hud.clear(pill);
        pill = null;
    }

    // endregion
}
