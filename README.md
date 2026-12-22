# CineZoom (`id.ginkgo.cinezoom`)

Native Android Camera2 + OpenGL ES 2.0 camera app built directly on Termux (ARM64) — crafted for **Xiaomi Redmi Note 8 (`ginkgo`)** on both MIUI Android 11 and AOSP Android 16/17.

## Features (v0.3.0)
- **Gradual `0.6x ↔ 1x ↔ 8x` Smooth Zoom:** Exponential zoom curve + 60fps critically damped spring physics (**Normal** & **Cinematic Zoom**), 60fps GPU-driven ultrawide scaling across `0.6x → 0.7x → 0.8x → 0.9x → 1.0x` with seamless FOV-matched lens handoff, curved rotary dial (`15mm / 26mm / 52mm`), and pinch-to-zoom.
- **True 4K UHD (`3840 × 2160`) & Hardware High-Speed Slow-Motion:** Automatic landscape hardware 4K encoding (`3840 × 2160` + `orientationHint`) with `-90°` GL encoder transform so 4K never falls back to 1080p, plus true `CameraConstrainedHighSpeedCaptureSession` (`120fps`/`240fps` or `60fps`) Slow-Motion playback at buttery 30fps.
- **Real Edge-Preserving Person-Following Cinematic & Portrait Bokeh:** Pure-Java GeoS Geodesic Foreground Propagation + `O(N)` Guided Image Filter (`PersonSegmenter`) with zero default blur on empty scenes — bokeh activates only when a person/face is detected or a subject is tapped, hugging real hair/shoulder contours.
- **iOS 27 Liquid Glass UI & Settings Sheet:** Real-time OpenGL ES optical SDF refraction, darkened outer separation edge, brighter specular rim, live **Liquid Glass Transparency Slider** (*Ultraclear ↔ Tinted*), **6-dot Controls Popover**, non-overlapping centered recording timer pill, and full floating **Liquid Glass Settings Sheet**.
- **6 Swipeable Modes (`TIME-LAPSE` | `SLO-MO` | `CINEMATIC` | `VIDEO` | `PHOTO` | `PORTRAIT`):** Scrollable Liquid Glass bottom mode rail + viewfinder swipe, Photo Aspect Ratio (`4:3` / `16:9` / `1:1`), Photo Timer (`OFF / 3s / 5s / 10s`), and Volume Button Shutter.
- **Leica Color Profiles & Ginkgo Optics Watermark:** Live OpenGL + JPEG presets (**Vibrant**, **Authentic** filmic S-curve, **B&W Natural**, **B&W High Contrast**) and clean white frame watermark featuring an original vector **Ginkgo Leaf + Aperture** emblem with real EXIF metadata (`26mm`, `f/`, shutter, ISO, timestamp).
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
- Android `versionCode` maps deterministically via `MAJOR * 10000 + MINOR * 100 + PATCH` (e.g., `0.1.0` → `100`, `0.2.0` → `200`, `0.3.0` → `300`, `1.0.0` → `10000`), ensuring clean upgrades over earlier builds.

## License & Credits
- Optical Liquid Glass SDF refraction shader inspired by [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT).
