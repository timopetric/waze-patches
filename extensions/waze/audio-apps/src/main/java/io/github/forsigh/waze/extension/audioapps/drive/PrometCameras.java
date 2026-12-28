package io.github.forsigh.waze.extension.audioapps.drive;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.location.Location;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.TextView;

import io.github.forsigh.waze.extension.audioapps.radars.NavWatch;
import io.github.forsigh.waze.extension.audioapps.radars.RadarApi;
import io.github.forsigh.waze.extension.audioapps.radars.RouteTracker;
import io.github.forsigh.waze.extension.audioapps.settings.ForsighSettings;
import io.github.forsigh.waze.extension.audioapps.settings.PipUi;
import io.github.forsigh.waze.extension.audioapps.settings.Tr;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * promet.si's road cameras while driving: one still picture when it explains a jam, an accident or a
 * closure ahead (or, if the driver wants it, of the next camera), and before the trip a list of the
 * cameras on the route. {@link PrometCameraWatch} decides, this class fetches and shows. Driven by
 * {@link Promet}'s one-second tick, main thread but for the network; pictures live in memory only.
 */
final class PrometCameras {
    private static final long SHOW_MS = 10_000;
    /** A fetched picture waits this long for a free moment (a turn, an alert), then is dropped. */
    private static final long HOLD_MS = 60_000;
    /** Waze lists a route's jams only when it computes one; later they are too old to speak of. */
    private static final long JAM_MS = 15 * 60_000;
    /** Nearer than this, {@link Promet}'s own word on the same event would follow at once. */
    private static final double SAID_M = 20_000;
    /** Longer than a red light: a stop on the way, where the list may be offered again. */
    private static final long STOPPED_MS = 2 * 60_000;

    private static final PrometCameraWatch WATCH = new PrometCameraWatch();
    private static final PrometPicture CHECKS = new PrometPicture();
    private static ExecutorService io, matching;
    private static RouteTracker.Route matchingRoute;
    private static int matchingVersion;
    private static boolean wasNavigating;
    private static double[] lastEnd;
    /** The trouble offered on the car screen, until it has been read or lost. */
    private static PrometCameraWatch.Shot onCar;
    private static long onCarAt;

    private static RouteTracker.Route camsRoute;
    private static int camsVersion = -1;
    private static List<PrometRoadCams.Cam> cams = new ArrayList<>();
    private static final List<PrometTrouble.WazeJam> JAMS = new ArrayList<>();
    private static Object seenAnswer;
    private static int jamsVersion;
    private static long troublesAt, troublesFor;
    private static long offeredAt = -1;

    /** One picture, fetched and good to show. */
    static final class Picture {
        final Bitmap bitmap;
        /** Wall clock, 0 when the source does not say. */
        final long takenAt;
        final long fetchedAt = SystemClock.elapsedRealtime();

        Picture(Bitmap bitmap, long takenAt) {
            this.bitmap = bitmap;
            this.takenAt = takenAt;
        }
    }

    interface Got {
        /** Main thread; null when there is no picture worth showing. */
        void picture(Picture p);
    }

    private static PrometCameraWatch.Shot fetching, held;
    private static Picture heldPicture;

    private static Card card;
    private static long cardUntil;
    private static TextView chip;
    /** The car drove off: the list is not offered again until a long stop or a new trip. */
    private static boolean chipDone;
    private static long stoppedSince = -1;
    private static PrometCameraWatch.Trip trip;

    private PrometCameras() {
    }

    static int mode(Context context) {
        try {
            return Integer.parseInt(Promet.camerasChoice(context));
        } catch (NumberFormatException broken) {
            return PrometCameraWatch.OFF;
        }
    }

    /** True while a trouble's picture is on the phone's map: the pills wait. The next camera's card waits for them. */
    static boolean cardUp() {
        return card != null && card.shot.trouble != null;
    }

    /** True while the car screen offers this event's camera. */
    static boolean offered(String id) {
        return onCar != null && onCar.trouble.id.equals(id);
    }

    // region tick

    static void tick(Context context, boolean on, Activity screen, Location fix, long fixAt, float speed,
                     float bearing, int version) {
        int mode = on ? mode(context) : PrometCameraWatch.OFF;
        PrometCameraCar.on = mode != PrometCameraWatch.OFF
                && ForsighSettings.isEnabled(context, Promet.KEY_CAMERAS_CAR, false);
        PrometCameraCar.tick();
        if (mode == PrometCameraWatch.OFF) {
            leave();
            PrometCameraCar.hide();
            forget();
            WATCH.reset();
            JAMS.clear();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        RouteTracker.Route r = RouteTracker.current();
        boolean fresh = fix != null && now - fixAt < 10_000;
        if (!Promet.knownStanding()) { // moving, or not known to stand
            stoppedSince = -1;
            if (fresh && speed >= 5 / 3.6f) chipDone = true;
            PrometCameraSheet.close();
        } else if (stoppedSince < 0) {
            stoppedSince = now;
        } else if (now - stoppedSince > STOPPED_MS) {
            chipDone = false;
        }
        boolean navigating = NavWatch.navigating();
        if (wasNavigating && !navigating) {
            JAMS.clear(); // the way back is another drive
            forget();
        }
        wasNavigating = navigating;
        jams(now);
        newDestination(r, now);
        match(context, r, version);
        RouteTracker.Fit me = r == null || !fresh ? null
                : RouteTracker.locateReadOnly(r, fix.getLatitude(), fix.getLongitude(), bearing, 60);
        trip = r == null || camsRoute != r ? null : trip(context, r, me == null ? 0 : me.along, now, mode, version);
        chip(screen);
        if (!navigating) {
            hide();
            forget();
            WATCH.reset();
            if (r == null) chipDone = false;
            return;
        }
        if (fresh && !Float.isNaN(speed)) WATCH.speed(speed);
        if (card != null && card.shot.trouble != null && !card.told && now - card.upAt >= PrometCameraWatch.READ_MS) {
            read(card);
        }
        if (card != null && (now >= cardUntil || !stays(screen, speed))) {
            giveWay();
        }
        car(now);
        if (card != null && card.shot.trouble == null) {
            // without a place on the route its distance cannot be told; on a new route the camera is looked up
            // again, a moment later when the new route's cameras are matched
            if (me == null) {
                giveWay();
            } else if (card.route != r && trip != null) {
                PrometRoadCams.Cam same = PrometRoadCams.find(trip.cams, card.shot.cam.item.id, trip.along);
                if (same == null) hide();
                else card.rebind(r, new PrometCameraWatch.Shot(PrometCameraWatch.UPCOMING, null, same));
            }
        }
        if (me == null || trip == null) return;
        boolean inCar = RadarApi.carActive();
        trip.words = inCar && !(PrometCameraCar.on && PrometCameraCar.room());
        PrometCameraWatch.Shot next = WATCH.next(trip);
        if (inCar && next != null && next.trouble == null) next = null; // the car shows jams only
        if (card != null && card.shot.trouble == null) {
            if (card.shot.cam.along < trip.along) hide();
            else card.renew(trip);
        }
        // only the driver's trouble may take the place of a card that is up, and only of the next camera's
        if (next == null || onCar != null || card != null && card.shot.trouble != null) return;
        boolean small = next.trouble == null;
        if (inCar ? !carFree() : !free(screen, speed, small ? null : next.trouble.id)
                || place(screen, model(next, null), small) == null) {
            return;
        }
        if (trip.words) {
            if (CarNotice.show(model(next, null).title, "", SHOW_MS)) offeredOnCar(next, now);
            return;
        }
        if (held != null && held.why == next.why && held.cam.item == next.cam.item && now - heldPicture.fetchedAt < HOLD_MS) {
            show(context, screen, next, inCar);
        } else if (fetching == null && CHECKS.allowed(now)) {
            fetch(next);
        }
    }

    /** Waze's jams heard of before the destination changed belong to the old trip. */
    private static void newDestination(RouteTracker.Route r, long now) {
        if (r == null || r.size() < 2) return;
        double[] end = {r.lat[r.size() - 1], r.lon[r.size() - 1]};
        if (lastEnd != null && PrometRoute.metres(end[0], end[1], lastEnd[0], lastEnd[1]) > 1000) {
            for (int i = JAMS.size() - 1; i >= 0; i--) {
                if (now - JAMS.get(i).at > 60_000) JAMS.remove(i);
            }
        }
        lastEnd = end;
    }

    /** No picture is kept past its use. */
    private static void forget() {
        held = null;
        heldPicture = null;
        onCar = null;
    }

    private static void offeredOnCar(PrometCameraWatch.Shot s, long now) {
        onCar = s;
        onCarAt = now;
    }

    /** The car's offer counts as told once it was readable; one a radar card or an alert took is offered again. */
    private static void car(long now) {
        if (onCar == null) return;
        long lost = PrometCameraCar.lostAt();
        boolean early = lost >= onCarAt && lost - onCarAt < PrometCameraWatch.READ_MS;
        boolean taken = now - onCarAt < PrometCameraWatch.READ_MS && (RadarApi.carBusy() || !RadarApi.carActive());
        if (early || taken) {
            WATCH.cut(onCar);
        } else if (now - onCarAt >= PrometCameraWatch.READ_MS) {
            told(onCar, trip != null && onCar.trouble.along - trip.along < SAID_M);
        } else {
            return;
        }
        onCar = null;
    }

    private static PrometCameraWatch.Trip trip(Context context, RouteTracker.Route r, double along, long now, int mode,
                                               int version) {
        // the troubles' places are looked up again when the route or the data changes, else every few seconds
        boolean same = trip != null && trip.route == r && troublesFor == version * 31L + jamsVersion;
        List<PrometTrouble> troubles = same && now - troublesAt < 5_000 ? trip.troubles : PrometTrouble.ahead(r.lat,
                r.lon, r.cum, along, Promet.current(context, PrometSchedule.EVENTS), JAMS);
        if (!same || troubles != trip.troubles) {
            troublesAt = now;
            troublesFor = version * 31L + jamsVersion;
        }
        PrometCameraWatch.Trip d = new PrometCameraWatch.Trip();
        d.now = now;
        d.mode = mode;
        d.route = r;
        d.lat = r.lat;
        d.lon = r.lon;
        d.cum = r.cum;
        d.along = along;
        d.cams = cams;
        d.troubles = troubles;
        d.offeredAt = offeredAt;
        return d;
    }

    /** The jams of Waze's last routing answer. During a drive it lists only the other routes, so older ones stay a while. */
    private static void jams(long now) {
        for (int i = JAMS.size() - 1; i >= 0; i--) {
            if (now - JAMS.get(i).at > JAM_MS) JAMS.remove(i);
        }
        List<Routes.Alt> answer = Routes.last();
        if (answer == seenAnswer || answer.isEmpty()) return;
        seenAnswer = answer;
        jamsVersion++;
        int before = JAMS.size();
        for (Routes.Alt a : answer) {
            if (a.duringDrive) offeredAt = now;
            for (Object ev : a.events) {
                if (!Routes.isTraffic(String.valueOf(Routes.call(ev, "getAlertType")).toUpperCase(Locale.ROOT))) continue;
                int length = (int) Routes.asLong(Routes.call(ev, "getTotalLengthMeters"), 0);
                int delay = (int) Routes.asLong(Routes.call(ev, "getDelaySeconds"), 0);
                double[] at = point(Routes.call(ev, "getLocation"));
                double[] start = point(Routes.call(ev, "getPosStart")), end = point(Routes.call(ev, "getPosEnd"));
                if (start == null) start = at;
                if (end == null) end = start;
                if (start == null || length < 200 || delay <= 0) continue;
                String id = String.format(Locale.ROOT, "waze:%.3f,%.3f", start[0], start[1]);
                for (int i = JAMS.size() - 1; i >= 0; i--) {
                    if (JAMS.get(i).id.equals(id)) JAMS.remove(i);
                }
                JAMS.add(new PrometTrouble.WazeJam(id, start, end, length, delay, now));
            }
        }
        Drive.log("cameras: Waze's jams " + before + " -> " + JAMS.size());
    }

    private static double[] point(Object pos) {
        long la = Routes.asLong(Routes.call(pos, "getLatTimes1000000"), 0);
        long lo = Routes.asLong(Routes.call(pos, "getLonTimes1000000"), 0);
        return la == 0 && lo == 0 ? null : new double[] {la / 1e6, lo / 1e6};
    }

    /** Which cameras stand on this route: worked out once per route, off the main thread. */
    private static void match(Context context, final RouteTracker.Route r, final int version) {
        if (r == null || r == camsRoute && version == camsVersion) return;
        if (r == matchingRoute && version == matchingVersion) return; // on its way
        final List<PrometItem> all = Promet.current(context, PrometSchedule.CAMERAS);
        matchingRoute = r;
        matchingVersion = version;
        if (matching == null) matching = thread("ForsighCameraMatch");
        // its own thread: a slow picture must not leave a new route without cameras
        matching.execute(new Runnable() {
            @Override
            public void run() {
                final List<PrometRoadCams.Cam> found = PrometRoadCams.onRoute(r.lat, r.lon, r.cum, all);
                Promet.post(new Runnable() {
                    @Override
                    public void run() {
                        if (RouteTracker.current() != r) return;
                        boolean newRoute = r != camsRoute;
                        camsRoute = r;
                        camsVersion = version;
                        cams = found;
                        if (newRoute) Drive.log("cameras: " + found.size() + " views on the route, of " + all.size());
                    }
                });
            }
        });
    }

    /** The phone screen is being left: nothing of ours stays on it. */
    static void leave() {
        giveWay();
        dropChip();
        PrometCameraSheet.close();
    }

    // endregion

    // region picture

    private static void run(Runnable task) {
        if (io == null) io = thread("ForsighCameras");
        io.execute(task);
    }

    private static ExecutorService thread(final String name) {
        return Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name);
                t.setDaemon(true);
                return t;
            }
        });
    }

    private static void fetch(final PrometCameraWatch.Shot shot) {
        fetching = shot;
        held = null;
        heldPicture = null;
        load(shot.cam.item, 1280, null, new Got() {
            @Override
            public void picture(Picture p) {
                fetching = null;
                if (!NavWatch.navigating()) return;
                if (p == null) {
                    WATCH.rejected(shot, SystemClock.elapsedRealtime());
                    Drive.log("cameras: no good picture from " + shot.cam.item.road);
                } else {
                    held = shot;
                    heldPicture = p;
                }
            }
        });
    }

    /** Asked just before the request goes out: a row scrolled away needs no picture any more. */
    interface Wanted {
        boolean wanted();
    }

    /** Fetches and checks one picture; an old, blank or "no picture" one counts as none. */
    static void load(final PrometItem camera, final int maxSide, final Wanted wanted, final Got got) {
        run(new Runnable() {
            @Override
            public void run() {
                if (wanted != null && !wanted.wanted() || !CHECKS.allowed(SystemClock.elapsedRealtime())) {
                    answer(got, null);
                    return;
                }
                Picture good = null;
                try {
                    PrometFeed.Answer a = PrometFeed.picture(camera.image);
                    CHECKS.answered(a.code, SystemClock.elapsedRealtime());
                    if (a.body != null && !PrometPicture.old(a.ageMs) && !PrometPicture.isNone(a.body)) {
                        Bitmap b = decode(a.body, maxSide);
                        if (b != null && worth(camera, b)) {
                            good = new Picture(b, a.ageMs < 0 ? 0 : System.currentTimeMillis() - a.ageMs);
                        }
                    }
                } catch (Throwable t) {
                    Drive.log("cameras: picture: " + t);
                }
                answer(got, good);
            }
        });
    }

    private static void answer(final Got got, final Picture p) {
        Promet.post(new Runnable() {
            @Override
            public void run() {
                got.picture(p);
            }
        });
    }

    private static boolean worth(PrometItem camera, Bitmap b) {
        int w = 64, h = 48;
        Bitmap small = Bitmap.createScaledBitmap(b, w, h, true);
        int[] px = new int[w * h];
        small.getPixels(px, 0, w, 0, 0, w, h);
        return !PrometPicture.blank(px, w, h) && !CHECKS.frozen(camera.id, px, w, h, SystemClock.elapsedRealtime());
    }

    /** Scaled down on the way in. */
    private static Bitmap decode(byte[] body, int maxSide) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(body, 0, body.length, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inSampleSize = 1;
        while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > maxSide) o.inSampleSize *= 2;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(body, 0, body.length, o);
    }

    // endregion

    // region card

    private static PrometCameraArt.Model model(PrometCameraWatch.Shot s, Picture p) {
        PrometCameraArt.Model m = new PrometCameraArt.Model();
        m.credit = Promet.CREDIT;
        double here = trip == null ? 0 : trip.along;
        if (s.trouble == null) {
            m.title = PrometCameraWords.upcoming(s.cam, s.cam.along - here);
            if (s.cam.back) m.place = Tr.t("Looking back"); // its own line: the title has no room for it
        } else {
            m.title = s.why == PrometCameraWatch.AVOIDED ? PrometCameraWords.avoided(s.trouble)
                    : PrometCameraWords.ahead(s.trouble, s.trouble.along - here);
            if (s.cam != null) {
                m.place = PrometCameraWords.place(s);
                m.where = PrometCameraWords.where(s);
            }
        }
        if (p != null) {
            m.picture = p.bitmap;
            m.age = PrometCameraWords.age(p.takenAt, System.currentTimeMillis());
        }
        return m;
    }

    private static void show(Context context, Activity screen, PrometCameraWatch.Shot s, boolean inCar) {
        Tr.init(screen != null ? screen : context);
        PrometCameraArt.Model m = model(s, heldPicture);
        if (!WATCH.valid(s, trip)) {
            held = null;
            heldPicture = null;
            return;
        }
        if (inCar) {
            if (!offer(m)) return; // busy: tried again next second
            offeredOnCar(s, SystemClock.elapsedRealtime());
        } else {
            int[] at = place(screen, m, s.trouble == null);
            if (at == null) return;
            hide();
            m.night = DriveUi.isNight(screen);
            card = new Card(screen, s, m, heldPicture, at);
            cardUntil = s.trouble == null ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + SHOW_MS;
            card.near = s.trouble != null && s.trouble.along - trip.along < SAID_M;
            // a trouble's picture counts as told only once it has been readable
            if (s.trouble == null) WATCH.shown(s, card.upAt);
            Hud.refresh();
        }
        held = null;
        heldPicture = null;
        Drive.log("cameras: " + s.cam.item.road + " shown " + (inCar ? "in the car" : "on the phone") + ", reason " + s.why);
    }

    private static void read(Card c) {
        c.told = true;
        told(c.shot, c.near);
    }

    private static void told(PrometCameraWatch.Shot s, boolean near) {
        WATCH.shown(s, SystemClock.elapsedRealtime());
        // its own pill would say the same within minutes; far ahead it is a reminder worth having
        if (near) Promet.said(s.trouble.id);
        Drive.log("cameras: told of " + s.trouble.id + ", reason " + s.why);
    }

    /** On the car screen words come first; the picture only when the driver asks for it. */
    private static boolean offer(PrometCameraArt.Model m) {
        // the slot takes 500 x 312 dp at most, and the picture has to cross to the car
        float dp = 2;
        int w = Math.round(267 * dp), h = Math.round(200 * dp);
        Bitmap art = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        new PrometCameraArt(dp).drawForCar(new Canvas(art), m, w, h);
        return PrometCameraCar.offer(m.title, Tr.f("Camera: %1$s", m.place), art);
    }

    private static boolean carFree() {
        return !RadarApi.carBusy() && !CarNotice.showing() && !PrometCameraCar.offering();
    }

    /** The map is on the screen and nothing more important is said or done there. */
    private static boolean free(Activity a, float speed, String own) {
        return a != null && Hud.isMapActivity(a.getClass().getName()) && !PipUi.isInPip() && !RadarApi.carActive()
                && !StopsEtaUi.isDrawerExpanded() && RadarApi.phoneCardBottom() <= 0 && !Hud.urgent(own)
                && !PrometCameraSheet.open()
                && PrometCameraPlace.turnFar(PrometCameraPlace.metres(text(a, "navBarDistance")), speed);
    }

    /** The card may stay: the same as {@link #free}, and nothing of Waze's came up where it is. */
    private static boolean stays(Activity a, float speed) {
        boolean small = card.shot.trouble == null;
        // the screen turned or was split: the card's place was worked out for another window
        return a == card.getContext() && a.getWindow().getDecorView().getWidth() == card.windowW
                && free(a, speed, small ? null : card.shot.trouble.id)
                && !PrometCameraPlace.hits(obstacles(a, small), card.at[0], card.at[1], card.at[2], card.at[3], 0);
    }

    /** The card goes for something more important. The next camera's one may come back with the same picture. */
    private static void giveWay() {
        if (card != null && card.shot.trouble == null) {
            WATCH.postponed();
            held = card.shot;
            heldPicture = card.picture;
        }
        hide();
    }

    private static void hide() {
        Card c = card;
        card = null;
        if (c == null) return;
        if (c.shot.trouble != null && !c.told && WATCH.cut(c.shot)) { // cut short: it may come again
            held = c.shot;
            heldPicture = c.picture;
        }
        remove(c);
        Hud.refresh();
    }

    private static void remove(View v) {
        if (v.getParent() instanceof ViewGroup) ((ViewGroup) v.getParent()).removeView(v);
    }

    /** Waze's views the card must not cover, by their layout names; one that is gone counts for nothing. */
    private static final String[] KEEP_CLEAR = {"Speedometer", "mainReportButtonContainer", "leftMenuButtonContainer",
            "rightMenuButtonContainer", "alerter", "alerterPopupLayout", "swipePopupsContainer", "laneGuidanceView",
            "navBarThen", "navBarSubViewContainer", "compactEtaBar", "etaMainBarNavView"};

    /** The next camera's card also keeps clear of our pills; a trouble's card hides them for its few seconds. */
    private static int[][] obstacles(Activity a, boolean small) {
        int[][] out = new int[KEEP_CLEAR.length + 1][];
        for (int i = 0; i < KEEP_CLEAR.length; i++) out[i] = box(a, KEEP_CLEAR[i]);
        out[KEEP_CLEAR.length] = small ? Hud.box() : new int[4];
        return out;
    }

    /** {left, top, right, bottom} in the window, empty when the view is not on the screen. */
    private static int[] box(Activity a, String name) {
        View v = view(a, name);
        if (v == null || !v.isShown() || v.getWidth() == 0 || v.getHeight() == 0) return new int[4];
        int[] at = new int[2];
        v.getLocationInWindow(at);
        return new int[] {at[0], at[1], at[0] + v.getWidth(), at[1] + v.getHeight()};
    }

    private static View view(Activity a, String name) {
        int id = a.getResources().getIdentifier(name, "id", a.getPackageName());
        return id == 0 ? null : a.findViewById(id);
    }

    private static String text(Activity a, String name) {
        View v = view(a, name);
        return v instanceof TextView && v.isShown() ? String.valueOf(((TextView) v).getText()) : null;
    }

    /** {left, top, width, height} for the card on this screen now, or null. */
    private static int[] place(Activity a, final PrometCameraArt.Model m, boolean small) {
        View decor = a == null || a.getWindow() == null ? null : a.getWindow().getDecorView();
        if (!(decor instanceof FrameLayout) || decor.getWidth() == 0) return null;
        float dp = a.getResources().getDisplayMetrics().density;
        WindowInsets in = decor.getRootWindowInsets();
        int[] banner = box(a, "navBarTop");
        final PrometCameraArt art = new PrometCameraArt(dp);
        return PrometCameraPlace.find(decor.getWidth(), decor.getHeight(), in == null ? 0 : in.getSystemWindowInsetTop(),
                in == null ? 0 : in.getSystemWindowInsetLeft(), in == null ? 0 : in.getSystemWindowInsetRight(), dp,
                DriveConfig.num(DriveConfig.RAD_CARD_POS) == 1, small, banner[2] == 0 ? null : banner, obstacles(a, small),
                new PrometCameraPlace.Height() {
                    @Override
                    public int of(int width) {
                        // before the picture is there, room for the usual 4:3 one
                        return art.height(m, width) + (m.picture == null ? width * 3 / 4 : 0);
                    }
                });
    }

    /** The picture on the phone's map. A tap anywhere on it closes it. */
    private static final class Card extends View {
        PrometCameraWatch.Shot shot;
        /** The route its camera's place was taken from. */
        Object route;
        final long upAt = SystemClock.elapsedRealtime();
        boolean told, near;
        final int[] at;
        final int windowW;
        private final PrometCameraArt art;
        private final PrometCameraArt.Model m;
        final Picture picture;

        Card(Activity a, PrometCameraWatch.Shot shot, PrometCameraArt.Model m, Picture picture, int[] at) {
            super(a);
            this.shot = shot;
            this.route = trip.route;
            this.m = m;
            this.at = at;
            this.windowW = a.getWindow().getDecorView().getWidth();
            this.picture = picture;
            art = new PrometCameraArt(a.getResources().getDisplayMetrics().density);
            setElevation(DriveUi.dp(a, 10));
            setContentDescription(m.title + ". " + (m.place.isEmpty() ? "" : m.place + ". ") + m.age + ". "
                    + Tr.t("Tap to close."));
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (card != Card.this) return;
                    if (Card.this.shot.trouble == null) WATCH.dismissed(Card.this.shot.cam);
                    else if (!told) read(Card.this);
                    hide();
                }
            });
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(at[2], at[3], Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = at[0];
            lp.topMargin = at[1];
            ((FrameLayout) a.getWindow().getDecorView()).addView(this, lp);
        }

        /** The same camera on a new route. */
        void rebind(Object on, PrometCameraWatch.Shot same) {
            route = on;
            shot = same;
        }

        /** The next camera's card stays up: its distance and age are kept true. */
        void renew(PrometCameraWatch.Trip d) {
            String title = PrometCameraWords.upcoming(shot.cam, shot.cam.along - d.along);
            String age = PrometCameraWords.age(picture.takenAt, System.currentTimeMillis());
            if (title.equals(m.title) && age.equals(m.age)) return;
            m.title = title;
            m.age = age;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            art.draw(c, m, getWidth(), getHeight());
        }
    }

    // endregion

    // region before the trip

    /** "Cameras on this route (N)": with a route and the car standing, before the drive or at a longer stop. */
    private static void chip(final Activity a) {
        final PrometCameraWatch.Trip d = trip;
        int masts = d == null ? 0 : PrometCameraSheet.masts(d.cams, d.along).size();
        boolean show = a != null && masts > 0 && !chipDone && stoppedSince >= 0 && Hud.isMapActivity(a.getClass().getName())
                && !PipUi.isInPip() && !StopsEtaUi.isDrawerExpanded() && !PrometCameraSheet.open()
                && !RadarApi.carActive(); // with a car screen up the phone shows Waze's step list
        if (!show || chip != null && chip.getContext() != a) dropChip();
        if (!show) return;
        Tr.init(a);
        String text = Tr.f("Cameras on this route (%1$d)", masts);
        if (chip == null) {
            View decor = a.getWindow() == null ? null : a.getWindow().getDecorView();
            if (!(decor instanceof FrameLayout)) return;
            int h = DriveUi.dp(a, 16);
            chip = DriveUi.chip(a, text, DriveUi.cardSurface(a), DriveUi.textPrimary(a));
            chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
            chip.setPadding(h, 0, h, 0);
            chip.setMinHeight(DriveUi.dp(a, 48));
            chip.setElevation(DriveUi.dp(a, 6));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (trip == null) return;
                    dropChip();
                    PrometCameraSheet.show(a, trip);
                }
            });
            ((FrameLayout) decor).addView(chip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT));
        }
        chip.setText(text);
        int[] s = Hud.slot(a, 224);
        int under = Math.max(RadarApi.phoneCardBottom(), Hud.box()[3]); // the radar card and our pills
        if (under > 0) s[1] = Math.max(s[1], under + DriveUi.dp(a, 8));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) chip.getLayoutParams();
        if (lp.gravity != s[0] || lp.topMargin != s[1] || lp.leftMargin != s[2]) {
            lp.gravity = s[0];
            lp.topMargin = s[1];
            lp.leftMargin = s[2];
            lp.rightMargin = s[2];
            chip.setLayoutParams(lp);
        }
    }

    private static void dropChip() {
        if (chip != null) remove(chip);
        chip = null;
    }

    // endregion
}
