import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Synthetic adaptive layers in brightness space, run through MonoGenerator.process(). */
public class ProcessTest {
    static Method P;
    static Field USABLE, DETAIL;
    static final int S = 432;

    static int[] layer(int bg) { int[] v = new int[S * S]; java.util.Arrays.fill(v, bg); return v; }
    static void disc(int[] v, int cx, int cy, int r, int c) {
        for (int y = 0; y < S; y++) for (int x = 0; x < S; x++) { int dx = x - cx, dy = y - cy; if (dx * dx + dy * dy <= r * r) v[y * S + x] = c; }
    }
    static void ring(int[] v, int cx, int cy, int r0, int r1, int c) {
        for (int y = 0; y < S; y++) for (int x = 0; x < S; x++) { int dx = x - cx, dy = y - cy, d = dx * dx + dy * dy; if (d >= r0 * r0 && d <= r1 * r1) v[y * S + x] = c; }
    }
    static void rect(int[] v, int x0, int y0, int x1, int y1, int c) { for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) v[y * S + x] = c; }
    /** Rounded square centred in the layer, half-side h, corner radius cr. */
    static void rsq(int[] v, int h, int cr, int c) {
        int c0 = S / 2;
        for (int y = 0; y < S; y++) for (int x = 0; x < S; x++) {
            int dx = Math.abs(x - c0), dy = Math.abs(y - c0);
            if (dx > h || dy > h) continue;
            int ex = dx - (h - cr), ey = dy - (h - cr);
            if (ex > 0 && ey > 0 && ex * ex + ey * ey > cr * cr) continue;
            v[y * S + x] = c;
        }
    }
    static byte[] bytes(int[] v, int stride) {
        byte[] px = new byte[stride * S];
        for (int y = 0; y < S; y++) for (int x = 0; x < S; x++) px[y * stride + x] = (byte) v[y * S + x];
        return px;
    }
    /** probes: {x, y, label} read from the result. */
    static void run(String name, int[] v, int stride, int[][] probes) throws Exception {
        byte[] px = bytes(v, stride);
        Object o = P.invoke(null, px, stride, S);
        boolean ok = (Boolean) USABLE.get(o);
        StringBuilder sb = new StringBuilder(String.format("%-30s %-6s", name, ok ? "USED" : "skip"));
        if (ok) for (int[] pr : probes) sb.append(String.format(" %s=%3d", (char) pr[2], px[pr[1] * stride + pr[0]] & 0xFF));
        sb.append("  | ").append(DETAIL.get(o));
        System.out.println(sb);
    }
    public static void main(String[] a) throws Exception {
        Class<?> g = Class.forName("dev.monoforce.MonoGenerator");
        P = g.getDeclaredMethod("process", byte[].class, int.class, int.class);
        P.setAccessible(true);
        Class<?> oc = Class.forName("dev.monoforce.MonoGenerator$Outcome");
        USABLE = oc.getDeclaredField("usable"); USABLE.setAccessible(true);
        DETAIL = oc.getDeclaredField("detail"); DETAIL.setAccessible(true);
        int c = S / 2, m = S / 6;
        int[][] std = {{c, c, 'G'}, {m + 2, m + 2, 'B'}, {2, 2, 'O'}}; // G=glyph centre, B=visible bg, O=outside
        int[] v;

        // Cases from 0.2.1, expected unchanged
        v = layer(40); disc(v, c, c, 80, 230); run("light logo on dark bg", v, S, std);
        v = layer(220); disc(v, c, c, 80, 30); run("dark logo on light bg", v, S, std);
        v = layer(220); disc(v, c, c, 80, 30); run("padded stride (436)", v, 436, std);
        v = layer(128); run("flat colour icon", v, S, std);
        v = layer(40); disc(v, c, c, 400, 230); run("logo fills whole visible", v, S, std);
        v = layer(40); disc(v, c, c, 3, 230); run("tiny speck logo", v, S, std);

        // BARQ!-like: mid-tone background, light bubble with dark text inside
        v = layer(110); disc(v, c, c, 75, 240); rect(v, c - 40, c - 10, c + 40, c + 10, 30);
        run("mid bg, light bubble, dark text", v, S, new int[][]{{c, c - 40, 'G'}, {c, c, 'T'}, {m + 2, m + 2, 'B'}});

        // Mid-tone background with a dark logo (0.2.1 inverted these)
        v = layer(150); disc(v, c, c, 70, 20); run("mid bg, dark logo", v, S, std);

        // 360 RA-like: light outer background, black plate filling the visible area, teal ring + white text
        v = layer(235); rsq(v, S / 3 - 3, 40, 5); ring(v, c, c - 15, 55, 70, 120); rect(v, c - 50, c + 70, c + 50, c + 95, 250);
        run("inner black plate, ring + text", v, S, new int[][]{{c + 62, c - 15, 'R'}, {c, c + 82, 'T'}, {c, c, 'P'}, {m + 1, c, 'E'}});

        // Gravity-like: light outer background, dark plate filling the visible area, slightly lighter rider
        v = layer(230); rsq(v, S / 3, 50, 20); rect(v, c - 60, c - 20, c + 60, c + 30, 70); disc(v, c - 45, c + 40, 18, 70); disc(v, c + 45, c + 40, 18, 70);
        run("inner dark plate, dim rider", v, S, new int[][]{{c, c, 'G'}, {c, c - 80, 'P'}, {m + 1, m + 1, 'E'}});

        // FBTW-like: light cyan outer background, white blob over most of the visible area, cyan bays at the edge
        v = layer(207); disc(v, c, c, 150, 255); disc(v, m - 10, c, 45, 207); disc(v, S - m + 5, c + 60, 40, 207); disc(v, S - m, m, 50, 207);
        run("white blob on cyan, edge bays", v, S, std);

        // Solid logo on plain background: stays the silhouette
        v = layer(250); disc(v, c, c, 120, 15); run("big solid disc on white", v, S, std);

        // Ordinary logo that touches the visible edge: unchanged path
        v = layer(240); rect(v, m, c - 20, S - m, c + 20, 30); run("bar across the visible area", v, S, std);
    }
}
