# CineZoom (`id.ginkgo.cinezoom`)

Native Android Camera2 + OpenGL ES 2.0 camera app built directly on Termux (ARM64) — crafted for **Xiaomi Redmi Note 8 (`ginkgo`)** on both MIUI Android 11 and AOSP Android 16/17.

## Features (v1.6.0)
- **iPhone-Style Smooth Video Zoom:** Exponential zoom curve + 60fps critically damped spring physics (**Normal** & **Cinematic Slow**), curved rotary zoom wheel with haptic ticks, and pinch-to-zoom.
- **Continuous Mid-Recording `0.6x ↔ 1x` Lens Switching:** Persistent OpenGL ES 2.0 → `MediaCodec` (H.264/HEVC) + `AudioRecord` (AAC) pipeline with FOV-matched FBO crossfade (single uninterrupted `.mp4` file) and optional single-lens lock.
- **iOS 27 Liquid Glass UI:** Real-time OpenGL ES port of `QWEA0/Liquid-Glass-Android` SDF optical lens refraction, RGB chromatic dispersion, frosted backdrop blur, vibrancy, and accelerometer-driven dual-lobe specular rim highlights.
- **4 Swipeable Modes (`CINEMATIC` | `VIDEO` | `PHOTO` | `PORTRAIT`):** Swipe left/right on the viewfinder or drag the floating Liquid Glass capsule.
- **Cinematic Video & Portrait Photo Bokeh:** 2-pass separable smooth optical blur, ISP hardware face tracking, tap-to-rack-focus, and live `f/1.4 – f/8.0` depth control.
- **Leica Color Profiles & Watermark:** Live OpenGL + JPEG Leica presets (**Vibrant**, **Authentic**, **B&W Natural**, **B&W High Contrast**) and classic white Leica-style bottom watermark frame with real EXIF metadata (`26mm`, `f/`, shutter, ISO, timestamp).
- **Semi-Pro Manual Controls & Built-In Mini-Gallery:** Collapsible **PRO** drawer (ISO, Shutter Speed, WB Kelvin, Manual Focus + Focus Peaking), dual-layer stabilization (Auto Hardware EIS + Software Gyro-EIS), HQ JPEG + RAW DNG photo pipeline, and built-in `DCIM/CineZoom` gallery with EXIF/FPS inspector.

## Building in Termux (ARM64, Zero Gradle)
Requires Termux packages: `openjdk-17`, `aapt2`, `d8`, `apksigner`, `zip`, `python3`, and Android API 34 platform jar at `~/.local/share/android-sdk/android-34.jar`.

```bash
# Build & sign APK -> build/CineZoom.apk
./build.sh

# Build, install, and launch via termux-adb
./build.sh --install
```

## License & Credits
- Optical Liquid Glass SDF refraction shader inspired by [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT).
