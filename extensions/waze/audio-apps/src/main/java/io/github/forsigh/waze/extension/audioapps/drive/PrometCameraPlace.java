package io.github.forsigh.waze.extension.audioapps.drive;

/**
 * Where the camera card may sit on Waze's phone map, and when it may be there at all. It keeps clear of
 * the turn banner, the car with the road just before it, the speedometer, the buttons and anything Waze
 * pops up; when nothing is left, there is no card. Pixels in, pixels out. Pure Java.
 */
final class PrometCameraPlace {
    /** Card widths tried, dp: the picture must stay readable. */
    private static final int[] LARGE = {264, 248, 232, 216, 200, 184, 176}, SMALL = {184, 168, 152};

    private PrometCameraPlace() {
    }

    /** The card's height for a width, both in pixels. */
    interface Height {
        int of(int width);
    }

    /**
     * {left, top, width, height} or null.
     *
     * @param banner    the turn banner {left, top, right, bottom}, or null
     * @param obstacles other views to keep clear of, same form
     * @param right     the driver's side for cards
     */
    static int[] find(int w, int h, int insetTop, int insetLeft, int insetRight, float dp, boolean right,
                      boolean small, int[] banner, int[][] obstacles, Height height) {
        boolean landscape = w > h;
        int gap = Math.round(8 * dp);
        // a banner over the whole width pushes the card down, one in a corner leaves the other side free
        boolean across = banner != null && banner[2] - banner[0] > w * 0.7f;
        int mapLeft = banner != null && !across && banner[0] < w / 4 ? banner[2] : 0;
        for (int width : small ? SMALL : LARGE) {
            int cw = Math.round(width * dp), ch = height.of(cw);
            if (!landscape && cw > w * 0.66f) continue;
            for (int side = 0; side < 2; side++) {
                boolean onRight = (side == 0) == right;
                int left = onRight ? w - gap - insetRight - cw : gap + insetLeft;
                int top = insetTop + gap;
                if (banner != null && left < banner[2] + gap && left + cw + gap > banner[0]) {
                    top = Math.max(top, banner[3] + gap);
                } else if (banner == null) {
                    top += Math.round(56 * dp); // Waze's own buttons in the corners
                }
                top = below(obstacles, left, top, cw, ch, gap, h / 3);
                int bottom = landscape ? h - Math.round(56 * dp) : Math.round(h * 0.56f);
                if (top + ch > bottom) continue;
                if (hits(obstacles, left, top, cw, ch, gap)) continue;
                // the car stands in the middle of the free map, its road goes up from there
                int car = (mapLeft + w) / 2, half = Math.round(48 * dp);
                if (landscape && left < car + half && left + cw > car - half) continue;
                return new int[] {left, top, cw, ch};
            }
        }
        return null;
    }

    /** Moves the top under the small things in the upper part of the screen. */
    private static int below(int[][] obstacles, int left, int top, int w, int h, int gap, int limit) {
        for (int again = 0; again < 3; again++) {
            for (int[] o : obstacles) {
                if (o[3] <= limit && hit(o, left, top, w, h, gap)) top = o[3] + gap;
            }
        }
        return top;
    }

    static boolean hits(int[][] obstacles, int left, int top, int w, int h, int gap) {
        for (int[] o : obstacles) {
            if (hit(o, left, top, w, h, gap)) return true;
        }
        return false;
    }

    private static boolean hit(int[] o, int left, int top, int w, int h, int gap) {
        return o[2] > o[0] && o[3] > o[1] && left < o[2] + gap && left + w + gap > o[0]
                && top < o[3] + gap && top + h + gap > o[1];
    }

    /**
     * Metres in Waze's banner text ("350 m", "1,2 km", "0.5 mi", "800 ft"), or -1. Waze writes a
     * no-break space and the language's own decimal mark.
     */
    static double metres(String text) {
        if (text == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(?:[.,]\\d+)?)[\\s\\u00a0\\u202f]*(km|m|mi|ft|yd)\\b")
                .matcher(text.toLowerCase(java.util.Locale.ROOT));
        if (!m.find()) return -1;
        double v = Double.parseDouble(m.group(1).replace(',', '.'));
        switch (m.group(2)) {
            case "km":
                return v * 1000;
            case "mi":
                return v * 1609;
            case "ft":
                return v * 0.305;
            case "yd":
                return v * 0.914;
            default:
                return v;
        }
    }

    /** Room enough before the next turn: twenty seconds, never under 300 m. An unknown distance does not stop the card. */
    static boolean turnFar(double metresToTurn, float speedMs) {
        return metresToTurn < 0 || metresToTurn >= Math.max(300, 20 * (Float.isNaN(speedMs) ? 0 : speedMs));
    }
}
