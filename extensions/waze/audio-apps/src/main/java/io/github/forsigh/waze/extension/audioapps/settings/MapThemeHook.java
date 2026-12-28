package io.github.forsigh.waze.extension.audioapps.settings;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;

/**
 * Rewrites Waze's skin palettes at runtime from the theme picked in Forsigh Patches.
 *
 * <p>The build-time Theme row sets the theme a slot starts with; {@code map_day} / {@code map_night}
 * in the settings store hold what was picked since. {@link #onSkinsReady} writes the skins at every
 * start from the originals in the APK, so a change needs the restart the panel already offers. The
 * {@code loadSkinJNI} bridge and the extractor's copy loop call here too, for skins read or unpacked
 * at any other time.
 *
 * <p>Every substitution matches only stock values, so it is idempotent: an already-themed buffer
 * passes through untouched, and a future Waze build that renames a stock value simply degrades that
 * key to stock instead of crashing.
 *
 * <p>The two Google Maps themes are not palette substitutions: they keep Waze's skin text as shipped
 * and append one marked block of nil-guarded {@code Colors.Group.key} overrides and road widths,
 * which is cut off again before any other theme (or Stock) is applied. The idea of a Google Maps
 * skin and a few of its colours come from aaayd/waze-patches (GPLv3, see CREDITS.md).
 */
public final class MapThemeHook {

    public static final String KEY_DAY = "map_day";
    public static final String KEY_NIGHT = "map_night";
    public static final String STOCK = "Stock";

    private static final Map<String, Map<String, String>> THEMES = new LinkedHashMap<>();
    private static final Map<String, String> STOCK_NIGHT = new HashMap<>();
    private static final Map<String, String> STOCK_NIGHT_EDITOR = new HashMap<>();
    private static final Map<String, String> STOCK_DAY = new HashMap<>();
    private static final Map<String, String> STOCK_DAY_EDITOR = new HashMap<>();
    private static final Map<String, List<String[]>> PAIRS = new HashMap<>();

    private static void put(Map<String, String> map, String key, String value) {
        map.put(key, value);
    }

    /** Flat alternating key/value list, so the table stays one line per theme. */
    private static void put(Map<String, Map<String, String>> ignored, String name, String[] flat) {
        LinkedHashMap<String, String> theme = new LinkedHashMap<>();
        for (int i = 0; i + 1 < flat.length; i += 2) {
            theme.put(flat[i], flat[i + 1]);
        }
        THEMES.put(name, theme);
    }

    static {
        put(STOCK_NIGHT, "map_background", "272E3A");
        put(STOCK_NIGHT, "freeways", "799ABA");
        put(STOCK_NIGHT, "primary", "54718C");
        put(STOCK_NIGHT, "secondary", "3F5871");
        put(STOCK_NIGHT, "highways", "3F5871");
        put(STOCK_NIGHT, "street", "3F5871");

        put(STOCK_NIGHT_EDITOR, "map_background", "272E3A");
        put(STOCK_NIGHT_EDITOR, "freeways", "8F5D9F");
        put(STOCK_NIGHT_EDITOR, "primary", "1987AB");
        put(STOCK_NIGHT_EDITOR, "secondary", "0B7039");
        put(STOCK_NIGHT_EDITOR, "highways", "9C9B35");
        put(STOCK_NIGHT_EDITOR, "street", "3F5871");

        put(STOCK_DAY, "map_background", "FAFCFA");
        put(STOCK_DAY, "freeways", "8D949B");
        put(STOCK_DAY, "primary", "A6ADB3");
        put(STOCK_DAY, "secondary", "C6CBCF");
        put(STOCK_DAY, "highways", "BABFC4");
        put(STOCK_DAY, "street", "D2D7DB");

        put(STOCK_DAY_EDITOR, "map_background", "FAFCFA");
        put(STOCK_DAY_EDITOR, "freeways", "CA9DFA");
        put(STOCK_DAY_EDITOR, "primary", "33CCFF");
        put(STOCK_DAY_EDITOR, "secondary", "71EB96");
        put(STOCK_DAY_EDITOR, "highways", "FDEC7B");
        put(STOCK_DAY_EDITOR, "street", "D2D7DB");
    }

    private static final String GOOGLE_DAY = "Google Maps";
    private static final String GOOGLE_NIGHT = "Google Maps Night";

    /** Starts the appended block: everything from here to the end of a skin is ours. */
    private static final String BLOCK_MARK = "\n-- forsigh:google-maps\n";

    /**
     * Road classes the editor skins colour their own way: a Google theme leaves those colours alone
     * there and sets only the road names, which have to match its canvas.
     */
    private static final String EDITOR_ROADS = " Freeways Highways Primary Secondary Street Ramps Exit ";

    private static final String FILL = "light_fill medium_fill strong_fill";
    private static final String STROKE = "light_stroke medium_stroke strong_stroke";
    private static final String LABEL = "light_label medium_label strong_label";
    // "Highways" is Waze's name for main town streets.
    private static final String MID_ROADS = "Secondary Highways Ramps Exit";
    private static final String SMALL_ROADS = "Street Alleys Parking Pedestrian Private Trails4X4";
    private static final String PATHS = "Trails Walkway";
    private static final String WATER = "Rivers Lakes Sea";
    private static final String ROUTE = "Navigation RoutePreviewSelected";
    private static final String OTHER_ROUTES = "RoutePreviewUnselected RouteDetour";
    private static final String DRIVEN = "RouteSnail ViaSnail";

    /**
     * {groups, keys, day colour, night colour}. A key one mode's skin lacks is skipped by its guard.
     *
     * <p>Measured on Google Maps pictures from 2026: by day its navigation view (slate roads on
     * off-white, indigo route), at night navigation on the phone and on Android Auto (navy land, teal
     * parks, cyan route). Where Google has no counterpart, or its colour could not be read while
     * driving, the value is our own: the steps between road classes, label edges, alternative routes
     * at night, and the night traffic greens, which are dimmed so that the route stands out.
     */
    private static final String[][] GOOGLE = {
        {"General", "map_background", "F6F7F2", "1F3D59"},
        {"General", "labels_bgcolor", "FFFFFF", "0B1F31"},
        {"General", "map_selection_color", "4E22FB", "1CDCF4"},
        {"Defaults", "fill", "AFB8C9", "4F6690"},
        {"Defaults", "strokes", "99A6B9", "0B1F31"},
        {"Defaults", "labels", "4D5D6F", "E3EBEF"},
        {"Defaults", "labels_bgcolor", "FFFFFF", "0B1F31"},
        // Near, then far.
        {"Freeways", "strong_fill", "8A97AC", "8D9FB6"},
        {"Freeways", "medium_fill light_fill", "9BB0CB", "B0C1D1"},
        {"Primary", FILL, "99A6B9", "6E84B6"},
        {MID_ROADS, FILL, "A4B0C0", "657AAC"},
        {SMALL_ROADS, "strong_fill", "AFB8C9", "4F6690"},
        {SMALL_ROADS, "medium_fill light_fill", "BCC5D3", "455A7D"},
        {"Freeways Primary " + MID_ROADS + " " + SMALL_ROADS, STROKE, "99A6B9", "0B1F31"},
        {"Freeways Primary Secondary Highways " + SMALL_ROADS + " " + PATHS, LABEL, "4D5D6F", "E3EBEF"},
        {"Railroads", FILL + " " + STROKE, "B9C3CE", "4A6178"},
        {PATHS, FILL + " " + STROKE, "90D7BA", "2A6B6A"},
        {"Ferry", STROKE + " " + LABEL, "0A8699", "8AB4F8"},
        {"Cities", "light_fill strong_fill", "F8F7F7", "1F3D59"},
        {"Cities", LABEL, "303034", "F8FFFF"},
        {"Stations ParkingLots", "light_fill strong_fill", "E8E9ED", "27405F"},
        {"Stations", "strong_label", "5D7087", "A9B5C3"},
        {"ParkingLotsPins", "light_fill strong_fill", "CBD9E6", "3B5B7C"},
        {"Parks", "light_fill strong_fill", "C7F3C2", "005E72"},
        {"Parks", "strong_label", "0F6B49", "9CC0B2"},
        {WATER, "strong_fill", "90DAEE", "00173B"},
        {WATER, "strong_label", "0A7285", "8AB4F8"},
        {"AdPinBusinessName", "labels_color", "5D7087", "A9B5C3"},
        {"AdPinBusinessName", "labels_outline_color", "FFFFFF", "0B1F31"},
        {ROUTE, "fill", "4E22FB", "1CDCF4"},
        {ROUTE, "stroke", "2B3074", "00657D"},
        {"Navigation", "labelBg", "3826F4", "00657D"},
        {"Navigation", "label", "FFFFFF", "FFFFFF"},
        {OTHER_ROUTES, "fill", "B7C7FB", "6E8FC7"},
        {OTHER_ROUTES, "stroke", "3837F5", "0B2A52"},
        {"RouteDetour", "label", "303034", "F8FFFF"},
        {"RouteDetour", "labelBg", "C7D9FF", "0B1F31"},
        {DRIVEN, "fill", "CCCBD0", "4A7C8C"},
        {DRIVEN, "stroke", "BFC0C3", "123A4A"},
        {"StopPoint", "fill stroke labelBg", "EA4335", "EA4335"},
        {"StopPoint", "label", "FFFFFF", "FFFFFF"},
        // Drawn only as the free-flowing roads of the Google Maps traffic patch.
        {"AltGreenSelected", "fill", "16E098", "0F9A69"},
        {"AltGreenSelected", "stroke", "049C65", "053F31"},
    };

    /**
     * {key, day colours, night colours} of the traffic lists in {@code Colors.General}: light,
     * moderate, heavy, standstill, unused, closed road. The closed road stays Waze's by day; at night
     * Waze's dark red cannot be told from a side street.
     */
    private static final String[][] GOOGLE_TRAFFIC = {
        {"traffic_nav_route_colors", "FFCF43 FD9F2E F24E42 D52E28 D52E28", "FFB13D FD9F2E FF6A5C F24E42 F24E42 FFB4AB"},
        {"traffic_nav_arrow_colors", "CCA636 CA7F25 C23E35 AA2520 AA2520", "CC8E31 CA7F25 CC554A C23E35 C23E35"},
        {"traffic_route_colors", "FFCF43 FD9F2E F24E42 D52E28 D52E28", "BF852E BE7722 BF5045 B63A32 B63A32 FFB4AB"},
        {"traffic_arrow_colors", "CCA636 CA7F25 C23E35 AA2520 AA2520", "996A25 985F1C 994037 912F28 912F28"},
        {"traffic_unselected_route_colors", "E8CD96 F7DBB6 EE9695 EE9695 EE9695", "8B7B5A 94836D 8F5A59 8F5A59 8F5A59 FFB4AB"},
    };

    /**
     * {map categories, edge width, zoom and width pairs}: wide flat roads with side streets close to
     * the main roads, a route with a thin edge, and, close in, Google traffic narrower than its road.
     * The zoom is Waze's: 6 is closest. Widths between two zooms are read off the line between them.
     */
    private static final String[][] GOOGLE_WIDTHS = {
        {"Freeways", "0", "6,22, 20,11, 30,8, 60,6.5, 80,5, 300,3.5, 4000,2.6, 9000,3"},
        {"Primary", "0", "6,20, 20,10, 30,7, 60,5, 150,3.2, 600,2.3, 5000,1.8, 9000,1"},
        {"Secondary", "0", "6,18, 20,9, 30,6, 60,4, 150,2.6, 300,2, 5000,1"},
        {"Highways", "0", "6,18, 20,8.5, 30,5.5, 60,3.5, 150,2, 320,1"},
        {"Ramps", "0", "6,14, 20,7, 40,4.5, 90,2.5, 240,1.5"},
        {"Streets", "0", "6,16, 20,7, 40,3.5, 60,2.2, 80,1.2"},
        {"Private,Parking,Alleys", "0", "6,9, 20,3.5, 55,1.2"},
        {"Navigation,Route Detour,Route Snail,Via Snail,Stop Point", "1.5", "6,16, 20,11.5, 100,8.5, 9000,6.5"},
        // The white turn arrow on the route: as wide as the route, so its dark edge covers the route's.
        {"Navigation Arrow", "5", "6,16, 20,11.5, 120,8.5"},
        {"Route Preview Selected", "1.5", "6,9, 9000,7"},
        {"Route Preview Unselected", "1.5", "6,7, 9000,5.5"},
        {"Alt Green Selected", "1", "6,6.5, 9000,5.5"},
    };

    /**
     * Sets the widths once the structure file has filled its tables. It only changes numbers that are
     * there, and {@link #STRUCTURE_LINE} runs it guarded, so a structure it does not fit stays Waze's.
     */
    private static final String WIDTH_FUNCTION =
            "local function width(names, edge, line)\n"
            + "  for name in names:gmatch('[^,]+') do\n"
            + "    for _, z in pairs(_categories[name] or {}) do\n"
            + "      if type(z) == 'table' and z._type == 'zoom' then\n"
            + "        local at, w = math.max(line[1], z._zoomValue), line[#line]\n"
            + "        for i = 1, #line - 3, 2 do\n"
            + "          if at >= line[i] and at <= line[i + 2] then\n"
            + "            w = line[i + 1] + (line[i + 3] - line[i + 1]) * (at - line[i]) / (line[i + 2] - line[i])\n"
            + "          end\n"
            + "        end\n"
            + "        z.thickness, z.border_width = w, edge\n"
            + "      end\n"
            + "    end\n"
            + "  end\n"
            + "end\n";

    /** The turn arrow's edge, in the colour painted into its head (nav_arrow_head.png). */
    private static final String ARROW_EDGE =
            "  for _, z in pairs(_categories['Navigation Arrow'] or {}) do\n"
            + "    if type(z) == 'table' and z.border_color then z.border_color = rgb(0x202124) end\n"
            + "  end\n";

    /** Appended to the structure file, which loads after the skin that defines the function. */
    private static final String STRUCTURE_LINE = "\nif forsighWidths then pcall(forsighWidths) forsighWidths = nil end\n";

    static {
        Map<String, Map<String, String>> map = null;
            put(map, "AMOLED", new String[]{"map_background", "000000"});
            put(map, "AMOLED Pop", new String[]{"map_background", "000000", "freeways", "8BB1D6", "primary", "6182A1", "secondary", "486582", "highways", "486582", "street", "486582"});
            put(map, "AMOLED Carbon", new String[]{"map_background", "000000", "freeways", "ECEFF2", "primary", "B4BAC0", "secondary", "6E757C", "highways", "6E757C", "street", "6E757C"});
            put(map, "AMOLED Purple", new String[]{"map_background", "000000", "freeways", "CA9DFA", "primary", "A173E8", "secondary", "6F4CC0", "highways", "6F4CC0", "street", "6F4CC0"});
            put(map, "AMOLED Emerald", new String[]{"map_background", "000000", "freeways", "7DE3A0", "primary", "4CC47A", "secondary", "2F9A55", "highways", "2F9A55", "street", "2F9A55"});
            put(map, "AMOLED Blue", new String[]{"map_background", "000000", "freeways", "9CC8FF", "primary", "6AA4F0", "secondary", "4A7DC8", "highways", "4A7DC8", "street", "4A7DC8"});
            put(map, "AMOLED Amber", new String[]{"map_background", "000000", "freeways", "E9B85E", "primary", "C8923F", "secondary", "9A7030", "highways", "9A7030", "street", "9A7030"});
            put(map, "AMOLED Lilac", new String[]{"map_background", "000000", "freeways", "F0D9FF", "primary", "D3B0FF", "secondary", "A683E8", "highways", "A683E8", "street", "A683E8"});
            put(map, "AMOLED Mint", new String[]{"map_background", "000000", "freeways", "C8FFE0", "primary", "9AF0C0", "secondary", "6FC79A", "highways", "6FC79A", "street", "6FC79A"});
            put(map, "AMOLED Ice", new String[]{"map_background", "000000", "freeways", "D6ECFF", "primary", "A9CDFF", "secondary", "7FA8E0", "highways", "7FA8E0", "street", "7FA8E0"});
            put(map, "AMOLED Peach", new String[]{"map_background", "000000", "freeways", "FFD9C2", "primary", "FFB894", "secondary", "D98F6B", "highways", "D98F6B", "street", "D98F6B"});
            put(map, "AMOLED Rose", new String[]{"map_background", "000000", "freeways", "FFD6E6", "primary", "FFA3C6", "secondary", "D96E9B", "highways", "D96E9B", "street", "D96E9B"});
            put(map, "AMOLED Copper", new String[]{"map_background", "000000", "freeways", "FFDCB8", "primary", "E8A063", "secondary", "C0824E", "highways", "C0824E", "street", "C0824E"});
            put(map, "AMOLED Lime", new String[]{"map_background", "000000", "freeways", "EBFFC2", "primary", "C2EE72", "secondary", "86B838", "highways", "86B838", "street", "86B838"});
            put(map, "AMOLED Sand", new String[]{"map_background", "000000", "freeways", "FFF0D6", "primary", "E2C89A", "secondary", "B99A63", "highways", "B99A63", "street", "B99A63"});
            put(map, "AMOLED Steel", new String[]{"map_background", "000000", "freeways", "E4F0FF", "primary", "B4C8DE", "secondary", "849CB6", "highways", "849CB6", "street", "849CB6"});
            put(map, "Dark Purple", new String[]{"map_background", "272E3A", "freeways", "B18CFF", "primary", "8E63E8", "secondary", "6A47B8", "highways", "6A47B8", "street", "6A47B8"});
            put(map, "Dark Emerald", new String[]{"map_background", "272E3A", "freeways", "6FD695", "primary", "3FB868", "secondary", "2A8148", "highways", "2A8148", "street", "2A8148"});
            put(map, "Dark Blue", new String[]{"map_background", "272E3A", "freeways", "6FA8F5", "primary", "4A7FD4", "secondary", "3560A8", "highways", "3560A8", "street", "3560A8"});
            put(map, "Dark Amber", new String[]{"map_background", "272E3A", "freeways", "E0A94F", "primary", "C08737", "secondary", "8F6426", "highways", "8F6426", "street", "8F6426"});
            put(map, "Paper", new String[]{"map_background", "F5EFE2", "freeways", "8A6B42", "primary", "A5865B", "secondary", "C0AF92", "highways", "C0AF92", "street", "C0AF92"});
            put(map, "Lavender", new String[]{"map_background", "F3F0FA", "freeways", "7E5BD0", "primary", "9B7BDD", "secondary", "BCA6EA", "highways", "BCA6EA", "street", "BCA6EA"});
            put(map, "Mint", new String[]{"map_background", "EFF6F0", "freeways", "3E9A63", "primary", "5FB381", "secondary", "93CDA9", "highways", "93CDA9", "street", "93CDA9"});
            put(map, "Coastal", new String[]{"map_background", "ECF3FA", "freeways", "3E7BC9", "primary", "6494D4", "secondary", "9DBEE6", "highways", "9DBEE6", "street", "9DBEE6"});
            // Canvas only, for isDarkCanvas: the colours are the GOOGLE table's.
            put(map, GOOGLE_DAY, new String[]{"map_background", "F6F7F2"});
            put(map, GOOGLE_NIGHT, new String[]{"map_background", "1F3D59"});
    }

    /** The label family, day canvas -> night labels. */
    private static final String[][] DAY_TEXT_TO_NIGHT = {
        {"labels = rgb(0x787878)", "labels = rgb(0xCADADC)"},
        {"labels_strong = rgb(0x565C61)", "labels_strong = rgb(0xD2E2E4)"},
        {"labels_bgcolor = rgb(0xffffff)", "labels_bgcolor = rgba(0x091421bf)"},
        {"oneWay = rgba(0x55555566)", "oneWay = rgba(0xffffff44)"},
        {"label_station = rgb(0x8E9496)", "label_station = rgb(0x97B8D8)"},
        {"label_cities = rgb(0x3D4B52)", "label_cities = rgb(0xB9C5D3)"},
        {"label_vegetation = rgb(0x118742)", "label_vegetation = rgb(0x7CDA98)"},
        {"label_water = rgb(0x1360A7)", "label_water = rgb(0x80DDFF)"},
        {"label_generic_event = rgb(0xA84600)", "label_generic_event = rgb(0xFFC400)"},
        {"label_outline_generic_event = rgb(0xFFFFFF)", "label_outline_generic_event = rgb(0x202124)"},
        {"ad_labels_color = rgb(0x565C61)", "ad_labels_color = rgb(0xD2E2E4)"},
        {"ad_labels_outline_color = rgb(0xffffff)", "ad_labels_outline_color = rgba(0x091421bf)"},
    };

    /** The same family, night canvas -> day labels. */
    private static final String[][] NIGHT_TEXT_TO_DAY = {
        {"labels = rgb(0xCADADC)", "labels = rgb(0x787878)"},
        {"labels_strong = rgb(0xD2E2E4)", "labels_strong = rgb(0x565C61)"},
        {"labels_bgcolor = rgba(0x091421bf)", "labels_bgcolor = rgb(0xffffff)"},
        {"oneWay = rgba(0xffffff44)", "oneWay = rgba(0x55555566)"},
        {"label_station = rgb(0x97B8D8)", "label_station = rgb(0x8E9496)"},
        {"label_cities = rgb(0xB9C5D3)", "label_cities = rgb(0x3D4B52)"},
        {"label_vegetation = rgb(0x7CDA98)", "label_vegetation = rgb(0x118742)"},
        {"label_water = rgb(0x80DDFF)", "label_water = rgb(0x1360A7)"},
        {"label_generic_event = rgb(0xFFC400)", "label_generic_event = rgb(0xA84600)"},
        {"label_outline_generic_event = rgb(0x202124)", "label_outline_generic_event = rgb(0xFFFFFF)"},
        {"ad_labels_color = rgb(0xD2E2E4)", "ad_labels_color = rgb(0x565C61)"},
        {"ad_labels_outline_color = rgba(0x091421bf)", "ad_labels_outline_color = rgb(0xffffff)"},
    };

    private MapThemeHook() {
    }

    /** The theme a slot shows: the pick in the panel, else the one this build was patched with. */
    public static String current(Context context, String slot) {
        String baked = ForsighSettings.text(context, slot + BAKED, STOCK);
        return known(ForsighSettings.text(context, slot, baked), known(baked, STOCK));
    }

    /** A saved name, or the fallback when this version no longer has that theme. */
    private static String known(String theme, String fallback) {
        return STOCK.equals(theme) || THEMES.containsKey(theme) ? theme : fallback;
    }

    /** Not a theme: marks the structure file that has to run a Google theme's widths. */
    private static final String WIDTHS = "widths";

    /** Suffix of the setting that remembers the patch option a slot last started with. */
    private static final String BAKED = "_baked";

    /** The patch option that leaves the choice to the panel. */
    private static final String IN_APP = "In-app";

    /**
     * Start-up seam: Waze has just unpacked its skins, or found it need not, and waits for this to
     * return before its map engine starts. The one moment the files are complete and nobody reads
     * them, so every launch writes the current themes here. Waze unpacks again only when the
     * versionCode rises, which patching the same Waze again does not do.
     */
    public static void onSkinsReady(String defaults) {
        try {
            Context context = ForsighSettings.appContext();
            if (context == null) {
                return;
            }
            int bar = defaults.indexOf('|');
            adopt(context, KEY_DAY, defaults.substring(0, bar));
            adopt(context, KEY_NIGHT, defaults.substring(bar + 1));
            prepare(context);
        } catch (Throwable t) {
            android.util.Log.w("MapThemeHook", "themes not applied", t);
        }
    }

    /**
     * The newest choice wins: patching with another theme drops the older pick in the panel, and
     * patching again with the same options (an update) keeps it.
     */
    private static void adopt(Context context, String slot, String baked) {
        String seen = ForsighSettings.text(context, slot + BAKED, "");
        if (seen.equals(baked)) {
            return;
        }
        if (!seen.isEmpty() && !IN_APP.equals(baked)) {
            ForsighSettings.setText(context, slot, null);
        }
        ForsighSettings.setText(context, slot + BAKED, baked);
    }

    /** Writes every skin file Waze unpacked from the original in the APK plus the current theme. */
    private static void prepare(Context context) {
        File skins = new File(context.getFilesDir().getParentFile(), "waze/skins/default");
        String day = current(context, KEY_DAY);
        String night = current(context, KEY_NIGHT);
        // Waze ships a second skin set under "experiment" and switches the map to it for an A/B
        // bucket; a device in that bucket reads experiment/, so a theme written only into the
        // top-level files never reaches the renderer there. Paint every set that exists.
        for (String set : new String[]{"", "experiment/"}) {
            rewrite(context, skins, set + "skin_values.day.lua", day, false);
            rewrite(context, skins, set + "skin_values.editor.day.lua", day, false);
            rewrite(context, skins, set + "skin_values.night.lua", night, true);
            rewrite(context, skins, set + "skin_values.editor.night.lua", night, true);
            rewrite(context, skins, set + "skin_structure.main.lua", isGoogle(day) || isGoogle(night) ? WIDTHS : STOCK, false);
        }
        // Older versions kept a copy of the skins here.
        File old = new File(context.getNoBackupFilesDir(), "forsigh_skins");
        if (old.isDirectory()) {
            delete(old);
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                delete(child);
            }
        }
        file.delete();
    }

    private static boolean isGoogle(String theme) {
        return GOOGLE_DAY.equals(theme) || GOOGLE_NIGHT.equals(theme);
    }

    /** The skin without an appended Google block, exactly as it was before the block went on. */
    private static String strip(String text) {
        int mark = text.indexOf(BLOCK_MARK);
        return mark < 0 ? text : text.substring(0, mark);
    }

    /** One theme applied to a skin, from whatever Google theme (or none) the text carried. */
    private static String paint(String text, String theme, boolean night, String fileName) {
        text = strip(text);
        for (String[] pair : pairs(theme, night)) {
            text = text.replace(pair[0], pair[1]);
        }
        return isGoogle(theme) ? text + block(theme, fileName.contains(".editor.")) : text;
    }

    /** Lines are nil-guarded: a key or group a future Waze build drops is skipped, not an error. */
    private static String block(String theme, boolean editor) {
        int column = GOOGLE_NIGHT.equals(theme) ? 3 : 2;
        StringBuilder out = new StringBuilder(BLOCK_MARK);
        for (String[] row : GOOGLE) {
            for (String group : row[0].split(" ")) {
                if (editor && !LABEL.equals(row[1]) && EDITOR_ROADS.contains(" " + group + " ")) {
                    continue;
                }
                for (String key : row[1].split(" ")) {
                    String path = "Colors." + group + "." + key;
                    out.append("if Colors.").append(group).append(" and ").append(path)
                            .append(" ~= nil then ").append(path).append(" = rgb(0x")
                            .append(row[column]).append(") end\n");
                }
            }
        }
        for (String[] row : GOOGLE_TRAFFIC) {
            String[] colours = row[column - 1].split(" ");
            out.append("if Colors.General and Colors.General.").append(row[0]).append(" then local t = Colors.General.")
                    .append(row[0]);
            for (int i = 0; i < colours.length; i++) {
                out.append(" t[").append(i + 1).append("] = rgb(0x").append(colours[i]).append(")");
            }
            out.append(" end\n");
        }
        out.append(WIDTH_FUNCTION).append("function forsighWidths()\n");
        for (String[] row : GOOGLE_WIDTHS) {
            out.append("  width('").append(row[0]).append("', ").append(row[1]).append(", {").append(row[2]).append("})\n");
        }
        return out.append("  _general.label_shields_max_count = 12\n").append(ARROW_EDGE).append("end\n").toString();
    }

    private static void rewrite(Context context, File skins, String name, String theme, boolean night) {
        File live = new File(skins, name);
        if (!live.isFile()) {
            return;
        }
        try {
            String original = read(context.getAssets().open("res/skins/default/" + name));
            String text = STOCK.equals(theme) ? original
                    : WIDTHS.equals(theme) ? original + STRUCTURE_LINE
                    : paint(original, theme, night, name);
            if (!text.equals(read(new java.io.FileInputStream(live)))) {
                write(live, text);
            }
        } catch (Throwable t) {
            android.util.Log.w("MapThemeHook", "could not prepare " + name, t);
        }
    }

    private static String read(java.io.InputStream in) throws java.io.IOException {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            for (int n = in.read(chunk); n > 0; n = in.read(chunk)) {
                out.write(chunk, 0, n);
            }
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void write(File file, String text) throws java.io.IOException {
        // Temp file + rename, never truncate the live skin in place: a start cut short halfway would
        // leave a partial palette (blank map).
        File tmp = new File(file.getParentFile(), file.getName() + ".forsigh.tmp");
        try {
            save(tmp, text);
            if (!tmp.renameTo(file)) {
                // Some app-private mounts refuse rename over an existing file; fall back to a
                // direct write so the theme still lands, accepting the tiny truncation window.
                save(file, text);
            }
        } finally {
            tmp.delete();
        }
    }

    private static void save(File file, String text) throws java.io.IOException {
        java.io.FileOutputStream out = new java.io.FileOutputStream(file);
        try {
            out.write(text.getBytes("UTF-8"));
            out.getFD().sync();
        } finally {
            out.close();
        }
    }

    /** Theme names for the picker, in catalogue order. */
    public static List<String> names() {
        return new ArrayList<>(THEMES.keySet());
    }

    public static boolean isDarkCanvas(String theme) {
        Map<String, String> wanted = THEMES.get(theme);
        if (wanted == null) {
            return false;
        }
        String hex = wanted.get("map_background");
        if (hex == null || hex.length() < 6) {
            return false;
        }
        try {
            int r = Integer.parseInt(hex.substring(0, 2), 16);
            int g = Integer.parseInt(hex.substring(2, 4), 16);
            int b = Integer.parseInt(hex.substring(4, 6), 16);
            return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0 < 0.5;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    /** loadSkinJNI seam: the bridge hands us the whole skin file. */
    public static byte[] apply(byte[] data, String assetName) {
        return transform(data, data == null ? 0 : data.length, assetName, STOCK, STOCK, true);
    }

    /**
     * loadSkinJNI seam with the build-time choice as the default: {@code defaults} is
     * {@code "<day>|<night>"}, so a build that baked a theme still works when the panel was never
     * touched, and a pick in the panel overrides it.
     */
    public static byte[] apply(byte[] data, String assetName, String defaults) {
        String[] split = split(defaults);
        return transform(data, data == null ? 0 : data.length, assetName, split[0], split[1], true);
    }

    /** Extractor seam: rewrite the read bytes in place and report the new length. */
    public static int applyEntry(byte[] buffer, int length, ZipEntry entry) {
        return applyEntry(buffer, length, entry, STOCK + "|" + STOCK);
    }

    /** Extractor seam with the build-time choice as the default. */
    public static int applyEntry(byte[] buffer, int length, ZipEntry entry, String defaults) {
        if (buffer == null || entry == null) {
            return length;
        }
        String[] split = split(defaults);
        boolean whole = entry.getSize() < 0 || entry.getSize() == length;
        byte[] out = transform(buffer, length, entry.getName(), split[0], split[1], whole);
        if (out == null || out == buffer || out.length > buffer.length) {
            return length;
        }
        System.arraycopy(out, 0, buffer, 0, out.length);
        return out.length;
    }

    /** {@code "<day>|<night>"} -> {day, night}, any unknown half falling back to Stock. */
    private static String[] split(String defaults) {
        String day = STOCK;
        String night = STOCK;
        if (defaults != null) {
            int bar = defaults.indexOf('|');
            if (bar > 0) {
                day = defaults.substring(0, bar);
                night = defaults.substring(bar + 1);
            }
        }
        if (!THEMES.containsKey(day)) {
            day = STOCK;
        }
        if (!THEMES.containsKey(night)) {
            night = STOCK;
        }
        return new String[]{day, night};
    }

    private static byte[] transform(byte[] data, int length, String name, String dayDefault, String nightDefault,
            boolean whole) {
        try {
            if (data == null || name == null || length <= 0) {
                return data;
            }
            if (!name.contains("skin_values")) {
                return data;
            }
            boolean night = name.endsWith(".night.lua");
            boolean day = name.endsWith(".day.lua");
            if (!night && !day) {
                return data;
            }
            String baked = night ? nightDefault : dayDefault;
            String theme = known(ForsighSettings.flagText(night ? KEY_NIGHT : KEY_DAY, baked), baked);
            if (STOCK.equals(theme)) {
                return data;
            }
            // A block appended after part of a file would break the skin.
            if (!whole && isGoogle(theme)) {
                return data;
            }
            String text = new String(data, 0, length, "UTF-8");
            return paint(text, theme, night, name).getBytes("UTF-8");
        } catch (Throwable ignored) {
            // A skin we cannot rewrite must still load: hand back what Waze gave us.
            return data;
        }
    }

    private static synchronized List<String[]> pairs(String theme, boolean night) {
        String cacheKey = (night ? "n:" : "d:") + theme;
        List<String[]> cached = PAIRS.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        Map<String, String> wanted = THEMES.get(theme);
        List<String[]> pairs = new ArrayList<>();
        if (wanted != null) {
            Map<String, String> driving = night ? STOCK_NIGHT : STOCK_DAY;
            Map<String, String> editor = night ? STOCK_NIGHT_EDITOR : STOCK_DAY_EDITOR;
            // A Google block sets the colours itself. The label swap below still counts for it: event
            // labels are not in the block.
            for (Map.Entry<String, String> entry : (isGoogle(theme) ? new HashMap<String, String>() : wanted).entrySet()) {
                String key = entry.getKey();
                String hex = entry.getValue();
                List<String> stocks = new ArrayList<>();
                add(stocks, driving.get(key));
                add(stocks, editor.get(key));
                for (String stock : stocks) {
                    if (stock.equalsIgnoreCase(hex)) {
                        continue;
                    }
                    pairs.add(new String[]{
                            key + " = rgb(0x" + stock + ")",
                            key + " = rgb(0x" + hex + ")",
                    });
                }
            }
            boolean dark = isDarkCanvas(theme);
            if (night && !dark) {
                for (String[] pair : NIGHT_TEXT_TO_DAY) {
                    pairs.add(pair);
                }
            } else if (!night && dark) {
                for (String[] pair : DAY_TEXT_TO_NIGHT) {
                    pairs.add(pair);
                }
            }
        }
        PAIRS.put(cacheKey, pairs);
        return pairs;
    }

    private static void add(List<String> list, String value) {
        if (value != null && !list.contains(value)) {
            list.add(value);
        }
    }
}
