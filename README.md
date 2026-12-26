# CineZoom (`id.ginkgo.cinezoom`)

Native Android Camera2 + OpenGL ES 2.0 camera app, built without Gradle (also directly in Termux on ARM64). It started on the **Xiaomi Redmi Note 8 (`ginkgo`)** and now adapts to the cameras of any phone with Android 11 or newer.

## Features (v0.15.0)
- **Works with each phone's cameras:** main, ultrawide, telephoto, macro and front are recognised from their characteristics, including logical multi-cameras that reach ultrawide and tele through the zoom ratio. *Settings → Cek Kamera HP Ini* lists what every camera supports, tests them one by one and shares the report.
- **AI portrait bokeh, offline:** people are found through their faces (also small or low in the frame), any tapped object is cut out and followed, and without people the object in the middle is chosen. Uses MediaPipe BlazeFace, Selfie Segmentation and Magic Touch on LiteRT.
- **Finishing AI (optional):** after a Portrait photo or Cinematic video the blur is redone at higher quality from the untouched picture.
- **Five watermark styles:** Ginkgo, Master, Cine, Galeri, Minimal. A Live Photo's clip carries the same frame as its still.
- **Video watermarks:** Shot On, Aksi or Cine, burnt into recordings.
- **Photo series:** hold the shutter or a volume key to keep shooting until you let go.
- **Live Photo in its frame:** the clip shows exactly what the photo shows, inside the photo's own watermark frame, which stands still.
- **Detail+ photos:** a burst of 3 to 6 frames is aligned and merged for less noise and more detail, without doubling what moves, then shadows are opened up. Can be turned off in the settings.
- **Calm autofocus:** one quick search when the scene changes, at the place where it changed, then the lens is held.
- **Video stabilizer:** steers the picture with the gyroscope, matched to the time each frame was exposed, including rolling shutter. It calibrates itself to every phone and lens.
- **QR code and barcode scanner:** in Photo mode a visible code gets a yellow frame and a button that opens the link, joins the WiFi, saves the contact, searches the product and so on. Links show the real site first, and codes are read on the phone. Can be turned off in the settings.
- **Double exposure:** two shots in one photo, with the first as a ghost in the viewfinder. Average, Additive, Bright or Dark.
- **Panorama:** sweep left or right; stitched on the phone with no extra library.
- **Live Photo / Android Motion Photo (`MVIMG_*.jpg`):** Rolling in-memory H.264 + AAC ring buffer (`~1.3s` pre-shutter + `~1.1s` post-shutter) in Photo, Portrait, and Macro modes with golden `◉ LIVE` capture indicator. Packaged as a standards-compliant single JPEG (Google Motion Photo v1 + MicroVideo v1 XMP) compatible with Google Photos and CineZoom Gallery, preserving LUTs, Portrait Bokeh, Aspect Ratio, Watermark, and EXIF.
- **iPhone Photos-Style Liquid Glass Gallery & Media Viewer:** Press-and-hold (or tap floating `◉ LIVE` pill) to play Live Photos with audio; Pinch-to-Zoom (`1x–5x`), Double-Tap Zoom (`1x ↔ 2.6x`), Pan, Single-Tap immersive chrome toggle; custom floating iOS Liquid Glass Video Scrubber Player; edge-to-edge 3-column square grid gallery (`Semua · Foto · Video`, multi-select Share/Delete), inset-safe EXIF/Video Info Sheet, and detached Delete Confirmation Sheet.
- **3D Cinema LUT Studio & Dual LUT Stacking (`LUT + LUT`):** Import unlimited standard `.cube` 3D/1D LUT files from device storage (`+ IMPORT`), choose from 5 built-in cinema LUTs (`Kodak 2383`, `Teal & Orange`, `Fuji Eterna`, `CineLog Warm`, `Noir 35mm`), and stack two LUTs (`LUT 1 + LUT 2`) with independent `0%–100%` intensity ruler dials. Pre-composed into a single 32³ trilinear OpenGL ES 2.0 atlas for zero-lag 60fps viewfinder preview, MP4 video baking, and 1:1 JPEG photo color parity.
- **Zero-Stutter 4K GPU Zoom & Bidirectional Smooth `0.6x ↔ 1x ↔ 8x` Zoom:** Exponential zoom curve + 60fps spring physics (**Normal** & **Cinematic Zoom**), 60fps GPU-driven scaling on Ultrawide (`0.6x → 0.7x → 0.8x → 0.9x → 1.0x`) and 4K UHD Main lens (zero ISP twitch!), instant `0.95x` lens handoff going `1x → 0.6x`, curved rotary dial (`15mm / 26mm / 52mm`), and clean recording deck.
- **True 4K UHD (`3840 × 2160`), Hardware `1080p 60 fps` & High-Speed Slow-Motion:** Per-camera 4K availability, unlocked hardware `1080p 60 fps` via Constrained High-Speed Video on Redmi Note 8 (`ginkgo`), landscape hardware 4K encoding (`3840 × 2160` + `-90°` GL rotation), and true `CameraConstrainedHighSpeedCaptureSession` Slow-Mo.
- **Cinematic & Portrait Bokeh:** nothing is blurred when there is no subject (an empty wall or sky).
- **7 Swipeable Modes (`TIME-LAPSE` | `SLO-MO` | `CINEMATIC` | `VIDEO` | `PHOTO` | `PORTRAIT` | `MACRO`):** Dedicated hardware **Macro** lens support (`ID 22` on Redmi Note 8, with automatic `2x` close-up fallback), Camera2 AE Precapture rear LED flash + Front Retina Screen Flash, exact inset-synced Photo Aspect Ratio (`4:3` / `16:9` / `1:1`), Photo Timer (`OFF / 3s / 5s / 10s`), and Volume Button Shutter.
- **Professional Tick-Grid Ruler Dials & Auto-Hiding Leveler:** Cinema-camera tick-grid ruler sliders (`ProRulerSliderView`) with haptic clicks for **ISO**, **Shutter**, **WB Kelvin**, **Manual Focus** (+ Focus Peaking), **LUT Intensity**, and **Aperture Depth (`f/1.4–f/8.0`)**, plus an orientation-following horizon waterpass leveler that auto-hides after 1 second when level.
- **iOS 27 Liquid Glass UI & Ginkgo Optics Watermark:** Real-time OpenGL ES optical SDF refraction, live **Liquid Glass Transparency Slider**, **6-dot Controls Popover**, full floating **Liquid Glass Settings Sheet**, Leica color profiles, and white frame watermark with bespoke vector **Ginkgo Leaf + Aperture** emblem & EXIF telemetry.

## Code layout (`src/id/ginkgo/cinezoom`)
| Package | Role |
|---|---|
| `model` | State and rules: camera roles, zoom plan, settings. Testable on a desktop. |
| `view` | Screen and widgets. Reports user input through `ScreenActions`. |
| `controller` | Reacts to input and camera events; one class per feature. |
| `camera`, `gl`, `media`, `segmentation`, `lut` | Camera2, rendering, saving, bokeh matte and color engines. |

Device specific workarounds belong in `model/DeviceQuirks.java`.

Run the desktop tests with `tests/run.sh`.

## Building in Termux (ARM64, Zero Gradle)
Requires Termux packages: `openjdk-17`, `aapt2`, `d8`, `apksigner`, `zip`, `unzip`, `curl`, `python3`, and Android API 34 platform jar at `~/.local/share/android-sdk/android-34.jar`.

```bash
# Build & sign APK -> build/CineZoom.apk (the first run downloads LiteRT and ZXing)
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
- Models: [MediaPipe](https://ai.google.dev/edge/mediapipe/solutions/guide) Selfie Segmentation, BlazeFace and Magic Touch (Apache 2.0), run with [LiteRT](https://ai.google.dev/edge/litert) (Apache 2.0).
- Codes: [ZXing](https://github.com/zxing/zxing) (Apache 2.0).
- Optical Liquid Glass SDF refraction shader inspired by [QWEA0/Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) (MIT).
