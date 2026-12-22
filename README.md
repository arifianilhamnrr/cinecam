# CineZoom (`id.ginkgo.cinezoom`)

Native Android Camera2 + OpenGL ES 2.0 camera app built directly on Termux (ARM64) — crafted for **Xiaomi Redmi Note 8 (`ginkgo`)** on both MIUI Android 11 and AOSP Android 16/17.

## Features (v0.8.0)
- **Live Photo / Android Motion Photo (`MVIMG_*.jpg`):** Rolling in-memory H.264 + AAC ring buffer (`~1.3s` pre-shutter + `~1.1s` post-shutter) in Photo, Portrait, and Macro modes with golden `◉ LIVE` capture indicator. Packaged as a standards-compliant single JPEG (Google Motion Photo v1 + MicroVideo v1 XMP) compatible with Google Photos and CineZoom Gallery, preserving LUTs, Portrait Bokeh, Aspect Ratio, Watermark, and EXIF.
- **iPhone Photos-Style Liquid Glass Gallery & Media Viewer:** Press-and-hold (or tap floating `◉ LIVE` pill) to play Live Photos with audio and subtle zoom; Pinch-to-Zoom (`1x–5x`), Double-Tap Zoom (`1x ↔ 2.6x`), Pan, Single-Tap immersive chrome toggle; custom floating iOS Liquid Glass Video Scrubber Player; edge-to-edge 3-column square grid gallery (`Semua · Foto · Video`, multi-select Share/Delete), inset-safe EXIF/Video Info Sheet, and detached Delete Confirmation Sheet.
- **3D Cinema LUT Studio & Dual LUT Stacking (`LUT + LUT`):** Import unlimited standard `.cube` 3D/1D LUT files from device storage (`+ IMPORT`), choose from 5 built-in cinema LUTs (`Kodak 2383`, `Teal & Orange`, `Fuji Eterna`, `CineLog Warm`, `Noir 35mm`), and stack two LUTs (`LUT 1 + LUT 2`) with independent `0%–100%` intensity ruler dials. Pre-composed into a single 32³ trilinear OpenGL ES 2.0 atlas for zero-lag 60fps viewfinder preview, MP4 video baking, and 1:1 JPEG photo color parity.
- **Zero-Stutter 4K GPU Zoom & Bidirectional Smooth `0.6x ↔ 1x ↔ 8x` Zoom:** Exponential zoom curve + 60fps spring physics (**Normal** & **Cinematic Zoom**), 60fps GPU-driven scaling on Ultrawide (`0.6x → 0.7x → 0.8x → 0.9x → 1.0x`) and 4K UHD Main lens (zero ISP twitch!), instant `0.95x` lens handoff going `1x → 0.6x`, curved rotary dial (`15mm / 26mm / 52mm`), and clean recording deck.
- **True 4K UHD (`3840 × 2160`), Hardware `1080p 60 fps` & High-Speed Slow-Motion:** Per-camera 4K availability, unlocked hardware `1080p 60 fps` via Constrained High-Speed Video on Redmi Note 8 (`ginkgo`), landscape hardware 4K encoding (`3840 × 2160` + `-90°` GL rotation), and true `CameraConstrainedHighSpeedCaptureSession` Slow-Mo.
- **Real Edge-Preserving Person-Following Cinematic & Portrait Bokeh:** Pure-Java GeoS Geodesic Foreground Propagation + `O(N)` Guided Image Filter (`PersonSegmenter`) with zero blur on empty scenes — bokeh activates only when a person/face is detected or a subject is tapped.
- **7 Swipeable Modes (`TIME-LAPSE` | `SLO-MO` | `CINEMATIC` | `VIDEO` | `PHOTO` | `PORTRAIT` | `MACRO`):** Dedicated hardware **Macro** lens support (`ID 22` on Redmi Note 8, with automatic `2x` close-up fallback), Camera2 AE Precapture rear LED flash + Front Retina Screen Flash, exact inset-synced Photo Aspect Ratio (`4:3` / `16:9` / `1:1`), Photo Timer (`OFF / 3s / 5s / 10s`), and Volume Button Shutter.
- **Professional Tick-Grid Ruler Dials & Auto-Hiding Leveler:** Cinema-camera tick-grid ruler sliders (`ProRulerSliderView`) with haptic clicks for **ISO**, **Shutter**, **WB Kelvin**, **Manual Focus** (+ Focus Peaking), **LUT Intensity**, and **Aperture Depth (`f/1.4–f/8.0`)**, plus an orientation-following horizon waterpass leveler that auto-hides after 1 second when level.
- **iOS 27 Liquid Glass UI & Ginkgo Optics Watermark:** Real-time OpenGL ES optical SDF refraction, live **Liquid Glass Transparency Slider**, **6-dot Controls Popover**, full floating **Liquid Glass Settings Sheet**, Leica color profiles, and white frame watermark with bespoke vector **Ginkgo Leaf + Aperture** emblem & EXIF telemetry.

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
- Android `versionCode` maps deterministically via `MAJOR * 10000 + MINOR * 100 + PATCH` (e.g., `0.1.0` → `100`, `0.6.0` → `600`, `1.0.0` → `10000`), ensuring clean in-place upgrades over earlier builds signed with the persistent release keystore.

## License & Credits
- Optical Liquid Glass SDF refraction shader inspired by [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT).
