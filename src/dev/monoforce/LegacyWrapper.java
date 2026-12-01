package dev.monoforce;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.InsetDrawable;

import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Turns a legacy (non-adaptive) icon into an AdaptiveIconDrawable that carries a generated
 * monochrome layer, so Samsung's icon tray themes it like a modern icon. Only used while
 * the palette is applied to app icons.
 *
 * Two glyph strategies, chosen per icon:
 *  - silhouette: mostly transparent art (a logo on nothing). The glyph is its shape (alpha).
 *  - badge: opaque art with a solid border (a logo on its own plate, or full artwork). The
 *    plate colour is sampled from the art's own border; the glyph is each pixel's colour
 *    distance from it (so colour-only contrast like yellow on white counts), clipped by alpha.
 *    A plate that stops short of the canvas (a padded square, a round icon with a shadow) is
 *    found from the art's bounding box instead; if it holds no contrasting detail, the icon
 *    falls back to its silhouette.
 * The glyph is then cropped and scaled to a consistent size in the middle of the layer.
 */
final class LegacyWrapper {

    static final float GLYPH_BOX = 0.42f;   // glyph's longest side, as a fraction of the layer
    static final float FG_INSET = 0.25f;    // legacy art inset in the fallback foreground
    static final int RENDER_MAX = 320;      // analysis resolution
    static final int MIN_SIZE = 96;
    static final int MAX_SIZE = 432;

    static final AtomicInteger wrapped = new AtomicInteger();
    static final AtomicInteger skipped = new AtomicInteger();
    static final AtomicInteger cacheHits = new AtomicInteger();
    static final AtomicInteger innerPlate = new AtomicInteger();

    private static Constructor<?> sAdaptive3; // AdaptiveIconDrawable(bg, fg, monochrome), API 33
    private static Constructor<?> sInset;     // InsetDrawable(Drawable, float), API 26

    private static final Map<Drawable.ConstantState, Result> CACHE =
            new WeakHashMap<Drawable.ConstantState, Result>();

    static final class Result {
        final Bitmap mask;   // null = leave this icon alone
        final String what;
        final int size;

        Result(Bitmap mask, String what, int size) {
            this.mask = mask;
            this.what = what;
            this.size = size;
        }
    }

    private LegacyWrapper() {
    }

    static void init(Class<?> adaptiveIconClass) throws NoSuchMethodException {
        sAdaptive3 = adaptiveIconClass.getConstructor(Drawable.class, Drawable.class, Drawable.class);
        sInset = InsetDrawable.class.getConstructor(Drawable.class, float.class);
    }

    /** Returns [AdaptiveIconDrawable or null, decision text]. */
    static Object[] wrap(Drawable legacy, String pkg) throws Exception {
        Resources sys = Resources.getSystem();
        int dpi = sys.getDisplayMetrics().densityDpi;
        int layerPx = Math.round(108f * dpi / 160f);
        int size = Math.max(MIN_SIZE, Math.min(layerPx, MAX_SIZE));

        Drawable.ConstantState cs = legacy.getConstantState();
        Result r = null;
        if (cs != null) {
            synchronized (CACHE) {
                Result hit = CACHE.get(cs);
                if (hit != null && hit.size == size) r = hit;
            }
        }
        if (r != null) {
            cacheHits.incrementAndGet();
        } else {
            r = build(legacy, size, pkg);
            if (r.mask != null) {
                r.mask.setDensity(Math.max(1, Math.round(size * (float) dpi / layerPx)));
            }
            if (cs != null) {
                synchronized (CACHE) {
                    CACHE.put(cs, r);
                }
            }
        }
        if (r.mask == null) {
            skipped.incrementAndGet();
            return new Object[] {null, r.what};
        }

        BitmapDrawable mono = new BitmapDrawable(sys, r.mask);
        mono.getPaint().setColor(Color.WHITE);
        Drawable fg = (Drawable) sInset.newInstance(legacy, FG_INSET);
        Object adaptive = sAdaptive3.newInstance(new ColorDrawable(Color.WHITE), fg, mono);
        wrapped.incrementAndGet();
        if (r.what.startsWith("badge (inner")) innerPlate.incrementAndGet();
        return new Object[] {adaptive, "wrapped as " + r.what};
    }

    private static Result build(Drawable legacy, int size, String pkg) {
        int n0 = Math.min(RENDER_MAX, size);
        Bitmap art = Bitmap.createBitmap(n0, n0, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(art);
        Rect old = legacy.copyBounds();
        legacy.setBounds(0, 0, n0, n0);
        legacy.draw(c);
        legacy.setBounds(old);
        int[] px = new int[n0 * n0];
        art.getPixels(px, 0, n0, 0, 0, n0, n0); // non-premultiplied ARGB

        Glyph g = analyze(px, n0);
        boolean dump = Dump.wanted(pkg, "legacy", g.problem || g.skip != null);
        if (g.skip != null) {
            if (dump) Dump.write(pkg, "legacy", art, null, g.skip);
            art.recycle();
            return new Result(null, g.skip, size);
        }

        // Glyph as an ALPHA_8 bitmap at analysis size.
        Bitmap g8 = Bitmap.createBitmap(n0, n0, Bitmap.Config.ALPHA_8);
        int stride = g8.getRowBytes();
        byte[] buf = new byte[stride * n0];
        for (int y = 0; y < n0; y++) {
            for (int x = 0; x < n0; x++) {
                buf[y * stride + x] = (byte) g.alpha[y * n0 + x];
            }
        }
        g8.copyPixelsFromBuffer(ByteBuffer.wrap(buf));

        // Crop to the glyph and centre it in the layer at a consistent size.
        Bitmap mask = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8);
        int bw = g.x1 - g.x0 + 1;
        int bh = g.y1 - g.y0 + 1;
        float scale = GLYPH_BOX * size / Math.max(bw, bh);
        float dw = bw * scale;
        float dh = bh * scale;
        RectF dst = new RectF((size - dw) / 2f, (size - dh) / 2f, (size + dw) / 2f, (size + dh) / 2f);
        new Canvas(mask).drawBitmap(g8, new Rect(g.x0, g.y0, g.x1 + 1, g.y1 + 1), dst,
                new Paint(Paint.FILTER_BITMAP_FLAG));
        g8.recycle();
        if (dump) Dump.write(pkg, "legacy", art, mask, g.kind);
        art.recycle();
        return new Result(mask, g.kind, size);
    }

    /** Result of the pure pixel analysis. skip != null means "leave the icon alone". */
    static final class Glyph {
        int[] alpha;
        String kind;
        String skip;
        String note;
        boolean problem; // worth a dump: the inner-plate path was tried
        int x0;
        int y0;
        int x1;
        int y1;

        Glyph set(int[] glyph, Bounds b) {
            alpha = glyph;
            x0 = b.x0;
            y0 = b.y0;
            x1 = b.x1;
            y1 = b.y1;
            return this;
        }
    }

    /** Ink extent: a usable glyph covers some, but not nearly all, of the art. */
    static final class Bounds {
        float coverage;
        int x0;
        int y0;
        int x1 = -1;
        int y1 = -1;

        boolean ok() {
            return x1 >= 0 && coverage >= 0.01f && coverage <= 0.85f;
        }
    }

    /** Colour of the opaque pixels in the outer 10% of a box, and how uniform it is. */
    static final class Plate {
        float r;
        float g;
        float b;
        int bandOpaque;
        int bandTotal;
        float uniform;
    }

    /** Pure function over non-premultiplied ARGB pixels (n0 x n0), testable off-device. */
    static Glyph analyze(int[] px, int n0) {
        Glyph out = new Glyph();
        int n = n0 * n0;
        int[] alpha = new int[n];
        int opaque = 0;
        int bx0 = n0;
        int by0 = n0;
        int bx1 = -1;
        int by1 = -1;
        for (int i = 0; i < n; i++) {
            alpha[i] = px[i] >>> 24;
            if (alpha[i] > 128) {
                opaque++;
                int x = i % n0;
                int y = i / n0;
                if (x < bx0) bx0 = x;
                if (x > bx1) bx1 = x;
                if (y < by0) by0 = y;
                if (y > by1) by1 = y;
            }
        }
        if (opaque == 0) {
            out.skip = "skipped (empty)";
            return out;
        }

        // Plate = the colour of the opaque pixels in the outer 10% of the art, if there is one.
        Plate canvas = plate(px, alpha, n0, 0, 0, n0 - 1, n0 - 1, false);
        boolean plated = opaque >= n * 0.55f && canvas.bandOpaque >= canvas.bandTotal * 0.30f;
        if (plated) {
            out.kind = "badge";
            int[] glyph = badge(px, alpha, n0, canvas, 0);
            if (glyph == null) {
                out.skip = "skipped (badge, low contrast)";
                return out;
            }
            Bounds b = bounds(glyph, n0);
            if (!b.ok()) {
                out.skip = "skipped (badge, coverage " + Math.round(b.coverage * 100) + "%)";
                return out;
            }
            return out.set(glyph, b);
        }

        // A plate that stops short of the canvas edge: a padded square or a round icon.
        int bw = bx1 - bx0 + 1;
        int bh = by1 - by0 + 1;
        if (bw >= n0 / 4 && bh >= n0 / 4 && opaque >= bw * bh * 0.70f) {
            Plate inner = plate(px, alpha, n0, bx0, by0, bx1, by1, true);
            if (inner.bandOpaque >= inner.bandTotal * 0.40f && inner.uniform >= 0.60f) {
                out.problem = true;
                int[] glyph = badge(px, alpha, n0, inner, 160); // drop soft shadows
                if (glyph != null) {
                    Bounds b = bounds(glyph, n0);
                    if (b.ok()) {
                        out.kind = "badge (inner plate)";
                        return out.set(glyph, b);
                    }
                    out.note = "inner plate, coverage " + Math.round(b.coverage * 100) + "%";
                } else {
                    out.note = "no inner detail";
                }
            }
        }

        out.kind = out.note == null ? "silhouette" : "silhouette (" + out.note + ")";
        int[] glyph = new int[n];
        for (int i = 0; i < n; i++) glyph[i] = scurve(alpha[i]);
        Bounds b = bounds(glyph, n0);
        if (!b.ok()) {
            out.skip = "skipped (" + out.kind + ", coverage " + Math.round(b.coverage * 100) + "%)";
            return out;
        }
        return out.set(glyph, b);
    }

    /** Sampled from the outer 10% of the box; median instead of mean ignores stray ink. */
    static Plate plate(int[] px, int[] alpha, int n0, int x0, int y0, int x1, int y1,
            boolean median) {
        Plate pl = new Plate();
        int bandX = Math.max(1, (x1 - x0 + 1) / 10);
        int bandY = Math.max(1, (y1 - y0 + 1) / 10);
        long sr = 0;
        long sg = 0;
        long sb = 0;
        int[] hr = new int[256];
        int[] hg = new int[256];
        int[] hb = new int[256];
        for (int y = y0; y <= y1; y++) {
            boolean edgeRow = y < y0 + bandY || y > y1 - bandY;
            for (int x = x0; x <= x1; x++) {
                if (!edgeRow && x >= x0 + bandX && x <= x1 - bandX) continue;
                pl.bandTotal++;
                int i = y * n0 + x;
                if (alpha[i] > 128) {
                    int p = px[i];
                    int r = (p >> 16) & 0xFF;
                    int g = (p >> 8) & 0xFF;
                    int b = p & 0xFF;
                    sr += r;
                    sg += g;
                    sb += b;
                    hr[r]++;
                    hg[g]++;
                    hb[b]++;
                    pl.bandOpaque++;
                }
            }
        }
        if (pl.bandOpaque == 0) return pl;
        if (median) {
            pl.r = median(hr, pl.bandOpaque);
            pl.g = median(hg, pl.bandOpaque);
            pl.b = median(hb, pl.bandOpaque);
        } else {
            pl.r = sr / (float) pl.bandOpaque;
            pl.g = sg / (float) pl.bandOpaque;
            pl.b = sb / (float) pl.bandOpaque;
        }
        int near = 0;
        for (int y = y0; y <= y1; y++) {
            boolean edgeRow = y < y0 + bandY || y > y1 - bandY;
            for (int x = x0; x <= x1; x++) {
                if (!edgeRow && x >= x0 + bandX && x <= x1 - bandX) continue;
                int i = y * n0 + x;
                if (alpha[i] <= 128) continue;
                int p = px[i];
                float dr = ((p >> 16) & 0xFF) - pl.r;
                float dg = ((p >> 8) & 0xFF) - pl.g;
                float db = (p & 0xFF) - pl.b;
                if (dr * dr + dg * dg + db * db <= 48 * 48) near++;
            }
        }
        pl.uniform = near / (float) pl.bandOpaque;
        return pl;
    }

    private static int median(int[] hist, int count) {
        int acc = 0;
        for (int v = 0; v < hist.length; v++) {
            acc += hist[v];
            if (acc * 2 >= count) return v;
        }
        return hist.length - 1;
    }

    /**
     * Ink = colour distance from the plate, normalised to the 98th percentile, clipped by
     * alpha; pixels below minAlpha count as transparent. Null = low contrast.
     */
    static int[] badge(int[] px, int[] alpha, int n0, Plate plate, int minAlpha) {
        int n = n0 * n0;
        float[] dist = new float[n];
        int[] hist = new int[443];
        int counted = 0;
        for (int i = 0; i < n; i++) {
            if (alpha[i] == 0 || alpha[i] < minAlpha) continue;
            int p = px[i];
            float dr = ((p >> 16) & 0xFF) - plate.r;
            float dg = ((p >> 8) & 0xFF) - plate.g;
            float db = (p & 0xFF) - plate.b;
            dist[i] = (float) Math.sqrt(dr * dr + dg * dg + db * db);
            if (alpha[i] > 128) {
                hist[Math.min(442, (int) dist[i])]++;
                counted++;
            }
        }
        int target = (int) (counted * 0.98f);
        int acc = 0;
        int dmax = 442;
        for (int d = 0; d < hist.length; d++) {
            acc += hist[d];
            if (acc >= target) {
                dmax = d;
                break;
            }
        }
        if (dmax < 40) return null;
        int[] glyph = new int[n];
        for (int i = 0; i < n; i++) {
            if (alpha[i] < minAlpha) continue;
            int v = Math.min(255, Math.round(dist[i] * 255f / dmax));
            glyph[i] = scurve(v) * alpha[i] / 255;
        }
        punchEnclosedFeatures(px, glyph, n0, dmax);
        return glyph;
    }

    static Bounds bounds(int[] glyph, int n0) {
        Bounds b = new Bounds();
        b.x0 = n0;
        b.y0 = n0;
        int inked = 0;
        for (int y = 0; y < n0; y++) {
            for (int x = 0; x < n0; x++) {
                int g = glyph[y * n0 + x];
                if (g >= 96) inked++;
                if (g >= 32) {
                    if (x < b.x0) b.x0 = x;
                    if (x > b.x1) b.x1 = x;
                    if (y < b.y0) b.y0 = y;
                    if (y > b.y1) b.y1 = y;
                }
            }
        }
        b.coverage = inked / (float) (n0 * n0);
        return b;
    }

    /**
     * Inside the ink, patches whose colour differs strongly from the ink's main colour and
     * that are fully enclosed by ink (eyes in a face, the dot on a domino) become holes, the
     * way a designer would draw the monochrome version. Patches that touch the background
     * stay ink, so multi-colour wordmarks keep all their parts.
     */
    static void punchEnclosedFeatures(int[] px, int[] glyph, int n0, int dmax) {
        int n = n0 * n0;
        long r = 0;
        long g = 0;
        long b = 0;
        int cnt = 0;
        for (int i = 0; i < n; i++) {
            if (glyph[i] < 128) continue;
            int p = px[i];
            r += (p >> 16) & 0xFF;
            g += (p >> 8) & 0xFF;
            b += p & 0xFF;
            cnt++;
        }
        if (cnt == 0) return;
        float mr = r / (float) cnt;
        float mg = g / (float) cnt;
        float mb = b / (float) cnt;
        float limit = Math.max(80f, dmax * 0.5f);

        boolean[] cand = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (glyph[i] < 128) continue;
            int p = px[i];
            float dr = ((p >> 16) & 0xFF) - mr;
            float dg = ((p >> 8) & 0xFF) - mg;
            float db = (p & 0xFF) - mb;
            cand[i] = Math.sqrt(dr * dr + dg * dg + db * db) > limit;
        }

        boolean[] seen = new boolean[n];
        int[] stack = new int[n];
        int[] comp = new int[n];
        for (int start = 0; start < n; start++) {
            if (!cand[start] || seen[start]) continue;
            int sp = 0;
            int size = 0;
            boolean touchesOutside = false;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp];
                comp[size++] = i;
                int x = i % n0;
                int y = i / n0;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0);
                    int ny = y + (k == 2 ? 1 : k == 3 ? -1 : 0);
                    if (nx < 0 || ny < 0 || nx >= n0 || ny >= n0) {
                        touchesOutside = true;
                        continue;
                    }
                    int j = ny * n0 + nx;
                    if (glyph[j] < 64) touchesOutside = true; // reaches plate or transparency
                    if (cand[j] && !seen[j]) {
                        seen[j] = true;
                        stack[sp++] = j;
                    }
                }
            }
            if (!touchesOutside) {
                for (int k = 0; k < size; k++) glyph[comp[k]] = 0;
            }
        }
    }

    /** AOSP MonochromeIconFactory's second phase: pushes values towards 0 and 255. */
    static int scurve(int p) {
        int p2;
        if (p > 128) {
            double k = 1 - (double) (p - 128) / 128;
            p2 = 255 - (int) (k * (255 - p));
        } else {
            double k = 1 - (double) (128 - p) / 128;
            p2 = (int) (k * p);
        }
        return p2 < 0 ? 0 : (p2 > 255 ? 255 : p2);
    }
}
