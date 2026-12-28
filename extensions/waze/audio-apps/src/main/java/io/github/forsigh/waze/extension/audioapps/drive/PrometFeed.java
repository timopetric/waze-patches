package io.github.forsigh.waze.extension.audioapps.drive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/**
 * The two things asked of the network: a content of promet.si's map, and a camera's picture. HTTPS
 * only, no redirects, size caps and timeouts; no position, no cookie set by us and a user id of zeros
 * are sent. Which cameras' pictures are asked for does tell the camera server, with the phone's IP
 * address, roughly where the route leads: with a road camera choice on they load while driving.
 */
final class PrometFeed {
    private static final String URL_AGG = "https://www.promet.si/dc/agg";
    private static final String TILE = "application/vnd.mapbox-vector-tile";
    private static final String UA = "Mozilla/5.0 (Linux; Android) WazeDrivingAssistant/1.0";
    static final int MAX_TILE = 1024 * 1024, MAX_PICTURE = 3 * 1024 * 1024;

    static final class Answer {
        /** HTTP status, 0 when none came. */
        final int code;
        /** The body of a 200, else null. */
        final byte[] body;
        /** Milliseconds since the body was last changed, by the server's own clocks; -1 when it does not say. */
        long ageMs = -1;

        Answer(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }
    }

    private PrometFeed() {
    }

    /** The request's protobuf: the content's name, the language, the site and an all-zero user id. */
    static byte[] request(String content) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        field(inner, 1, content);
        varint(inner, 20 << 3);
        varint(inner, 2);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, 3 << 3 | 2);
        varint(out, inner.size());
        out.write(inner.toByteArray(), 0, inner.size());
        field(out, 21, "sl_SI");
        field(out, 22, "www.promet.si");
        field(out, 23, "00000000-0000-0000-0000-000000000000");
        field(out, 26, "2.0");
        return out.toByteArray();
    }

    private static void field(ByteArrayOutputStream out, int number, String value) {
        byte[] b = value.getBytes(StandardCharsets.UTF_8);
        varint(out, number << 3 | 2);
        varint(out, b.length);
        out.write(b, 0, b.length);
    }

    private static void varint(ByteArrayOutputStream out, int n) {
        while ((n & ~0x7f) != 0) {
            out.write(n & 0x7f | 0x80);
            n >>>= 7;
        }
        out.write(n);
    }

    static Answer content(String content) {
        return fetch(URL_AGG, request(content), MAX_TILE);
    }

    static Answer picture(String url) {
        String safe = PrometItem.imageUrl(url);
        return safe == null ? new Answer(0, null) : fetch(safe, null, MAX_PICTURE);
    }

    private static Answer fetch(String url, byte[] post, int max) {
        HttpURLConnection c = null;
        int code = 0;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout(20_000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (post != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", TILE);
                c.setRequestProperty("Accept", TILE);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(post);
                }
            }
            code = c.getResponseCode();
            if (code != 200) return new Answer(code, null);
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            try (InputStream s = in) {
                Answer answer = new Answer(code, read(s, max));
                answer.ageMs = PrometPicture.age(c.getDate(), c.getLastModified());
                return answer;
            }
        } catch (Throwable t) {
            return new Answer(code == 200 ? 0 : code, null);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Everything, up to {@code max} bytes and a minute: a trickling server must not hold the queue. */
    private static byte[] read(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(32 * 1024);
        byte[] buf = new byte[16 * 1024];
        long until = System.nanoTime() + 60_000_000_000L;
        for (int n; (n = in.read(buf)) > 0; ) {
            if (out.size() + n > max || System.nanoTime() > until) throw new IOException("too much");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
