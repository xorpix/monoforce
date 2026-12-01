/*
 * The pixel processing in render()/process() is derived from AOSP
 * frameworks/libs/systemui: iconloaderlib/.../icons/MonochromeIconFactory.java
 * Copyright (C) 2024 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0:
 * http://www.apache.org/licenses/LICENSE-2.0
 * Changes: returns an ALPHA_8 mask in layer space wrapped in a BitmapDrawable,
 * clears the invisible outer ring, skips icons that yield no usable glyph,
 * caches results per drawable state; anchors the stretch at the background level and
 * the 99th percentile instead of the darkest/brightest pixel, picks the glyph side by
 * contrast mass instead of the edge level alone, and retries against the icon's own inner
 * plate when the outer-band reference yields no glyph, a solid block or a plate.
 */
package dev.monoforce;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Builds a monochrome layer for an AdaptiveIconDrawable that ships none. */
final class MonoGenerator {

    static final int MIN_SIZE = 96;
    static final int MAX_SIZE = 432; // 108dp at 4x
    static final float MIN_COVER = 0.01f;
    static final float MAX_COVER = 0.90f;

    static final AtomicInteger generated = new AtomicInteger();
    static final AtomicInteger cacheHits = new AtomicInteger();
    static final AtomicInteger skipped = new AtomicInteger();
    static final AtomicInteger viaPlate = new AtomicInteger();  // rescued by the inner plate
    static final AtomicInteger solidKept = new AtomicInteger(); // solid block, nothing better

    private static Method sGetForeground;
    private static Method sGetBackground;

    /** Keyed by the foreground's ConstantState, which Resources shares between loads. */
    private static final Map<Drawable.ConstantState, Entry> CACHE =
            new WeakHashMap<Drawable.ConstantState, Entry>();

    private static final class Entry {
        final WeakReference<Drawable.ConstantState> bg;
        final int size;
        final Bitmap mask; // null = no usable glyph, leave the icon alone
        final String detail;

        Entry(Drawable.ConstantState bg, int size, Bitmap mask, String detail) {
            this.bg = new WeakReference<Drawable.ConstantState>(bg);
            this.size = size;
            this.mask = mask;
            this.detail = detail;
        }
    }

    private MonoGenerator() {
    }

    static void init(Class<?> adaptiveIconClass) throws NoSuchMethodException {
        sGetForeground = adaptiveIconClass.getMethod("getForeground");
        sGetBackground = adaptiveIconClass.getMethod("getBackground");
    }

    /**
     * Returns [a drawable shaped like a real monochrome layer (same space and intrinsic size
     * as the foreground layer) or null to leave the icon unthemed, decision text].
     */
    static Object[] create(Object adaptiveIcon, String pkg) throws Exception {
        Drawable fg = (Drawable) sGetForeground.invoke(adaptiveIcon);
        Drawable bg = (Drawable) sGetBackground.invoke(adaptiveIcon);
        if (fg == null && bg == null) return new Object[] {null, "skipped (no layers)"};

        Resources sys = Resources.getSystem();
        int dpi = sys.getDisplayMetrics().densityDpi;
        int layerPx = Math.max(intrinsic(fg), intrinsic(bg));
        if (layerPx <= 0) layerPx = Math.round(108f * dpi / 160f);
        int size = Math.max(MIN_SIZE, Math.min(layerPx, MAX_SIZE));

        Drawable.ConstantState fgCs = fg != null ? fg.getConstantState() : null;
        Drawable.ConstantState bgCs = bg != null ? bg.getConstantState() : null;

        Bitmap mask;
        String detail;
        Entry hit = cacheGet(fgCs, bgCs, size);
        if (hit != null) {
            cacheHits.incrementAndGet();
            mask = hit.mask;
            detail = hit.detail;
        } else {
            Outcome o = render(fg, bg, size, pkg);
            mask = o.mask;
            detail = o.detail;
            if (mask != null) {
                // Make the intrinsic size equal the layer's, like a 108dp vector would be.
                mask.setDensity(Math.max(1, Math.round(size * (float) dpi / layerPx)));
                generated.incrementAndGet();
                if (o.viaPlate) viaPlate.incrementAndGet();
                if (o.solid) solidKept.incrementAndGet();
            } else {
                skipped.incrementAndGet();
            }
            cachePut(fgCs, bgCs, size, mask, detail);
        }
        if (mask == null) return new Object[] {null, "skipped (" + detail + ")"};

        BitmapDrawable mono = new BitmapDrawable(sys, mask);
        mono.getPaint().setColor(Color.WHITE); // ALPHA_8 draws in the paint color, like AOSP
        Rect layerBounds = fg != null ? fg.getBounds() : bg.getBounds();
        if (!layerBounds.isEmpty()) mono.setBounds(layerBounds);
        return new Object[] {mono, "generated (" + detail + ")"};
    }

    private static int intrinsic(Drawable d) {
        return d == null ? -1 : Math.max(d.getIntrinsicWidth(), d.getIntrinsicHeight());
    }

    private static Entry cacheGet(Drawable.ConstantState fgCs, Drawable.ConstantState bgCs,
            int size) {
        if (fgCs == null) return null;
        synchronized (CACHE) {
            Entry e = CACHE.get(fgCs);
            if (e != null && e.size == size && e.bg.get() == bgCs) return e;
        }
        return null;
    }

    private static void cachePut(Drawable.ConstantState fgCs, Drawable.ConstantState bgCs,
            int size, Bitmap mask, String detail) {
        if (fgCs == null) return;
        synchronized (CACHE) {
            CACHE.put(fgCs, new Entry(bgCs, size, mask, detail));
        }
    }

    /** Flattens background + foreground over black and turns brightness into the glyph. */
    private static Outcome render(Drawable fg, Drawable bg, int size, String pkg) {
        Bitmap flat = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(flat);
        canvas.drawColor(Color.BLACK);
        drawLayer(canvas, bg, size);
        drawLayer(canvas, fg, size);

        // Average of R, G and B, as AOSP's colour matrix does.
        int[] argb = new int[size * size];
        flat.getPixels(argb, 0, size, 0, 0, size, size);
        Bitmap alpha = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8);
        int stride = alpha.getRowBytes();
        byte[] px = new byte[stride * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int c = argb[y * size + x];
                px[y * stride + x] =
                        (byte) ((((c >> 16) & 0xFF) + ((c >> 8) & 0xFF) + (c & 0xFF)) / 3);
            }
        }
        Outcome o = process(px, stride, size);
        if (o.usable) {
            alpha.copyPixelsFromBuffer(ByteBuffer.wrap(px));
            o.mask = alpha;
        } else {
            alpha.recycle();
        }
        if (Dump.wanted(pkg, "adaptive", o.problem)) {
            Dump.write(pkg, "adaptive", flat, o.mask, o.detail);
        }
        flat.recycle();
        return o;
    }

    /** Draws a layer at full layer size without disturbing the caller's bounds. */
    private static void drawLayer(Canvas c, Drawable d, int size) {
        if (d == null) return;
        Rect old = d.copyBounds();
        d.setBounds(0, 0, size, size);
        d.draw(c);
        d.setBounds(old);
    }

    /** Result of the pure pixel pass. */
    static final class Outcome {
        boolean usable;
        boolean problem;  // worth a look: skipped, kept solid, or rescued by the inner plate
        boolean viaPlate;
        boolean solid;
        String detail;
        Bitmap mask;      // set by render()
    }

    /** One mapping attempt against one background level. */
    static final class Pass {
        float coverage;
        boolean solid;

        boolean inRange() {
            return coverage >= MIN_COVER && coverage <= MAX_COVER;
        }

        boolean usable() {
            return inRange() && !solid;
        }
    }

    static final class Ring {
        int median;
        float uniform;
    }

    /**
     * Turns brightness (size rows of stride bytes) into the glyph, in place when usable.
     *
     * First attempt: the background level is AOSP's outer band (the top and bottom 1/8 of the
     * layer, outside the visible icon). If that leaves no glyph or one solid block, the icon
     * probably draws its own plate inside the layer (a tile inside the tile), so the second
     * attempt uses the level just inside the visible edge and drops the outer background
     * that shows around the plate. Pure function, testable off-device.
     */
    static Outcome process(byte[] px, int stride, int size) {
        Outcome o = new Outcome();
        int n = size;
        int[] v = new int[n * n];
        int min = 255;
        int max = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int b = px[y * stride + x] & 0xFF;
                v[y * n + x] = b;
                if (b < min) min = b;
                if (b > max) max = b;
            }
        }
        o.problem = true;
        if (min >= max) {
            o.detail = "flat image";
            return o;
        }

        int band = Math.max(1, n / 8);
        long sum = 0;
        for (int y = 0; y < band; y++) {
            for (int x = 0; x < n; x++) {
                sum += v[y * n + x] + v[(n - 1 - y) * n + x];
            }
        }
        float outer = sum / (2f * band * n);

        int margin = n / 6; // only the central 2/3 of a layer is ever visible
        int[] out = new int[n * n];
        Pass a = map(v, n, margin, outer, -1f, 0, out);
        // Ink all along the inside of the visible edge, over most of the area: that is a plate
        // with the art cut out of it, not a glyph.
        float edgeInk = ringInk(out, n);
        boolean plateLike = a.coverage >= 0.5f && edgeInk >= 0.85f;
        if (a.usable() && !plateLike) {
            store(out, px, stride, n);
            o.usable = true;
            o.problem = false;
            o.detail = "outer ref, cover " + pct(a.coverage);
            return o;
        }
        String first = (a.solid ? "outer ref solid, cover " : "outer ref cover ") + pct(a.coverage)
                + (plateLike ? ", edge " + pct(edgeInk) + " inked" : "");

        // Visible range without stray pixels: 1st to 99th percentile.
        int[] hist = new int[256];
        for (int y = margin; y < n - margin; y++) {
            for (int x = margin; x < n - margin; x++) hist[v[y * n + x]]++;
        }
        int range = percentile(hist, 0.99f) - percentile(hist, 0.01f);
        int tol = Math.max(10, Math.round(0.06f * range));
        Ring ring = ring(v, n, tol);
        float apart = Math.abs(ring.median - outer);
        String second;
        if (ring.uniform >= 0.5f && apart >= Math.max(16f, 0.12f * range)) {
            int[] out2 = new int[n * n];
            Pass b = map(v, n, margin, ring.median, outer, tol, out2);
            if (b.usable()) {
                store(out2, px, stride, n);
                o.usable = true;
                o.viaPlate = true;
                o.detail = "plate ref, cover " + pct(b.coverage) + "; " + first;
                return o;
            }
            second = (b.solid ? "plate ref solid, cover " : "plate ref cover ") + pct(b.coverage);
        } else {
            second = "no inner plate (edge " + pct(ring.uniform) + " uniform, "
                    + Math.round(apart) + " from outer)";
        }
        if (a.usable()) { // plate-like, but nothing better found
            store(out, px, stride, n);
            o.usable = true;
            o.detail = "outer ref kept; " + first + "; " + second;
            return o;
        }
        if (a.solid && a.inRange()) { // still a shape: what 0.2.1 drew
            store(out, px, stride, n);
            o.usable = true;
            o.solid = true;
            o.detail = "solid kept; " + first + "; " + second;
            return o;
        }
        o.detail = "no usable glyph; " + first + "; " + second;
        return o;
    }

    /**
     * Ink relative to a background level: pixels on the glyph side of ref are stretched so
     * that ref maps to 0 and the far extreme to 255, the other side drops out. With
     * outer >= 0, areas within tol of that level which touch the edge of the visible square
     * drop out too (the layer background showing around an inner plate).
     */
    static Pass map(int[] v, int n, int margin, float ref, float outer, int tol, int[] out) {
        int lo = margin;
        int hi = n - margin;
        boolean[] gone = outer >= 0 ? floodFromEdge(v, n, margin, outer, tol) : null;
        Pass r = new Pass();

        // The glyph is the side of ref with more contrast mass. On a light or dark background
        // that is simply the other side (as AOSP's edge flip decides); on a mid-tone one it
        // picks the dominant shape, and a few stray pixels cannot swing it.
        double up = 0;
        double down = 0;
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                int i = y * n + x;
                if (gone != null && gone[i]) continue;
                double d = v[i] - ref;
                if (d > 0) {
                    up += d;
                } else {
                    down -= d;
                }
            }
        }
        boolean bright = up >= down;

        // Stretch so ref -> 0 and the 99th percentile of the glyph side -> 255.
        int[] hist = new int[256];
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                int i = y * n + x;
                if (gone != null && gone[i]) continue;
                int d = Math.round(bright ? v[i] - ref : ref - v[i]);
                if (d > 0) hist[Math.min(255, d)]++;
            }
        }
        float span = percentile(hist, 0.99f);
        if (span < 8f) return r;
        float dead = 0.03f * span;
        float scale = 255f / (span - dead);

        int visible = (hi - lo) * (hi - lo);
        int inked = 0;
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                int i = y * n + x;
                if (gone != null && gone[i]) continue;
                float d = bright ? v[i] - ref : ref - v[i];
                if (d <= dead) continue;
                int p2 = LegacyWrapper.scurve(Math.min(255, Math.round((d - dead) * scale)));
                out[i] = p2;
                if (p2 >= 128) inked++;
            }
        }
        r.coverage = inked / (float) visible;
        r.solid = r.coverage >= 0.40f && holes(out, n, margin) <= 0.02f * inked;
        return r;
    }

    /** Smallest value at or above the given share of a histogram's samples (0 if empty). */
    static int percentile(int[] hist, float share) {
        long total = 0;
        for (int c : hist) total += c;
        if (total == 0) return 0;
        long target = (long) Math.ceil(total * share);
        long acc = 0;
        for (int b = 0; b < hist.length; b++) {
            acc += hist[b];
            if (acc >= target) return b;
        }
        return hist.length - 1;
    }

    /** Pixels within tol of level that connect to the edge of the visible square. */
    static boolean[] floodFromEdge(int[] v, int n, int margin, float level, int tol) {
        int lo = margin;
        int hi = n - margin;
        boolean[] seen = new boolean[n * n];
        int[] stack = new int[(hi - lo) * (hi - lo)];
        int sp = 0;
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                if (x != lo && x != hi - 1 && y != lo && y != hi - 1) continue;
                int i = y * n + x;
                if (!seen[i] && Math.abs(v[i] - level) <= tol) {
                    seen[i] = true;
                    stack[sp++] = i;
                }
            }
        }
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % n;
            int y = i / n;
            for (int k = 0; k < 4; k++) {
                int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0);
                int ny = y + (k == 2 ? 1 : k == 3 ? -1 : 0);
                if (nx < lo || ny < lo || nx >= hi || ny >= hi) continue;
                int j = ny * n + nx;
                if (!seen[j] && Math.abs(v[j] - level) <= tol) {
                    seen[j] = true;
                    stack[sp++] = j;
                }
            }
        }
        return seen;
    }

    /** Un-inked pixels of the visible square that are enclosed by ink (cut-outs). */
    static int holes(int[] out, int n, int margin) {
        int lo = margin;
        int hi = n - margin;
        boolean[] reach = new boolean[n * n];
        int[] stack = new int[(hi - lo) * (hi - lo)];
        int sp = 0;
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                if (x != lo && x != hi - 1 && y != lo && y != hi - 1) continue;
                int i = y * n + x;
                if (!reach[i] && out[i] < 128) {
                    reach[i] = true;
                    stack[sp++] = i;
                }
            }
        }
        while (sp > 0) {
            int i = stack[--sp];
            int x = i % n;
            int y = i / n;
            for (int k = 0; k < 4; k++) {
                int nx = x + (k == 0 ? 1 : k == 1 ? -1 : 0);
                int ny = y + (k == 2 ? 1 : k == 3 ? -1 : 0);
                if (nx < lo || ny < lo || nx >= hi || ny >= hi) continue;
                int j = ny * n + nx;
                if (!reach[j] && out[j] < 128) {
                    reach[j] = true;
                    stack[sp++] = j;
                }
            }
        }
        int holes = 0;
        for (int y = lo; y < hi; y++) {
            for (int x = lo; x < hi; x++) {
                int i = y * n + x;
                if (out[i] < 128 && !reach[i]) holes++;
            }
        }
        return holes;
    }

    /** Brightness just inside the visible area: 0.80 to 0.95 of its inscribed radius. */
    static Ring ring(int[] v, int n, int tol) {
        float c = (n - 1) / 2f;
        float big = n / 3f;
        float r0 = 0.80f * big;
        float r1 = 0.95f * big;
        int[] hist = new int[256];
        int count = 0;
        int from = Math.max(0, (int) Math.floor(c - r1));
        int to = Math.min(n - 1, (int) Math.ceil(c + r1));
        for (int y = from; y <= to; y++) {
            float dy = y - c;
            for (int x = from; x <= to; x++) {
                float dx = x - c;
                float d2 = dx * dx + dy * dy;
                if (d2 < r0 * r0 || d2 > r1 * r1) continue;
                hist[v[y * n + x]]++;
                count++;
            }
        }
        Ring r = new Ring();
        if (count == 0) return r;
        int acc = 0;
        for (int b = 0; b < 256; b++) {
            acc += hist[b];
            if (acc * 2 >= count) {
                r.median = b;
                break;
            }
        }
        int within = 0;
        for (int b = Math.max(0, r.median - tol); b <= Math.min(255, r.median + tol); b++) {
            within += hist[b];
        }
        r.uniform = within / (float) count;
        return r;
    }

    /** Share of the ring just inside the visible edge (as in ring()) that is inked. */
    static float ringInk(int[] out, int n) {
        float c = (n - 1) / 2f;
        float big = n / 3f;
        float r0 = 0.80f * big;
        float r1 = 0.95f * big;
        int count = 0;
        int inked = 0;
        int from = Math.max(0, (int) Math.floor(c - r1));
        int to = Math.min(n - 1, (int) Math.ceil(c + r1));
        for (int y = from; y <= to; y++) {
            float dy = y - c;
            for (int x = from; x <= to; x++) {
                float dx = x - c;
                float d2 = dx * dx + dy * dy;
                if (d2 < r0 * r0 || d2 > r1 * r1) continue;
                count++;
                if (out[y * n + x] >= 128) inked++;
            }
        }
        return count == 0 ? 0f : inked / (float) count;
    }

    private static void store(int[] out, byte[] px, int stride, int n) {
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                px[y * stride + x] = (byte) out[y * n + x];
            }
        }
    }

    static String pct(float f) {
        return Math.round(f * 100) + "%";
    }
}
