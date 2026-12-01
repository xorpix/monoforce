package dev.monoforce;

import android.app.Application;
import android.content.ContentResolver;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runtime switches, read from Settings in the launcher process. Settings caches values
 * per process and invalidates them on change, so reading on every call is cheap.
 * Nothing in here throws: any failure is logged (a few times) and treated as "off".
 *
 *   colortheme_app_icon  Samsung's "apply palette to app icons" (System, mirrored in Global).
 *                        Only gates the conversion of legacy icons.
 *   monoforce_exclude    Optional, ours (Global): package names separated by commas or spaces,
 *                        e.g.  settings put global monoforce_exclude "com.foo com.bar"
 *   monoforce_dump       Optional, ours (Global): packages whose input and output are always
 *                        dumped as PNGs (see Dump), or "all".
 */
final class Config {

    static final String KEY_ICON_THEME = "colortheme_app_icon";
    static final String KEY_EXCLUDE = "monoforce_exclude";
    static final String KEY_DUMP = "monoforce_dump";

    private static Method sCurrentApplication;
    private static volatile int sLastSwitch = -2; // -2 = never read
    private static final AtomicInteger sErrors = new AtomicInteger();

    private static volatile String sExcludeRaw;
    private static volatile Set<String> sExclude = Collections.emptySet();
    private static volatile String sDumpRaw;
    private static volatile Set<String> sDump = Collections.emptySet();
    private static final AtomicBoolean sNotReadyLogged = new AtomicBoolean();

    private Config() {
    }

    /** The launcher's Application; null while the process is still starting. */
    static Application app() throws Exception {
        if (sCurrentApplication == null) {
            sCurrentApplication = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication");
        }
        return (Application) sCurrentApplication.invoke(null);
    }

    private static ContentResolver resolver() throws Exception {
        Application app = app();
        return app != null ? app.getContentResolver() : null;
    }

    private static void error(String what, Throwable t) {
        if (sErrors.incrementAndGet() <= 3) MonoForce.report("config " + what + " failed: " + t);
    }

    /**
     * True only when Samsung is applying the palette to app icons. Unknown counts as off.
     * Read on every call; before the launcher's Application exists there is nothing to read.
     */
    static boolean themedIcons() {
        int v;
        try {
            ContentResolver cr = resolver();
            if (cr == null) {
                if (sNotReadyLogged.compareAndSet(false, true)) {
                    MonoForce.report("icon palette switch not readable yet (launcher starting)");
                }
                return false;
            }
            v = Settings.System.getInt(cr, KEY_ICON_THEME, -1);
            if (v == -1) v = Settings.Global.getInt(cr, KEY_ICON_THEME, -1);
        } catch (Throwable t) {
            error("switch read", t);
            v = -1;
        }
        if (v != sLastSwitch) {
            sLastSwitch = v;
            MonoForce.report("icon palette switch now reads "
                    + (v == 1 ? "ON" : v == 0 ? "OFF" : "UNKNOWN (" + v + ")"));
        }
        return v == 1;
    }

    static boolean excluded(String pkg) {
        if (pkg == null) return false;
        String raw;
        try {
            ContentResolver cr = resolver();
            raw = cr != null ? Settings.Global.getString(cr, KEY_EXCLUDE) : null;
        } catch (Throwable t) {
            error("exclusion read", t);
            return false;
        }
        if (raw == null || raw.trim().isEmpty()) return false;
        if (!raw.equals(sExcludeRaw)) {
            Set<String> set = new HashSet<String>();
            for (String s : raw.trim().split("[,\\s]+")) {
                if (!s.isEmpty()) set.add(s);
            }
            sExclude = set;
            sExcludeRaw = raw;
        }
        return sExclude.contains(pkg);
    }

    /** True if the package is listed in monoforce_dump, or the list says "all". */
    static boolean dumpListed(String pkg) {
        String raw;
        try {
            ContentResolver cr = resolver();
            raw = cr != null ? Settings.Global.getString(cr, KEY_DUMP) : null;
        } catch (Throwable t) {
            error("dump list read", t);
            return false;
        }
        if (raw == null || raw.trim().isEmpty()) return false;
        if (!raw.equals(sDumpRaw)) {
            Set<String> set = new HashSet<String>();
            for (String s : raw.trim().split("[,\\s]+")) {
                if (!s.isEmpty()) set.add(s);
            }
            sDump = set;
            sDumpRaw = raw;
        }
        Set<String> set = sDump;
        return set.contains("all") || (pkg != null && set.contains(pkg));
    }
}
