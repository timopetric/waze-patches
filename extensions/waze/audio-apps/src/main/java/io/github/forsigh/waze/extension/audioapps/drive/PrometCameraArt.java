package io.github.forsigh.waze.extension.audioapps.drive;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.List;

/**
 * Draws a camera picture with its few words: the card on the phone's map, and the picture for the car's
 * own card. The picture is never cropped, its top strip carries the camera's name and time. Only
 * android.graphics, so it can be drawn off a device too.
 */
final class PrometCameraArt {
    /** What the card says. Texts are ready to show, any may be empty. */
    static final class Model {
        Bitmap picture;
        /** What is ahead: "Čez 6 km zastoj, +12 min". */
        String title = "";
        /** What the picture shows: "Vransko, 800 m pred zastojem". */
        String place = "";
        /** The same without the name, which the picture's own strip carries: "800 m pred zastojem". */
        String where = "";
        /** How old it is: "slika pred 2 min". */
        String age = "";
        String credit = "";
        boolean night;
    }

    private static final float TITLE = 16, TEXT = 13, SMALL = 9.5f, CAR_TITLE = 18;
    /** The card's own edge above the picture: its round corners would cut the camera's name and time. */
    private static final float EDGE = 8, RADIUS = 12;
    private static final int SCRIM = 0xCC000000, ON_PICTURE = 0xFFFFFFFF;

    private final float dp;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF r = new RectF();

    PrometCameraArt(float density) {
        dp = density;
    }

    int height(Model m, int width) {
        float inner = width - 20 * dp;
        float text = (EDGE + 8) * dp + lines(m.title, true, TITLE, inner, 2).size() * 20 * dp
                + lines(m.place, false, TEXT, inner, 2).size() * 17 * dp
                + 3 * dp + lines(m.credit, false, SMALL, inner, 2).size() * 12 * dp + 8 * dp;
        return Math.round(pictureHeight(m, width) + text);
    }

    private static float pictureHeight(Model m, float width) {
        return m.picture == null ? 0 : width * m.picture.getHeight() / m.picture.getWidth();
    }

    void draw(Canvas c, Model m, int width, int height) {
        r.set(0, 0, width, height);
        p.setStyle(Paint.Style.FILL);
        p.setColor(DriveUi.cardSurface(m.night));
        c.drawRoundRect(r, RADIUS * dp, RADIUS * dp, p);
        float top = EDGE * dp, pic = top + pictureHeight(m, width);
        if (m.picture != null) {
            r.set(0, top, width, pic);
            c.drawBitmap(m.picture, null, r, p);
            chip(c, m.age, 8 * dp, pic - 8 * dp, 13);
            cross(c, width - 8 * dp - 13 * dp, pic - 8 * dp - 13 * dp);
        }
        // a hairline, or the card would melt into the map at night
        r.set(dp / 2, dp / 2, width - dp / 2, height - dp / 2);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(dp);
        p.setColor(m.night ? 0x40FFFFFF : 0x26000000);
        c.drawRoundRect(r, RADIUS * dp, RADIUS * dp, p);
        p.setStyle(Paint.Style.FILL);
        float x = 10 * dp, inner = width - 20 * dp, y = pic + 8 * dp;
        y = paragraph(c, lines(m.title, true, TITLE, inner, 2), x, y, true, TITLE, 20, DriveUi.textPrimary(m.night));
        y = paragraph(c, lines(m.place, false, TEXT, inner, 2), x, y, false, TEXT, 17, DriveUi.textPrimary(m.night));
        paragraph(c, lines(m.credit, false, SMALL, inner, 2), x, y + 3 * dp, false, SMALL, 12,
                DriveUi.textMuted(m.night));
    }

    /**
     * The picture for the car's junction slot: the words sit on its lower edge, since the car screen
     * shows nothing of ours around it.
     */
    void drawForCar(Canvas c, Model m, int width, int height) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF000000);
        r.set(0, 0, width, height);
        c.drawRect(r, p);
        float scale = Math.min(width / (float) m.picture.getWidth(), height / (float) m.picture.getHeight());
        float w = m.picture.getWidth() * scale, h = m.picture.getHeight() * scale;
        r.set((width - w) / 2, 0, (width + w) / 2, h);
        c.drawBitmap(m.picture, null, r, p);
        float inner = width - 16 * dp;
        List<String> place = lines(m.where, true, CAR_TITLE, inner, 2);
        String small = m.age.isEmpty() ? m.credit : m.age + ". " + m.credit;
        List<String> credit = lines(small, false, SMALL, inner, 2);
        float text = place.size() * 22 * dp + credit.size() * 12 * dp + 10 * dp;
        p.setColor(SCRIM);
        r.set(0, height - text, width, height);
        c.drawRect(r, p);
        float y = paragraph(c, place, 8 * dp, height - text + 4 * dp, true, CAR_TITLE, 22, ON_PICTURE);
        paragraph(c, credit, 8 * dp, y, false, SMALL, 12, ON_PICTURE);
    }

    /** Words on the picture, on a dark plate: readable over snow and headlights. */
    private void chip(Canvas c, String text, float left, float bottom, float size) {
        if (text.isEmpty()) return;
        font(false, size);
        float w = p.measureText(text) + 16 * dp;
        r.set(left, bottom - 26 * dp, left + w, bottom);
        p.setColor(SCRIM);
        c.drawRoundRect(r, 8 * dp, 8 * dp, p);
        p.setColor(ON_PICTURE);
        c.drawText(text, left + 8 * dp, bottom - 8.5f * dp, p);
    }

    /** A tap anywhere closes the card; the cross says so. */
    private void cross(Canvas c, float x, float y) {
        p.setColor(SCRIM);
        c.drawCircle(x, y, 13 * dp, p);
        p.setColor(ON_PICTURE);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(2 * dp);
        c.drawLine(x - 4.5f * dp, y - 4.5f * dp, x + 4.5f * dp, y + 4.5f * dp, p);
        c.drawLine(x - 4.5f * dp, y + 4.5f * dp, x + 4.5f * dp, y - 4.5f * dp, p);
        p.setStyle(Paint.Style.FILL);
    }

    private float paragraph(Canvas c, List<String> lines, float x, float y, boolean bold, float size, float step,
                            int color) {
        font(bold, size);
        p.setColor(color);
        for (String line : lines) {
            c.drawText(line, x, y + step * 0.76f * dp, p);
            y += step * dp;
        }
        return y;
    }

    private void font(boolean bold, float size) {
        p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        p.setTextSize(size * dp);
    }

    /** Whole words to the line; what does not fit in the last one ends in "…". */
    private List<String> lines(String text, boolean bold, float size, float width, int max) {
        List<String> out = new ArrayList<>();
        if (text.isEmpty()) return out;
        font(bold, size);
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String longer = line.length() == 0 ? word : line + " " + word;
            if (line.length() == 0 || p.measureText(longer) <= width || out.size() == max - 1) {
                line.setLength(0);
                line.append(longer);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        String last = line.toString();
        if (p.measureText(last) > width) {
            while (last.length() > 1 && p.measureText(last + "…") > width) last = last.substring(0, last.length() - 1);
            last = last.trim() + "…";
        }
        out.add(last);
        return out;
    }
}
