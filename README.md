<p align="center">
  <img src="icon.svg" width="120" alt="MonoForce icon"/>
</p>

<h1 align="center">MonoForce</h1>

<p align="center">
  <strong>Force themed (monochrome) icons in One UI Home — for every app, not just those that ship one.</strong>
</p>

<div align="center">

![LSPosed required](https://img.shields.io/badge/LSPosed-required-orange?style=flat-square)
![Android 13+](https://img.shields.io/badge/Android-13%2B-green?style=flat-square&logo=android)
![One UI 7+](https://img.shields.io/badge/One%20UI-7%2B-blue?style=flat-square)
![Scope: One UI Home](https://img.shields.io/badge/scope-One%20UI%20Home-lightgrey?style=flat-square)
[![Latest release](https://img.shields.io/github/v/release/xorpix/monoforce?style=flat-square)](https://github.com/xorpix/monoforce/releases/latest)

[Download latest release](https://github.com/xorpix/monoforce/releases/latest)

</div>

---

## What it does

Samsung's One UI Home applies a colour palette to icons when **Themed icons** is turned on — but only for apps that explicitly include a monochrome layer in their adaptive icon. Apps that don't ship one (the majority) are simply left unthemed, breaking the visual consistency of your home screen.

MonoForce hooks into the launcher's icon pipeline at `ApplicationPackageManager.semGetDrawableForIconTray()` and generates a monochrome layer on-the-fly for every app that doesn't have one.

| Icon type | What MonoForce does |
|-----------|---------------------|
| **Adaptive icons** without a monochrome layer | Hooks `AdaptiveIconDrawable.getMonochrome()` and returns a generated layer |
| **Legacy icons** (bitmap or vector, non-adaptive) | Wraps them in an `AdaptiveIconDrawable` with a generated monochrome layer, so Samsung's theming applies just like a modern icon |

The pixel analysis is derived from AOSP's [`MonochromeIconFactory`](https://android.googlesource.com/platform/frameworks/libs/systemui/+/refs/heads/main/iconloaderlib/src/com/android/launcher3/icons/MonochromeIconFactory.java) with several improvements:

- Better glyph/background separation: anchors the contrast stretch at the background level and the 99th-percentile pixel instead of the darkest/brightest
- Inner-plate rescue: retries against the icon's own inner plate when the outer-band reference gives no glyph, a solid block, or a plate, so logos on a padded square get a usable result
- Two strategies for legacy icons — *silhouette* (mostly transparent art) and *badge* (opaque art on its own plate) — chosen automatically per icon
- Cache-friendly architecture keyed on `ConstantState` so each icon is processed once per launcher session

---

## Requirements

- **[LSPosed](https://github.com/LSPosed/LSPosed)** (or a compatible fork) installed and active
- **Samsung One UI 7** or later (One UI Home, `com.sec.android.app.launcher`)
- **Android 13** (API 33) minimum

---

## Installation

1. Download `MonoForce.apk` from the [latest release](../../releases/latest)
2. Install it on the device
3. Open **LSPosed → Modules → MonoForce** → enable the module → scope: **One UI Home**
4. Force-stop the launcher (or reboot)
5. In **Settings → Display → Icon style**, enable **Themed icons**

---

## Configuration

All settings are applied via `adb shell settings` and take effect the next time the launcher loads icons — no reboot needed, but force-stopping the launcher ensures a clean load.

### Exclude packages

```sh
# Exclude one or more apps (comma- or space-separated package names)
adb shell settings put global monoforce_exclude "com.example.app com.another.app"

# Remove exclusions
adb shell settings delete global monoforce_exclude
```

### Debug dumps

MonoForce automatically saves PNG pairs (input icon, output glyph) for icons it skipped or found solid, up to 40 per launcher session, into the launcher's cache:

```
/data/data/com.sec.android.app.launcher/cache/monoforce/
```

To force-dump specific apps (or all icons):

```sh
adb shell settings put global monoforce_dump "com.example.app"
adb shell settings put global monoforce_dump "all"      # every icon
adb shell settings delete global monoforce_dump         # off
```

Restart the launcher and retrieve the files:

```sh
adb exec-out run-as com.sec.android.app.launcher tar -c cache/monoforce > monoforce-dump.tar
```

Each icon produces two files:

```
<package>.<path>.in.png   — the input drawable rendered to bitmap
<package>.<path>.out.png  — the generated glyph (black on white)
```

---

## Logging

MonoForce logs to both **logcat** (tag `MonoForce`) and the **LSPosed module log**. A rolling summary fires 6 seconds after each icon-load burst:

```
MonoForce: summary: tray=312 | adaptive: nullInTray=98 generated=91 cacheHits=7 skipped=4
           viaPlate=3 solidKept=2 nullOutside=11 | legacy: wrapped=43 innerPlate=6
           cacheHits=12 skipped=5 | dumps=0 | failures=0
```

To stream the log live:

```sh
adb logcat -s MonoForce
```

---

## Build from source

### Prerequisites

- **Android SDK** — build-tools ≥ 28 (needs `dx`), platform `android-35`
- **Java 17**

### Build

```sh
./build.sh
```

The script compiles all Java sources, dexes with `dx`, packages with `aapt`, aligns, and signs with the keystore in `keys/` (auto-generated on first run). The signed APK lands at `build/MonoForce.apk`.

### Off-device tests

The pixel-analysis logic can be exercised without a device:

```sh
# After running ./build.sh:
mkdir -p test/out
javac -cp build/classes -d test/out test/*.java
java -cp test/out:build/classes:<path-to-android.jar> LegacyTest
java -cp test/out:build/classes:<path-to-android.jar> ProcessTest
```

`ProcessTest` prints per-icon decisions (USED / skip) and probe values, mirroring what appears in the LSPosed log.

---

## How it works

```
One UI Home launches
  └─ MonoForce.handleLoadPackage()
       ├─ hooks ApplicationPackageManager.semGetDrawableForIconTray()   ← TrayHook
       ├─ hooks AdaptiveIconDrawable.getMonochrome()                     ← MonoHook
       └─ observes semGetActivity/ApplicationIconForIconTray (log only)

Icon enters the icon tray
  ├─ [Legacy icon] TrayHook.beforeHookedMethod()
  │    └─ LegacyWrapper.wrap()
  │         ├─ strategy: silhouette (alpha-based glyph) or badge (plate-contrast glyph)
  │         └─ returns AdaptiveIconDrawable(bg, fg, monoLayer)
  │
  └─ [Adaptive icon] TrayHook passes through, Samsung calls getMonochrome()
       └─ MonoHook.afterHookedMethod()  [result was null]
            └─ MonoGenerator.create()
                 ├─ renders foreground layer to ARGB_8888 bitmap
                 ├─ stretches luminance range, finds glyph/background split
                 ├─ retries via inner plate if first pass yields nothing
                 └─ returns ALPHA_8 mask wrapped in BitmapDrawable
```

Both paths cache on the foreground's `ConstantState` so each unique icon is processed only once per launcher session.

---

## Limitations

- **One UI Home only.** AOSP Launcher3, Pixel Launcher, Nova, and other third-party launchers have different icon-tray pipelines and are out of scope.
- **Samsung API dependency.** MonoForce hooks `semGetDrawableForIconTray`, a Samsung-private API present since at least One UI 5. If Samsung renames or removes it in a future release, the hooks will silently not register (the launcher starts and runs normally, icons just go unprocessed).
- **Themed icons switch.** Legacy icon conversion only happens while Samsung's `colortheme_app_icon` setting is on (the **Themed icons** toggle). Adaptive icon generation is not gated — it fires whenever Samsung calls `getMonochrome()`, which only happens while theming is active.
- **Solid or featureless icons.** Some icons (gradients, solid fills, heavily stylized marks) produce no usable glyph. These are left alone and auto-dumped for inspection.

---

## License

```
Copyright 2026 xorpix

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```

The pixel-processing code in `MonoGenerator.java` is derived from AOSP's [`MonochromeIconFactory.java`](https://android.googlesource.com/platform/frameworks/libs/systemui/+/refs/heads/main/iconloaderlib/src/com/android/launcher3/icons/MonochromeIconFactory.java), Copyright (C) 2024 The Android Open Source Project, also Apache 2.0.
