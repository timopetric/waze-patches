package io.github.forsigh.waze.extension.audioapps.drive;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import io.github.forsigh.waze.extension.audioapps.settings.Tr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The cameras on the route before setting off: those at jams, accidents and closures first, then all in
 * driving order. A picture is fetched when its row comes to rest on the screen; a tap on the row makes
 * it as wide as the screen. Only while standing: {@link PrometCameras} closes it when the car moves.
 */
final class PrometCameraSheet {
    /** Pictures kept in memory while the list is open; the rest is fetched again. */
    private static final int KEPT = 12;

    /** One line of the list: a heading, or a camera with the trouble it shows (if any). */
    static final class Row {
        final String heading;
        final PrometRoadCams.Cam cam;
        final PrometTrouble trouble;

        Row(String heading, PrometRoadCams.Cam cam, PrometTrouble trouble) {
            this.heading = heading;
            this.cam = cam;
            this.trouble = trouble;
        }
    }

    private static Dialog dialog;

    private PrometCameraSheet() {
    }

    static boolean open() {
        return dialog != null;
    }

    static void close() {
        Dialog d = dialog;
        dialog = null;
        try {
            if (d != null) d.dismiss();
        } catch (Throwable ignored) { // its screen is gone already
        }
    }

    /** One view of each mast ahead: the one most likely to show the road. */
    static List<PrometRoadCams.Cam> masts(List<PrometRoadCams.Cam> cams, double along) {
        Map<String, PrometRoadCams.Cam> best = new LinkedHashMap<>();
        for (PrometRoadCams.Cam c : cams) {
            if (c.along < along) continue;
            PrometRoadCams.Cam had = best.get(c.item.group);
            if (had == null || c.doubt < had.doubt) best.put(c.item.group, c);
        }
        return new ArrayList<>(best.values());
    }

    /** The list's content. */
    static List<Row> rows(PrometCameraWatch.Trip trip, String troubled, String all) {
        List<Row> out = new ArrayList<>();
        for (PrometTrouble t : trip.troubles) {
            if (!t.matters() || t.along <= trip.along) continue;
            List<PrometRoadCams.Cam> views = PrometRoadCams.forTrouble(t, trip.cams);
            if (views.isEmpty()) continue;
            if (out.isEmpty()) out.add(new Row(troubled, null, null));
            out.add(new Row(null, views.get(0), t));
        }
        boolean split = !out.isEmpty();
        List<PrometRoadCams.Cam> masts = masts(trip.cams, trip.along);
        if (split && !masts.isEmpty()) out.add(new Row(all, null, null));
        for (PrometRoadCams.Cam c : masts) out.add(new Row(null, c, null));
        return out;
    }

    static void show(Activity a, PrometCameraWatch.Trip trip) {
        close();
        try {
            boolean night = DriveUi.isNight(a);
            final Dialog d = new Dialog(a, night ? android.R.style.Theme_DeviceDefault_NoActionBar
                    : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
            d.requestWindowFeature(Window.FEATURE_NO_TITLE);
            Rows rows = new Rows(a, night, trip);
            LinearLayout page = new LinearLayout(a);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setFitsSystemWindows(true);
            page.setBackgroundColor(night ? 0xFF16181D : 0xFFFFFFFF);
            int side = DriveUi.dp(a, 16);

            LinearLayout head = new LinearLayout(a);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(side, 0, 0, 0);
            head.addView(rows.text(Tr.t("Cameras on this route"), 20, true, DriveUi.textPrimary(night)),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            // the usual day accent is too pale for text on white
            TextView close = rows.text(Tr.t("Close"), 16, false, night ? DriveUi.WAZE_BLUE_NIGHT : 0xFF0069C0);
            close.setGravity(Gravity.CENTER);
            close.setPadding(side, 0, side, 0);
            close.setMinHeight(DriveUi.dp(a, 56));
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                }
            });
            head.addView(close);
            page.addView(head);

            ListView list = new ListView(a);
            list.setDivider(new ColorDrawable(0));
            list.setDividerHeight(0);
            list.setSelector(new ColorDrawable(0));
            TextView credit = rows.text(Promet.CREDIT, 13, false, DriveUi.textMuted(night));
            credit.setPadding(side, side, side, side);
            list.addFooterView(credit, null, false);
            list.setAdapter(rows);
            list.setOnItemClickListener(rows);
            list.setOnScrollListener(rows);
            rows.list = list;
            page.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

            d.setContentView(page);
            d.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(android.content.DialogInterface gone) {
                    if (dialog == d) dialog = null; // nothing is fetched after this
                }
            });
            dialog = d;
            d.show();
            list.post(rows.loadVisible);
        } catch (Throwable t) {
            close();
            Drive.log("cameras: no list: " + t);
        }
    }

    private static final class Rows extends BaseAdapter implements AdapterView.OnItemClickListener,
            AbsListView.OnScrollListener {
        private final Activity a;
        private final boolean night;
        private final PrometCameraWatch.Trip trip;
        private final List<Row> rows;
        private final LinkedHashMap<String, PrometCameras.Picture> pictures = new LinkedHashMap<>(16, 0.75f, true);
        private final Set<String> asked = new HashSet<>();
        /** Cameras without a good picture, and when that was. */
        private final Map<String, Long> none = new HashMap<>();
        private int opened = -1;
        private volatile Set<String> visible = new HashSet<>();
        ListView list;

        final Runnable loadVisible = new Runnable() {
            @Override
            public void run() {
                load();
            }
        };

        Rows(Activity a, boolean night, PrometCameraWatch.Trip trip) {
            this.a = a;
            this.night = night;
            this.trip = trip;
            rows = rows(trip, Tr.t("At jams and closures"), Tr.t("All, in driving order"));
        }

        TextView text(String s, float sp, boolean bold, int color) {
            TextView t = new TextView(a);
            t.setText(s);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            t.setTextColor(color);
            if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
            return t;
        }

        // region pictures

        @Override
        public void onScrollStateChanged(AbsListView view, int state) {
            if (state == SCROLL_STATE_IDLE) load();
        }

        @Override
        public void onScroll(AbsListView view, int first, int count, int total) {
            Set<String> now = new HashSet<>();
            for (int i = first; i < first + count && i < rows.size(); i++) {
                if (rows.get(i).cam != null) now.add(rows.get(i).cam.item.id);
            }
            visible = now;
        }

        private void load() {
            if (dialog == null) return;
            long now = SystemClock.elapsedRealtime();
            for (int i = list.getFirstVisiblePosition(); i <= list.getLastVisiblePosition(); i++) {
                if (i < 0 || i >= rows.size() || rows.get(i).cam == null) continue;
                PrometItem camera = rows.get(i).cam.item;
                PrometCameras.Picture has = pictures.get(camera.id);
                Long failed = none.get(camera.id);
                if (has != null && now - has.fetchedAt < PrometCameraWatch.RENEW_MS) continue;
                if (failed != null && now - failed < 60_000 || !asked.add(camera.id)) continue;
                Ask ask = new Ask(camera.id);
                PrometCameras.load(camera, 1280, ask, ask);
            }
        }

        /** One picture asked for; given up when its row has left the screen before its turn came. */
        private final class Ask implements PrometCameras.Wanted, PrometCameras.Got {
            private final String camera;
            private volatile boolean skipped;

            Ask(String camera) {
                this.camera = camera;
            }

            @Override
            public boolean wanted() {
                skipped = !visible.contains(camera);
                return !skipped;
            }

            @Override
            public void picture(PrometCameras.Picture p) {
                asked.remove(camera);
                if (dialog == null) return;
                if (skipped) {
                    if (visible.contains(camera)) load(); // it came back meanwhile
                    return;
                }
                if (p == null) {
                    none.put(camera, SystemClock.elapsedRealtime());
                } else {
                    none.remove(camera);
                    pictures.put(camera, p);
                    while (pictures.size() > KEPT) pictures.remove(pictures.keySet().iterator().next());
                }
                notifyDataSetChanged();
            }
        }

        // endregion

        @Override
        public void onItemClick(AdapterView<?> parent, View view, int at, long id) {
            if (at < 0 || at >= rows.size() || rows.get(at).cam == null) return;
            opened = opened == at ? -1 : at;
            notifyDataSetChanged();
            list.post(loadVisible);
        }

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int at) {
            return rows.get(at);
        }

        @Override
        public long getItemId(int at) {
            return at;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int at) {
            return rows.get(at).cam != null;
        }

        @Override
        public View getView(int at, View old, ViewGroup parent) {
            Row row = rows.get(at);
            int side = DriveUi.dp(a, 16), gap = DriveUi.dp(a, 8);
            if (row.cam == null) {
                TextView heading = text(row.heading, 16, true, DriveUi.textPrimary(night));
                heading.setPadding(side, side + gap, side, gap);
                return heading;
            }
            boolean wide = at == opened;
            LinearLayout box = new LinearLayout(a);
            box.setOrientation(wide ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            box.setGravity(wide ? Gravity.TOP : Gravity.CENTER_VERTICAL);
            box.setPadding(side, gap, side, gap);

            PrometCameras.Picture p = pictures.get(row.cam.item.id);
            ImageView image = new ImageView(a);
            GradientDrawable plate = new GradientDrawable();
            plate.setColor(DriveUi.cardSurface(night));
            plate.setCornerRadius(DriveUi.dp(a, 8));
            image.setBackground(plate);
            // at full size round corners would cut the camera's name and time
            image.setClipToOutline(!wide);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int w = wide ? Math.max(1, parent.getWidth() - 2 * side) : DriveUi.dp(a, 128);
            int h = p != null && wide ? w * p.bitmap.getHeight() / p.bitmap.getWidth() : w * 3 / 4;
            if (p != null) image.setImageBitmap(p.bitmap);
            box.addView(image, new LinearLayout.LayoutParams(w, h));

            LinearLayout words = new LinearLayout(a);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(wide ? 0 : side, wide ? gap : 0, 0, 0);
            double ahead = row.cam.along - trip.along;
            if (row.trouble != null) {
                words.addView(text(PrometCameraWords.ahead(row.trouble, row.trouble.along - trip.along), 16, true,
                        DriveUi.textPrimary(night)));
                words.addView(text(PrometCameraWords.place(new PrometCameraWatch.Shot(PrometCameraWatch.AHEAD, row.trouble,
                        row.cam)), 13, false, DriveUi.textPrimary(night)));
            } else {
                words.addView(text(PrometCameraWords.upcoming(row.cam, ahead), 16, false, DriveUi.textPrimary(night)));
            }
            String state = p != null ? PrometCameraWords.age(p.takenAt, System.currentTimeMillis())
                    : none.containsKey(row.cam.item.id) ? Tr.t("No fresh picture") : Tr.t("Loading picture…");
            if (!state.isEmpty()) words.addView(text(state, 13, false, DriveUi.textMuted(night)));
            box.addView(words, new LinearLayout.LayoutParams(wide ? ViewGroup.LayoutParams.MATCH_PARENT : 0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, wide ? 0 : 1));
            return box;
        }
    }
}
