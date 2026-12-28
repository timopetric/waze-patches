package io.github.forsigh.waze.extension.audioapps.drive;

import android.graphics.Bitmap;
import android.os.SystemClock;

import androidx.car.app.AppManager;
import androidx.car.app.Screen;
import androidx.car.app.Session;
import androidx.car.app.model.Action;
import androidx.car.app.model.Alert;
import androidx.car.app.model.AlertCallback;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.CarText;
import androidx.car.app.model.Distance;
import androidx.car.app.model.OnClickListener;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.car.app.navigation.model.RoutingInfo;
import androidx.core.graphics.drawable.IconCompat;

import io.github.forsigh.waze.extension.audioapps.radars.RadarApi;
import io.github.forsigh.waze.extension.audioapps.settings.Tr;

import java.lang.reflect.Field;

/**
 * A camera picture on Android Auto. The car draws no view of ours and an alert holds only a small icon;
 * the one place for a picture is the junction image of Waze's own turn card. So an alert offers it, and
 * only when the driver taps it does the picture take that place for a few seconds, never with lanes to
 * show or a turn near. Main thread. Nothing here may throw into Waze.
 */
public final class PrometCameraCar {
    /** Our alert id ("CAME"); see {@link CarNotice#ALERT_ID} for the others. */
    public static final int ALERT_ID = 0x43414D45;
    private static final long OFFER_MS = 10_000, PICTURE_MS = 12_000;
    /** The next turn must be this far: the picture covers its lanes and the step after it. */
    private static final double TURN_M = 3000;

    /** The picture on the turn card now, or null. */
    private static CarIcon picture;
    private static long until;
    /** The last picture put on a card of Waze's: only that one is taken off again. */
    private static CarIcon placed;
    private static Screen screen;
    private static boolean room;
    private static long roomAt, offeredAt = -OFFER_MS;
    /** The car picture switch, as the last tick read it: off, and Waze's cards are left alone. */
    static boolean on;
    private static int offers;
    /** When the offer left the screen without the driver's doing, or -1. */
    private static long lostAt = -1;
    private static boolean answered;
    private static Field junction;

    private PrometCameraCar() {
    }

    /** The car's turn card can take a picture now (as of its last drawing, which Waze does each time the distance changes). */
    static boolean room() {
        return room && screen != null && SystemClock.elapsedRealtime() - roomAt < 60_000;
    }

    /** True while the offer may still be on the car screen: another notice would take its place. */
    static boolean offering() {
        return SystemClock.elapsedRealtime() - offeredAt < OFFER_MS;
    }

    /** When the last offer was taken off the car screen by something else than the driver, or -1. */
    static long lostAt() {
        return answered ? -1 : lostAt;
    }

    /** Another notice of ours took the offer's place. */
    static void replaced() {
        if (offering()) ended(offers, false);
    }

    private static void ended(int offer, boolean byDriver) {
        if (offer != offers) return;
        offeredAt = -OFFER_MS;
        if (byDriver) answered = true;
        else if (lostAt < 0) lostAt = SystemClock.elapsedRealtime();
    }

    /** The car is gone: nothing of Waze's is held on to. */
    static void clear() {
        screen = null;
        picture = null;
        placed = null;
        room = false;
        offeredAt = -OFFER_MS;
        offers++;
    }

    /** Asks, on the car screen, whether to show this picture. False when the screen is busy. */
    static boolean offer(String title, String subtitle, final Bitmap art) {
        final Session s = CarNotice.session();
        if (s == null || !RadarApi.carActive() || RadarApi.carBusy() || CarNotice.showing()) return false;
        try {
            final int offer = ++offers;
            lostAt = -1;
            answered = false;
            Alert alert = new Alert.Builder(ALERT_ID, CarText.create(title), OFFER_MS)
                    .setCallback(new AlertCallback() {
                        @Override
                        public void onCancel(int reason) {
                            ended(offer, reason == AlertCallback.REASON_USER_ACTION);
                        }

                        @Override
                        public void onDismiss() {
                            ended(offer, false);
                        }
                    })
                    .setSubtitle(CarText.create(subtitle))
                    .addAction(new Action.Builder()
                            .setTitle(Tr.t("Show camera"))
                            .setOnClickListener(new OnClickListener() {
                                @Override
                                public void onClick() {
                                    ended(offer, true);
                                    show(art);
                                }
                            })
                            .build())
                    .build();
            s.getCarContext().getCarService(AppManager.class).showAlert(alert);
            offeredAt = SystemClock.elapsedRealtime();
            return true;
        } catch (Throwable t) {
            Drive.log("cameras: no car alert: " + t);
            return false;
        }
    }

    private static void show(Bitmap art) {
        try {
            Session s = CarNotice.session();
            if (s != null) s.getCarContext().getCarService(AppManager.class).dismissAlert(ALERT_ID);
            if (!room()) return; // a turn came near meanwhile
            picture = new CarIcon.Builder(IconCompat.createWithBitmap(art)).build();
            until = SystemClock.elapsedRealtime() + PICTURE_MS;
            screen.invalidate();
            Drive.log("cameras: picture on the car's turn card");
        } catch (Throwable t) {
            picture = null;
            Drive.log("cameras: no car picture: " + t);
        }
    }

    /** Once a second: takes the picture off when its time is over. */
    static void tick() {
        if (picture != null && SystemClock.elapsedRealtime() >= until) hide();
    }

    static void hide() {
        if (picture == null) return;
        picture = null;
        try {
            if (screen != null) screen.invalidate();
        } catch (Throwable ignored) { // the screen is gone, and the picture with it
        }
    }

    /**
     * Hook: {@code androidx.car.app.Screen.getTemplateWrapper}, right after {@code onGetTemplate}: what
     * the car screen is about to draw. Waze keeps and reuses its template, so the picture is both put
     * in and taken out here.
     */
    public static void template(Object of, Object template) {
        try {
            Session s = CarNotice.session();
            if (s == null || !(of instanceof Screen) || ((Screen) of).getCarContext() != s.getCarContext()) return;
            if (!on && placed == null) { // switched off, which is the default: no screen is held
                screen = null;
                return;
            }
            room = false;
            if (!(template instanceof NavigationTemplate)) return;
            NavigationTemplate.NavigationInfo info = ((NavigationTemplate) template).getNavigationInfo();
            if (!(info instanceof RoutingInfo)) return;
            RoutingInfo card = (RoutingInfo) info;
            CarIcon has = card.getJunctionImage();
            if (has != null && has != placed) return; // Waze's own
            screen = (Screen) of;
            room = fits(card);
            roomAt = SystemClock.elapsedRealtime();
            CarIcon want = room && roomAt < until ? picture : null;
            if (has == want) return;
            if (junction == null) {
                junction = RoutingInfo.class.getDeclaredField("mJunctionImage");
                junction.setAccessible(true);
            }
            junction.set(card, want);
            placed = want;
        } catch (Throwable t) {
            room = false;
            Drive.log("cameras: car template: " + t);
        }
    }

    private static boolean fits(RoutingInfo card) {
        if (card.isLoading() || card.getCurrentStep() == null || card.getCurrentDistance() == null) return false;
        return card.getCurrentStep().getLanes().isEmpty() && card.getCurrentStep().getLanesImage() == null
                && metres(card.getCurrentDistance()) >= TURN_M;
    }

    private static double metres(Distance d) {
        double v = d.getDisplayDistance();
        switch (d.getDisplayUnit()) {
            case Distance.UNIT_KILOMETERS:
            case Distance.UNIT_KILOMETERS_P1:
                return v * 1000;
            case Distance.UNIT_MILES:
            case Distance.UNIT_MILES_P1:
                return v * 1609;
            case Distance.UNIT_FEET:
                return v * 0.305;
            case Distance.UNIT_YARDS:
                return v * 0.914;
            default:
                return v;
        }
    }
}
