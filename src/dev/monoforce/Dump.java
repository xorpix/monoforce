package dev.monoforce;

import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Writes what a converter saw and made as PNGs in the launcher's cache directory:
 * cache/monoforce/<package>.<path>.in.png (input art) and .out.png (glyph, black on white).
 * Automatic for icons that were skipped, came out solid or needed a fallback (up to
 * MAX_AUTO per launcher start); always for packages listed in monoforce_dump, or every
 * icon when it says "all". The directory is emptied at the first dump after a launcher start.
 */
final class Dump {

    static final int MAX_AUTO = 40;

    static final AtomicInteger written = new AtomicInteger();
    private static final AtomicInteger sAuto = new AtomicInteger();
    private static final AtomicInteger sErrors = new AtomicInteger();
    private static final Set<String> sDone =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static File sDir;

    private Dump() {
    }

    static boolean wanted(String pkg, String path, boolean problem) {
        if (sDone.contains(path + ":" + pkg)) return false;
        return Config.dumpListed(pkg) || (problem && sAuto.get() < MAX_AUTO);
    }

    static void write(String pkg, String path, Bitmap in, Bitmap mask, String detail) {
        if (!sDone.add(path + ":" + pkg)) return;
        if (!Config.dumpListed(pkg)) sAuto.incrementAndGet();
        try {
            File dir = dir();
            if (dir == null) return;
            String base = (pkg == null ? "unknown" : pkg.replaceAll("[^A-Za-z0-9._-]", "_"))
                    + "." + path;
            save(in, new File(dir, base + ".in.png"));
            if (mask != null) {
                int w = mask.getWidth();
                int h = mask.getHeight();
                Bitmap vis = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(vis);
                c.drawColor(Color.WHITE);
                Paint p = new Paint();
                p.setColor(Color.BLACK); // ALPHA_8 draws in the paint colour
                Rect all = new Rect(0, 0, w, h); // explicit rects: no density scaling
                c.drawBitmap(mask, all, all, p);
                save(vis, new File(dir, base + ".out.png"));
                vis.recycle();
            }
            written.incrementAndGet();
            MonoForce.report("dump " + base + " (" + detail + ")");
        } catch (Throwable t) {
            if (sErrors.incrementAndGet() <= 3) MonoForce.report("dump failed: " + t);
        }
    }

    private static synchronized File dir() throws Exception {
        if (sDir != null) return sDir;
        Application app = Config.app();
        if (app == null) return null;
        File dir = new File(app.getCacheDir(), "monoforce");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (f.getName().endsWith(".png") && !f.delete()) {
                    MonoForce.report("dump: could not delete " + f);
                }
            }
        }
        sDir = dir;
        MonoForce.report("dump dir: " + dir);
        return dir;
    }

    private static void save(Bitmap b, File f) throws IOException {
        try (FileOutputStream os = new FileOutputStream(f)) {
            if (!b.compress(Bitmap.CompressFormat.PNG, 100, os)) {
                throw new IOException("compress failed for " + f.getName());
            }
        }
    }
}
