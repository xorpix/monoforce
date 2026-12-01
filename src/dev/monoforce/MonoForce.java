package dev.monoforce;

import android.content.ComponentName;
import android.content.pm.PackageItemInfo;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * One UI Home themes icons inside ApplicationPackageManager.semGetDrawableForIconTray()
 * (Samsung's SemAppIconSolution, in the launcher process). For adaptive icons it asks
 * getMonochrome(); legacy (non-adaptive) icons never get that far.
 *
 *  - Adaptive icons: whenever getMonochrome() returns null inside the icon tray, answer with
 *    a generated layer (MonoGenerator). Not gated: Samsung only asks while theming.
 *  - Legacy icons: while Samsung applies the palette to app icons (colortheme_app_icon = 1),
 *    plain image icons entering the icon tray are replaced by an AdaptiveIconDrawable that
 *    carries a generated monochrome layer (LegacyWrapper).
 *  - Excluded packages (Config) are never touched.
 *  - Icons that were skipped, came out solid or needed a fallback are dumped as PNGs (Dump).
 *
 * Scope: One UI Home only. Logs (logcat and LSPosed log) are tagged MonoForce.
 */
public class MonoForce implements IXposedHookLoadPackage {

    static final String TAG = "MonoForce";
    static final String VERSION = "0.2.2";
    static final String LAUNCHER = "com.sec.android.app.launcher";
    static final int MAX_DECISION_LOGS = 1200;
    static final int MAX_OBSERVE_LOGS = 8;

    static boolean installed;
    static Class<?> sAdaptiveClass;

    static final class TrayState {
        int depth;
        int mode = -1;
        String pkg;
    }

    static final ThreadLocal<TrayState> TRAY = new ThreadLocal<TrayState>() {
        @Override
        protected TrayState initialValue() {
            return new TrayState();
        }
    };

    static final AtomicInteger trayCalls = new AtomicInteger();
    static final AtomicInteger nullInTray = new AtomicInteger();
    static final AtomicInteger nullWhileSwitchOff = new AtomicInteger();
    static final AtomicInteger nullOutside = new AtomicInteger();
    static final AtomicInteger failures = new AtomicInteger();
    static final AtomicInteger events = new AtomicInteger();
    static final ConcurrentHashMap<String, AtomicInteger> counters =
            new ConcurrentHashMap<String, AtomicInteger>();
    static final Set<String> logged =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!LAUNCHER.equals(lp.packageName)) return;
        synchronized (MonoForce.class) {
            if (installed) return;
            installed = true;
        }
        try {
            sAdaptiveClass = Class.forName("android.graphics.drawable.AdaptiveIconDrawable", false, null);
            MonoGenerator.init(sAdaptiveClass);
            LegacyWrapper.init(sAdaptiveClass);
            Class<?> apm = Class.forName("android.app.ApplicationPackageManager", false, null);
            Class<?> pm = Class.forName("android.content.pm.PackageManager", false, null);
            int tray = hookAll(apm, "semGetDrawableForIconTray", new TrayHook())
                    + hookAll(pm, "semGetDrawableForIconTray", new TrayHook());
            int mono = hookAll(sAdaptiveClass, "getMonochrome", new MonoHook());
            int observed = 0;
            for (String m : new String[] {"semGetActivityIconForIconTray",
                    "semGetApplicationIconForIconTray", "semGetBadgedIconForIconTray"}) {
                observed += hookAll(apm, m, new ObserveHook(m)) + hookAll(pm, m, new ObserveHook(m));
            }
            report("v" + VERSION + " loaded in " + lp.processName + ": icon-tray hooks=" + tray
                    + ", getMonochrome hooks=" + mono + ", observed=" + observed);
            Config.themedIcons(); // logs the switch state once at start
        } catch (Throwable t) {
            Log.e(TAG, "init failed", t);
            XposedBridge.log(TAG + ": init failed: " + Log.getStackTraceString(t));
        }
    }

    /** Hooks every non-abstract method with this name declared in the class. */
    static int hookAll(Class<?> c, String name, XC_MethodHook cb) {
        int n = 0;
        for (Method m : c.getDeclaredMethods()) {
            if (!m.getName().equals(name) || Modifier.isAbstract(m.getModifiers())) continue;
            try {
                XposedBridge.hookMethod(m, cb);
                n++;
            } catch (Throwable t) {
                report("hook failed: " + m + " -> " + t);
            }
        }
        return n;
    }

    static void report(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log(TAG + ": " + msg);
    }

    static void count(String key) {
        AtomicInteger c = counters.get(key);
        if (c == null) {
            AtomicInteger fresh = new AtomicInteger();
            c = counters.putIfAbsent(key, fresh);
            if (c == null) c = fresh;
        }
        c.incrementAndGet();
    }

    static String simple(Object o) {
        if (o == null) return "null";
        String n = o.getClass().getName();
        return n.substring(n.lastIndexOf('.') + 1);
    }

    static String describe(Object o) {
        if (o == null) return "null";
        if (o instanceof ComponentName) return ((ComponentName) o).flattenToShortString();
        if (o instanceof PackageItemInfo) return simple(o) + "(" + ((PackageItemInfo) o).packageName + ")";
        if (o instanceof String || o instanceof Number || o instanceof Boolean) return String.valueOf(o);
        return simple(o);
    }

    /** One line per app, path and outcome, so the log explains every icon without flooding. */
    static void decision(String path, String pkg, String what) {
        String key = path + ":" + pkg + ":" + what;
        if (logged.size() < MAX_DECISION_LOGS && logged.add(key)) {
            report(path + " " + pkg + " -> " + what);
        }
    }

    static final java.util.concurrent.atomic.AtomicBoolean summaryPending =
            new java.util.concurrent.atomic.AtomicBoolean();
    static android.os.Handler sMainHandler;

    /** Logs a summary 6 s after the first event of a burst, i.e. after a regeneration pass. */
    static void tick() {
        events.incrementAndGet();
        if (summaryPending.getAndSet(true)) return;
        try {
            if (sMainHandler == null) sMainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            sMainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    summaryPending.set(false);
                    summary();
                }
            }, 6000);
        } catch (Throwable t) {
            summaryPending.set(false);
        }
    }

    static void summary() {
        report("summary: tray=" + trayCalls.get()
                + " | adaptive: nullInTray=" + nullInTray.get()
                + " (while switch off=" + nullWhileSwitchOff.get() + ")"
                + " generated=" + MonoGenerator.generated.get()
                + " cacheHits=" + MonoGenerator.cacheHits.get()
                + " skipped=" + MonoGenerator.skipped.get()
                + " viaPlate=" + MonoGenerator.viaPlate.get()
                + " solidKept=" + MonoGenerator.solidKept.get()
                + " nullOutside=" + nullOutside.get()
                + " | legacy: wrapped=" + LegacyWrapper.wrapped.get()
                + " innerPlate=" + LegacyWrapper.innerPlate.get()
                + " cacheHits=" + LegacyWrapper.cacheHits.get()
                + " skipped=" + LegacyWrapper.skipped.get()
                + " | dumps=" + Dump.written.get()
                + " | failures=" + failures.get()
                + " | " + counters);
    }

    static void fail(Throwable t) {
        if (failures.incrementAndGet() <= 5) {
            Log.e(TAG, "failure", t);
            XposedBridge.log(TAG + ": failure: " + Log.getStackTraceString(t));
        }
    }

    static class TrayHook extends XC_MethodHook {
        @Override
        protected void beforeHookedMethod(MethodHookParam p) {
            TrayState s = TRAY.get();
            s.depth++;
            Object[] a = p.args;
            s.mode = (a != null && a.length > 1 && a[1] instanceof Integer) ? (Integer) a[1] : -1;
            s.pkg = (a != null && a.length > 2 && a[2] instanceof String) ? (String) a[2] : null;
            trayCalls.incrementAndGet();
            try {
                Object in = (a != null && a.length > 0) ? a[0] : null;
                count("in:" + simple(in) + "/mode" + s.mode);
                if (!(in instanceof Drawable) || sAdaptiveClass.isInstance(in)) return;

                String pkg = s.pkg != null ? s.pkg : "?";
                // Only plain image icons. Anything else (dynamic clock/calendar drawables,
                // Samsung's own composites) is left alone so it keeps working.
                Class<?> type = in.getClass();
                if (type != BitmapDrawable.class && type != VectorDrawable.class) {
                    decision("legacy", pkg, "left alone (" + type.getName() + ")");
                    return;
                }
                if (!Config.themedIcons()) {
                    decision("legacy", pkg, "not converted (switch off)");
                    return;
                }
                if (Config.excluded(s.pkg)) {
                    decision("legacy", pkg, "excluded");
                    return;
                }
                Object[] res = LegacyWrapper.wrap((Drawable) in, s.pkg);
                if (res[0] != null) a[0] = res[0];
                decision("legacy", pkg, (String) res[1]);
                tick();
            } catch (Throwable t) {
                fail(t); // the original icon goes through untouched
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            TrayState s = TRAY.get();
            if (s.depth > 0) s.depth--;
            try {
                count("out:" + simple(p.getResult()));
            } catch (Throwable ignored) {
                // diagnostics only
            }
        }
    }

    static class MonoHook extends XC_MethodHook {
        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                if (p.hasThrowable() || p.getResult() != null) return; // app ships its own
                TrayState s = TRAY.get();
                if (s.depth <= 0) {
                    nullOutside.incrementAndGet();
                    return;
                }
                String pkg = s.pkg != null ? s.pkg : "?";
                if (Config.excluded(s.pkg)) {
                    decision("adaptive", pkg, "excluded");
                    return;
                }
                nullInTray.incrementAndGet();
                if (!Config.themedIcons()) nullWhileSwitchOff.incrementAndGet(); // diagnostics
                Object[] res = MonoGenerator.create(p.thisObject, s.pkg);
                Drawable mono = (Drawable) res[0];
                if (mono != null) p.setResult(mono);
                decision("adaptive", pkg, (String) res[1]);
                tick();
            } catch (Throwable t) {
                fail(t); // the icon simply stays unthemed
            }
        }
    }

    /** Observe-only: what the other icon-tray entry points receive and return. */
    static class ObserveHook extends XC_MethodHook {
        final String name;
        final AtomicInteger calls = new AtomicInteger();

        ObserveHook(String name) {
            this.name = name;
        }

        @Override
        protected void afterHookedMethod(MethodHookParam p) {
            try {
                count(name + "->" + simple(p.getResult()));
                if (calls.incrementAndGet() > MAX_OBSERVE_LOGS) return;
                StringBuilder sb = new StringBuilder("observe ").append(name).append('(');
                if (p.args != null) {
                    for (int i = 0; i < p.args.length; i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(describe(p.args[i]));
                    }
                }
                sb.append(") -> ").append(p.hasThrowable() ? "threw " + p.getThrowable()
                        : describe(p.getResult()));
                report(sb.toString());
            } catch (Throwable ignored) {
                // diagnostics only
            }
        }
    }
}
