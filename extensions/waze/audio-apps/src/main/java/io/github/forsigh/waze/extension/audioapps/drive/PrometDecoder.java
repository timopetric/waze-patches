package io.github.forsigh.waze.extension.audioapps.drive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * promet.si's answer: a Mapbox vector tile whose points are not tile coordinates but longitude and
 * latitude times 1e7. Only what that needs is read: layers, keys, values and one point per feature.
 * Every length is checked against what is left, so a cut or hostile answer ends in an IOException
 * (the whole tile) or one missing feature, never in a huge allocation or a loop. Pure Java.
 */
final class PrometDecoder {
    /** In the whole tile; the largest real one has 552, with about 30 tags each. */
    private static final int MAX_FEATURES = 3000, MAX_TAGS = 64;
    private static final int MAX_NAMES = 50_000;

    static final class Feature {
        final Map<String, Object> props;
        /** Degrees, NaN without a point. */
        final double lon, lat;

        Feature(Map<String, Object> props, double lon, double lat) {
            this.props = props;
            this.lon = lon;
            this.lat = lat;
        }
    }

    private PrometDecoder() {
    }

    /** The tile's layers by name. */
    static Map<String, List<Feature>> decode(byte[] tile) throws IOException {
        Map<String, List<Feature>> out = new LinkedHashMap<>();
        Reader r = new Reader(tile, 0, tile.length);
        while (r.more()) {
            long key = r.varint();
            if (key == (3 << 3 | 2)) layer(r.block(), out);
            else r.skip(key);
        }
        return out;
    }

    private static void layer(Reader r, Map<String, List<Feature>> out) throws IOException {
        String name = "";
        List<String> keys = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        List<Reader> features = new ArrayList<>();
        while (r.more()) {
            long key = r.varint();
            if (key == (1 << 3 | 2)) {
                name = r.block().string();
            } else if (key == (2 << 3 | 2)) {
                Reader f = r.block();
                if (features.size() < MAX_FEATURES) features.add(f);
            } else if (key == (3 << 3 | 2)) {
                if (keys.size() >= MAX_NAMES) throw new IOException("too many keys");
                keys.add(r.block().string());
            } else if (key == (4 << 3 | 2)) {
                if (values.size() >= MAX_NAMES) throw new IOException("too many values");
                values.add(value(r.block()));
            } else {
                r.skip(key);
            }
        }
        int room = MAX_FEATURES;
        for (List<Feature> other : out.values()) room -= other.size();
        List<Feature> list = out.get(name);
        if (list == null) out.put(name, list = new ArrayList<>());
        for (Reader f : features) {
            if (room <= 0) break;
            try {
                Feature feature = feature(f, keys, values);
                if (feature == null) continue;
                list.add(feature);
                room--;
            } catch (IOException | RuntimeException bad) {
                // one broken item; the others stand
            }
        }
    }

    private static Object value(Reader r) {
        Object v = null;
        try {
            while (r.more()) {
                long key = r.varint();
                int field = (int) (key >>> 3), wire = (int) (key & 7);
                if (field == 1 && wire == 2) v = r.block().string();
                else if (field == 2 && wire == 5) v = (double) Float.intBitsToFloat((int) r.fixed(4));
                else if (field == 3 && wire == 1) v = Double.longBitsToDouble(r.fixed(8));
                else if ((field == 4 || field == 5) && wire == 0) v = r.varint();
                else if (field == 6 && wire == 0) v = zigzag(r.varint());
                else if (field == 7 && wire == 0) v = r.varint() != 0;
                else r.skip(key);
            }
        } catch (IOException bad) {
            return null; // keeps its place in the list, so later indices still point right
        }
        return v;
    }

    private static Feature feature(Reader r, List<String> keys, List<Object> values) throws IOException {
        Map<String, Object> props = new LinkedHashMap<>();
        double lon = Double.NaN, lat = Double.NaN;
        while (r.more()) {
            long key = r.varint();
            if (key == (2 << 3 | 2)) {
                Reader tags = r.block();
                while (tags.more() && props.size() < MAX_TAGS) {
                    long k = tags.varint(), v = tags.varint();
                    if (k < 0 || k >= keys.size() || v < 0 || v >= values.size()) return null;
                    props.put(keys.get((int) k), values.get((int) v));
                }
            } else if (key == (4 << 3 | 2)) {
                Reader g = r.block();
                if ((g.varint() & 7) != 1) return null; // MoveTo: a point
                lon = zigzag(g.varint()) / 1e7;
                lat = zigzag(g.varint()) / 1e7;
            } else {
                r.skip(key);
            }
        }
        return new Feature(props, lon, lat);
    }

    private static long zigzag(long n) {
        return (n >>> 1) ^ -(n & 1);
    }

    /** A window on the answer; nothing is copied but the strings. */
    private static final class Reader {
        private final byte[] b;
        private int at;
        private final int end;

        Reader(byte[] b, int at, int end) {
            this.b = b;
            this.at = at;
            this.end = end;
        }

        boolean more() {
            return at < end;
        }

        long varint() throws IOException {
            long v = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                if (at >= end) throw new IOException("cut");
                byte c = b[at++];
                v |= (long) (c & 0x7f) << shift;
                if (c >= 0) return v;
            }
            throw new IOException("varint too long");
        }

        long fixed(int bytes) throws IOException {
            if (end - at < bytes) throw new IOException("cut");
            long v = 0;
            for (int i = 0; i < bytes; i++) v |= (long) (b[at++] & 0xff) << (8 * i);
            return v;
        }

        Reader block() throws IOException {
            long n = varint();
            if (n < 0 || n > end - at) throw new IOException("bad length");
            Reader r = new Reader(b, at, at + (int) n);
            at += (int) n;
            return r;
        }

        String string() {
            return new String(b, at, end - at, StandardCharsets.UTF_8);
        }

        void skip(long key) throws IOException {
            switch ((int) (key & 7)) {
                case 0:
                    varint();
                    break;
                case 1:
                    fixed(8);
                    break;
                case 2:
                    block();
                    break;
                case 5:
                    fixed(4);
                    break;
                default:
                    throw new IOException("unknown wire type");
            }
        }
    }
}
