# CineZoom (`id.ginkgo.cinezoom`)

Native Android Camera2 + OpenGL ES 2.0 camera app built directly on Termux (ARM64) — crafted for **Xiaomi Redmi Note 8 (`ginkgo`)** on both MIUI Android 11 and AOSP Android 16/17.

## Features (v0.2.0)
- **iPhone-Style Smooth Video Zoom:** Exponential zoom curve + 60fps critically damped spring physics (**Normal** & **Cinematic Zoom**), curved rotary zoom dial with equivalent focal length markers (`15mm / 26mm / 52mm`) & haptic ticks, and pinch-to-zoom.
- **Smoother Continuous Mid-Recording `0.6x ↔ 1x` Lens Switching:** Persistent OpenGL ES 2.0 → `MediaCodec` (H.264/HEVC) + `AudioRecord` (AAC) pipeline with bidirectional FOV-matched FBO `smoothstep` crossfade, 2-frame AE settle, and real-time GL micro-zoom bridging.
- **iOS 27 Liquid Glass UI & Settings Sheet:** Real-time OpenGL ES optical SDF refraction, darkened outer separation edge, brighter specular rim, live **Liquid Glass Transparency Slider** (*Ultraclear ↔ Tinted*), **6-dot Controls Popover** next to the shutter, and full floating **Liquid Glass Settings Sheet**.
- **6 Swipeable Modes (`TIME-LAPSE` | `SLO-MO` | `CINEMATIC` | `VIDEO` | `PHOTO` | `PORTRAIT`):** Scrollable Liquid Glass bottom mode rail + viewfinder swipe, with selectable Time-Lapse (`5x / 15x / 30x`) and Slo-Mo (`2x / 4x`) speeds.
- **Cinematic Video & Portrait Photo Bokeh:** 2-pass separable smooth optical blur, ISP hardware face tracking, tap-to-rack-focus, and live `f/1.4 – f/8.0` depth control.
- **Refined Leica Color Profiles & Ginkgo Optics Watermark:** Live OpenGL + JPEG Leica presets (**Vibrant**, **Authentic** filmic S-curve, **B&W Natural**, **B&W High Contrast**) and white frame watermark featuring an original vector **Ginkgo Leaf + Aperture** emblem with real EXIF metadata (`26mm`, `f/`, shutter, ISO, timestamp).
- **Semi-Pro Manual Controls & Built-In Mini-Gallery:** Collapsible **PRO** drawer (ISO, Shutter Speed, WB Kelvin, Manual Focus + Focus Peaking), dual-layer stabilization (Auto Hardware EIS + Software Gyro-EIS), HQ JPEG + RAW DNG photo pipeline, and built-in `DCIM/CineZoom` gallery with EXIF/FPS inspector.

## Building in Termux (ARM64, Zero Gradle)
Requires Termux packages: `openjdk-17`, `aapt2`, `d8`, `apksigner`, `zip`, `python3`, and Android API 34 platform jar at `~/.local/share/android-sdk/android-34.jar`.

```bash
# Build & sign APK -> build/CineZoom.apk
./build.sh

# Build, install, and launch via termux-adb
./build.sh --install
```

## Versioning
This project follows [Semantic Versioning 2.0.0](https://semver.org/) (`MAJOR.MINOR.PATCH`):
- `0.y.z` — Initial development phase while core camera modes, iOS 27 Liquid Glass UI, and lens-switch optics are actively evolving (`0.1.0` baseline).
- `1.0.0` — First stable release once all target camera modes and UI polish are complete.
- Android `versionCode` maps deterministically via `MAJOR * 10000 + MINOR * 100 + PATCH` (e.g., `0.1.0` → `100`, `0.2.0` → `200`, `1.0.0` → `10000`), ensuring clean upgrades over earlier builds.

## License & Credits
- Optical Liquid Glass SDF refraction shader inspired by [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT).
