package id.ginkgo.cinezoom.gl;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.opengl.GLUtils;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import java.util.function.Supplier;

import id.ginkgo.cinezoom.lut.LutManager;
import id.ginkgo.cinezoom.model.ExposureBlend;
import id.ginkgo.cinezoom.model.HdrBalanceMath;
import id.ginkgo.cinezoom.model.SceneWatch;
import id.ginkgo.cinezoom.segmentation.FaceBox;
import id.ginkgo.cinezoom.segmentation.SceneSegmenter;
import id.ginkgo.cinezoom.segmentation.Segmenters;

/**
 * OpenGL ES 2.0 Cinema & Liquid Glass Engine:
 * 1. Persistent Camera2 -> OES SurfaceTexture -> Preview + MediaCodec continuous pipeline
 *    (allows seamless 0.6x <-> 1x mid-recording lens swap in 1 MP4 file).
 * 2. Smooth 2-Pass Separable Optical Blur (360x640 -> blurTexA -> blurTexB):
 *    - Zero ghosting / zero sparse-tap ring artifacts!
 *    - Powers BOTH natural Cinematic Mode background bokeh (baked into MP4)
 *      AND real-time frosted backdrop for Liquid Glass UI pills!
 * 3. Real QWEA0/Liquid-Glass-Android Optical Lens Shader on Preview:
 *    - Live camera SDF refraction (gravitational-lens inverse-power bevel),
 *      physical RGB chromatic dispersion, vibrancy, adaptive tint, and
 *      tilt-reactive dual-lobe specular rim highlights (preview-only, never baked into MP4!).
 */
public class GlVideoEngine {
    private static final String TAG = "CineZoom.GlEngine";

    public static final int MAX_GLASS_SHAPES = 20;

    private static final float[] FULL_QUAD = {
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
    };

    static final String VERTEX_SHADER =
            "attribute vec4 aPos;\n" +
            "attribute vec2 aTex;\n" +
            "uniform mat4 uTexMatrix;\n" +
            "uniform mat4 uLiveMatrix;\n" +
            "uniform mat4 uFrozenMatrix;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vTexFrozen;\n" +
            "varying vec2 vScreenUv;\n" +
            "void main() {\n" +
            "  gl_Position = aPos;\n" +
            "  vScreenUv = aTex;\n" +
            "  vec4 centered = vec4(aTex - 0.5, 0.0, 1.0);\n" +
            "  vec2 uvLive = (uLiveMatrix * centered).xy + 0.5;\n" +
            "  vec2 uvFrozen = (uFrozenMatrix * centered).xy + 0.5;\n" +
            "  vTexFrozen = uvFrozen;\n" +
            "  vTexOes = (uTexMatrix * vec4(uvLive, 0.0, 1.0)).xy;\n" +
            "}\n";

    // Pass 0: Copy OES -> clean display-aligned 2D texture (eliminates stMatrix rotation distortion!)
    static final String FRAGMENT_SHADER_CAPTURE_FBO =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uLiveTex;\n" +
            "varying vec2 vTexOes;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uLiveTex, vTexOes);\n" +
            "}\n";

    // Smooth 9-tap separable Gaussian blur on display-aligned 2D texture (2 passes -> creamy DSLR bokeh, 0 ghosting!)
    static final String FRAGMENT_SHADER_SEPARABLE_BLUR =
            "precision mediump float;\n" +
            "uniform sampler2D uSrcTex;\n" +
            "uniform vec2 uStep;\n" +
            "uniform float uHighlightBoost;\n" +
            "uniform sampler2D uMaskTex;\n" +
            "uniform float uMaskWeight;\n" +
            "varying vec2 vScreenUv;\n" +
            "vec3 sampleWeighted(vec2 uv, float baseW, inout float wSum) {\n" +
            "  vec3 c = texture2D(uSrcTex, clamp(uv, vec2(0.002), vec2(0.998))).rgb;\n" +
            "  float l = dot(c, vec3(0.299, 0.587, 0.114));\n" +
            "  float w = baseW * (1.0 + uHighlightBoost * smoothstep(0.68, 0.98, l));\n" +
            "  w *= mix(1.0, 0.02 + texture2D(uMaskTex, uv).r, uMaskWeight);\n" +
            "  wSum += w;\n" +
            "  return c * w;\n" +
            "}\n" +
            "void main() {\n" +
            "  float wSum = 0.0;\n" +
            "  vec3 acc = vec3(0.0);\n" +
            "  acc += sampleWeighted(vScreenUv - uStep * 4.0, 0.05, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv - uStep * 3.0, 0.09, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv - uStep * 2.0, 0.12, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv - uStep * 1.0, 0.15, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv,               0.18, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv + uStep * 1.0, 0.15, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv + uStep * 2.0, 0.12, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv + uStep * 3.0, 0.09, wSum);\n" +
            "  acc += sampleWeighted(vScreenUv + uStep * 4.0, 0.05, wSum);\n" +
            "  gl_FragColor = vec4(acc / max(0.001, wSum), 1.0);\n" +
            "}\n";

    // Main camera composition shader (Live + Lens-Swap Crossfade + Real Person-Following Segmentation Bokeh + Leica + 3D Cinema LUT + Peaking)
    private static final String FRAGMENT_SHADER_MAIN =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uLiveTex;\n" +
            "uniform sampler2D uFrozenTex;\n" +
            "uniform sampler2D uBokehTex;\n" +
            "uniform sampler2D uMaskTex;\n" +
            "uniform sampler2D uLutTex;\n" +
            "uniform float uLutEnabled;\n" +
            "uniform float uFrozenMix;\n" +
            "uniform float uPeaking;\n" +
            "uniform float uBokehStrength;\n" +
            "uniform float uGhostMode;\n" +
            "uniform float uRotateEnc90;\n" +
            "uniform float uFlipMaskX;\n" +
            "uniform vec2 uMaskScale;\n" +
            "uniform float uLeicaFilter;\n" +
            "uniform vec2 uTexelStep;\n" +
            "uniform float uAuxSharpen;\n" +
            "uniform vec3 uAuxColorGain;\n" +
            "uniform float uLiveIsAux;\n" +
            "uniform float uFrozenIsAux;\n" +
            "uniform float uHdrShadowLift;\n" +
            "uniform float uHdrHiCompress;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vTexFrozen;\n" +
            "varying vec2 vScreenUv;\n" +
            "float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }\n" +
            "vec3 matchAuxColor(vec3 c) {\n" +
            "  vec3 g = c * uAuxColorGain;\n" +
            "  // Highlight-safe soft shoulder above 0.82 so WB/luma gain never hard-clips windows to white\n" +
            "  vec3 over = max(g - vec3(0.82), vec3(0.0));\n" +
            "  g = min(g, vec3(0.82)) + over / (vec3(1.0) + over * 2.2);\n" +
            "  float l = luma(g);\n" +
            "  return clamp(mix(vec3(l), g, 1.04), 0.0, 1.0);\n" +
            "}\n" +
            "vec3 applyHdrBalance(vec3 c) {\n" +
            "  if (uHdrShadowLift <= 0.004 && uHdrHiCompress <= 0.004) return c;\n" +
            "  float lIn = max(0.0001, luma(c));\n" +
            "  float lOut = lIn;\n" +
            "  // Targeted shadow & lower-midtone recovery: lifts dark interiors without lifting bright windows\n" +
            "  if (uHdrShadowLift > 0.004) {\n" +
            "    float wShadow = 1.0 - smoothstep(0.04, 0.68, lIn);\n" +
            "    lOut = lIn * (1.0 + uHdrShadowLift * 1.15 * wShadow);\n" +
            "  }\n" +
            "  // Filmic highlight shoulder compression: keeps outdoor sky/window detail natural & colorful\n" +
            "  if (uHdrHiCompress > 0.004 && lOut > 0.62) {\n" +
            "    float hi = lOut - 0.62;\n" +
            "    lOut = 0.62 + hi / (1.0 + hi * (1.35 * uHdrHiCompress));\n" +
            "  }\n" +
            "  lOut = clamp(lOut, 0.0, 1.0);\n" +
            "  vec3 res = c * (lOut / lIn);\n" +
            "  float maxC = max(res.r, max(res.g, res.b));\n" +
            "  if (maxC > 1.0) {\n" +
            "    res = mix(vec3(lOut), res / maxC, 0.86);\n" +
            "  }\n" +
            "  return clamp(res, 0.0, 1.0);\n" +
            "}\n" +
            "vec3 applyLut3D(vec3 c) {\n" +
            "  vec3 cl = clamp(c, 0.0, 1.0);\n" +
            "  float blue = cl.b * 31.0;\n" +
            "  float s0 = floor(blue);\n" +
            "  float s1 = min(31.0, s0 + 1.0);\n" +
            "  float frac = blue - s0;\n" +
            "  float uOff = (cl.r * 31.0 + 0.5) / 1024.0;\n" +
            "  float v = (cl.g * 31.0 + 0.5) / 32.0;\n" +
            "  vec3 c0 = texture2D(uLutTex, vec2(s0 / 32.0 + uOff, v)).rgb;\n" +
            "  vec3 c1 = texture2D(uLutTex, vec2(s1 / 32.0 + uOff, v)).rgb;\n" +
            "  return mix(c0, c1, frac);\n" +
            "}\n" +
            "vec3 applyLeicaColor(vec3 c, float mode, vec2 uv) {\n" +
            "  if (mode < 0.5) return c;\n" +
            "  float l = luma(c);\n" +
            "  float vigDist = length(uv - vec2(0.5)) * 1.414;\n" +
            "  if (mode < 1.5) {\n" +
            "    // 1: LEICA VIBRANT (luminous clean colors + punchy gentle contrast)\n" +
            "    vec3 sat = mix(vec3(l), c, 1.26);\n" +
            "    sat = clamp((sat - 0.5) * 1.09 + 0.5, 0.0, 1.0);\n" +
            "    sat = vec3(sat.r * 1.025, sat.g * 1.005, sat.b * 0.99);\n" +
            "    float vig = 1.0 - smoothstep(0.62, 1.15, vigDist) * 0.14;\n" +
            "    return clamp(sat * vig, 0.0, 1.0);\n" +
            "  } else if (mode < 2.5) {\n" +
            "    // 2: LEICA AUTHENTIC (filmic S-curve deep shadows, restrained natural color, cool shadow/warm highlight split, optical vignette)\n" +
            "    vec3 sat = mix(vec3(l), c, 0.89);\n" +
            "    vec3 sCurve = sat * sat * (3.0 - 2.0 * sat);\n" +
            "    sat = mix(sat, sCurve, 0.36);\n" +
            "    sat = clamp((sat - 0.48) * 1.16 + 0.43, 0.0, 1.0);\n" +
            "    vec3 shTint = vec3(-0.014, 0.002, 0.016) * (1.0 - smoothstep(0.0, 0.45, l));\n" +
            "    vec3 hlTint = vec3(0.022, 0.008, -0.018) * smoothstep(0.52, 1.0, l);\n" +
            "    sat = clamp(sat + shTint + hlTint, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.45, 1.06, vigDist) * 0.38;\n" +
            "    return clamp(sat * vig, 0.0, 1.0);\n" +
            "  } else if (mode < 3.5) {\n" +
            "    // 3: LEICA B&W NATURAL (filmic monochrome)\n" +
            "    float bw = clamp((l - 0.49) * 1.15 + 0.47, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.54, 1.12, vigDist) * 0.22;\n" +
            "    return vec3(bw * vig);\n" +
            "  } else {\n" +
            "    // 4: LEICA B&W HIGH CONTRAST (dramatic street monochrome)\n" +
            "    float bw = clamp((l - 0.49) * 1.48 + 0.45, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.45, 1.05, vigDist) * 0.38;\n" +
            "    return vec3(bw * vig);\n" +
            "  }\n" +
            "}\n" +
            "void main() {\n" +
            "  vec4 live = texture2D(uLiveTex, vTexOes);\n" +
            "  if (uAuxSharpen > 0.01 && uFrozenMix < 0.85) {\n" +
            "    vec3 cL = texture2D(uLiveTex, vTexOes - vec2(uTexelStep.x, 0.0)).rgb;\n" +
            "    vec3 cR = texture2D(uLiveTex, vTexOes + vec2(uTexelStep.x, 0.0)).rgb;\n" +
            "    vec3 cU = texture2D(uLiveTex, vTexOes - vec2(0.0, uTexelStep.y)).rgb;\n" +
            "    vec3 cD = texture2D(uLiveTex, vTexOes + vec2(0.0, uTexelStep.y)).rgb;\n" +
            "    float hp = luma(live.rgb) - luma((cL + cR + cU + cD) * 0.25);\n" +
            "    // Noise-cored luminance detail recovery (recovers texture without amplifying flat grain)\n" +
            "    float sig = max(0.0, abs(hp) - 0.008) * sign(hp);\n" +
            "    float boost = clamp(sig * uAuxSharpen, -0.15, 0.15) * (1.0 - uFrozenMix);\n" +
            "    live.rgb = clamp(live.rgb + vec3(boost), 0.0, 1.0);\n" +
            "  }\n" +
            "  if (uLiveIsAux > 0.5) {\n" +
            "    live.rgb = matchAuxColor(live.rgb);\n" +
            "  }\n" +
            "  vec4 col = live;\n" +
            "  if (uFrozenMix > 0.001) {\n" +
            "    vec4 frz = texture2D(uFrozenTex, vTexFrozen);\n" +
            "    if (uFrozenIsAux > 0.5) {\n" +
            "      frz.rgb = matchAuxColor(frz.rgb);\n" +
            "    }\n" +
            "    col = mix(live, frz, uFrozenMix);\n" +
            "  }\n" +
            "  vec2 uprightUv = (uRotateEnc90 > 0.5) ? vec2(vScreenUv.y, 1.0 - vScreenUv.x) : vScreenUv;\n" +
            "  if (uBokehStrength > 0.005 && uFrozenMix < 0.5) {\n" +
            "    vec2 mapUv = (uFlipMaskX > 0.5) ? vec2(1.0 - uprightUv.x, uprightUv.y) : uprightUv;\n" +
            "    mapUv = (mapUv - 0.5) * uMaskScale + 0.5;\n" +
            "    float blurMask = texture2D(uMaskTex, mapUv).r;\n" +
            "    blurMask = clamp(blurMask * uBokehStrength, 0.0, 1.0);\n" +
            "    if (blurMask > 0.005) {\n" +
            "      vec4 bokeh = texture2D(uBokehTex, mapUv);\n" +
            "      col = mix(col, bokeh, blurMask);\n" +
            "    }\n" +
            "  }\n" +
            "  if (uGhostMode > 0.5) {\n" +
            "    // First half of a double exposure; same formulas as ExposureBlend\n" +
            "    vec3 ghost = texture2D(uBokehTex, uprightUv).rgb;\n" +
            "    if (uGhostMode < 1.5) col.rgb = (col.rgb + ghost) * 0.5;\n" +
            "    else if (uGhostMode < 2.5) col.rgb = 1.0 - (1.0 - col.rgb) * (1.0 - ghost);\n" +
            "    else if (uGhostMode < 3.5) col.rgb = max(col.rgb, ghost);\n" +
            "    else col.rgb = min(col.rgb, ghost);\n" +
            "  }\n" +
            "  col.rgb = applyHdrBalance(col.rgb);\n" +
            "  col.rgb = applyLeicaColor(col.rgb, uLeicaFilter, uprightUv);\n" +
            "  if (uLutEnabled > 0.5) {\n" +
            "    col.rgb = applyLut3D(col.rgb);\n" +
            "  }\n" +
            "  if (uPeaking > 0.5) {\n" +
            "    float lC = luma(col.rgb);\n" +
            "    float lR = luma(texture2D(uLiveTex, vTexOes + vec2(uTexelStep.x, 0.0)).rgb);\n" +
            "    float lD = luma(texture2D(uLiveTex, vTexOes + vec2(0.0, uTexelStep.y)).rgb);\n" +
            "    float edge = abs(lC - lR) + abs(lC - lD);\n" +
            "    if (edge > 0.14) {\n" +
            "      col.rgb = mix(col.rgb, vec3(0.25, 1.0, 0.45), 0.72);\n" +
            "    }\n" +
            "  }\n" +
            "  gl_FragColor = col;\n" +
            "}\n";

    // Authentic QWEA0/Liquid-Glass-Android Optical Lens Shader ported to OpenGL ES 2.0!
    // Draws real refractive, chromatic-dispersive, frosted, sensor-lit Liquid Glass over live camera backdrop.
    private static final String FRAGMENT_SHADER_LIQUID_GLASS =
            "precision mediump float;\n" +
            "uniform sampler2D uBackdropBlur;\n" +
            "uniform sampler2D uBackdropSharp;\n" +
            "uniform vec2 uViewport;\n" +
            "uniform vec4 uShapeRect;\n" +  // (cx, cy, halfW, halfH) in GL pixel coords (bottom-left origin)
            "uniform float uRadius;\n" +
            "uniform vec2 uLightDir;\n" +
            "uniform vec4 uGlassTint;\n" +  // RGB + alpha (e.g. warm gold or neutral clear)
            "uniform float uGlassOpacity;\n" + // iOS 27 transparency slider: 0.0=Ultraclear, 0.5=Default, 1.0=Tinted
            "varying vec2 vScreenUv;\n" +
            "float sdRoundedBox(vec2 p, vec2 b, float r) {\n" +
            "  vec2 q = abs(p) - b + r;\n" +
            "  return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "void main() {\n" +
            "  vec2 fragPx = vScreenUv * uViewport;\n" +
            "  vec2 p = fragPx - uShapeRect.xy;\n" +
            "  vec2 b = uShapeRect.zw;\n" +
            "  float r = min(uRadius, min(b.x, b.y));\n" +
            "  float d = sdRoundedBox(p, b, r);\n" +
            "  float cov = clamp(0.5 - d / 1.5, 0.0, 1.0);\n" +
            "  if (cov <= 0.004) discard;\n" +
            "  // Screen-space outward SDF normal\n" +
            "  vec2 n = vec2(\n" +
            "    sdRoundedBox(p + vec2(1.0, 0.0), b, r) - sdRoundedBox(p - vec2(1.0, 0.0), b, r),\n" +
            "    sdRoundedBox(p + vec2(0.0, 1.0), b, r) - sdRoundedBox(p - vec2(0.0, 1.0), b, r)\n" +
            "  );\n" +
            "  float nLen = length(n);\n" +
            "  n = (nLen > 0.0001) ? (n / nLen) : vec2(0.0, 1.0);\n" +
            "  // QWEA0 adaptiveLensScale & gravitational-lens inverse-power bevel profile (p = 2.0)\n" +
            "  float shortSide = min(b.x, b.y) * 2.0;\n" +
            "  float bevel = clamp(shortSide * 0.28, 8.0, 34.0);\n" +
            "  float refractPx = clamp(shortSide * 0.36, 9.0, 38.0) * (1.10 - 0.45 * uGlassOpacity);\n" +
            "  float t = clamp(-d / max(bevel, 1.0), 0.0, 1.0);\n" +
            "  float gB = 0.04; // pow(5.0, -2.0)\n" +
            "  float invPow = 1.0 / ((1.0 + 4.0 * t) * (1.0 + 4.0 * t));\n" +
            "  float slope = clamp((invPow - gB) / (1.0 - gB), 0.0, 1.0);\n" +
            "  // Inward sampling (iOS 27 uniform refraction) + subtle RGB chromatic dispersion\n" +
            "  vec2 offsetUv = (-n * (slope * refractPx)) / uViewport;\n" +
            "  float disp = 0.14 * (1.0 - 0.4 * uGlassOpacity);\n" +
            "  vec2 uvR = clamp(vScreenUv + offsetUv * (1.0 - disp * slope), vec2(0.002), vec2(0.998));\n" +
            "  vec2 uvG = clamp(vScreenUv + offsetUv,                        vec2(0.002), vec2(0.998));\n" +
            "  vec2 uvB = clamp(vScreenUv + offsetUv * (1.0 + disp * slope), vec2(0.002), vec2(0.998));\n" +
            "  // iOS 27 stronger background diffusion + crisp refracted rim\n" +
            "  float rimCrisp = smoothstep(0.28, 0.95, slope) * (0.48 - 0.20 * uGlassOpacity);\n" +
            "  vec3 blurCol = vec3(\n" +
            "    texture2D(uBackdropBlur, uvR).r,\n" +
            "    texture2D(uBackdropBlur, uvG).g,\n" +
            "    texture2D(uBackdropBlur, uvB).b\n" +
            "  );\n" +
            "  vec3 sharpCol = vec3(\n" +
            "    texture2D(uBackdropSharp, uvR).r,\n" +
            "    texture2D(uBackdropSharp, uvG).g,\n" +
            "    texture2D(uBackdropSharp, uvB).b\n" +
            "  );\n" +
            "  vec3 col = mix(blurCol, sharpCol, rimCrisp);\n" +
            "  // QWEA0 Vibrancy saturation boost (protect highlights & already-saturated colors)\n" +
            "  float lum = dot(col, vec3(0.2126, 0.7152, 0.0722));\n" +
            "  float satNow = max(col.r, max(col.g, col.b)) - min(col.r, min(col.g, col.b));\n" +
            "  float room = 1.0 - smoothstep(0.2, 0.85, satNow);\n" +
            "  float hl = 1.0 - smoothstep(0.75, 0.98, lum);\n" +
            "  float vib = 1.0 + 0.34 * mix(0.3, 1.0, room * hl);\n" +
            "  col = clamp(mix(vec3(lum), col, vib), vec3(0.0), vec3(1.0));\n" +
            "  // iOS 27 Liquid Glass transparency slider: 0.14 (Ultraclear) .. 0.42 (Default) .. 0.76 (Tinted)\n" +
            "  float baseDark = mix(0.14, 0.76, clamp(uGlassOpacity, 0.0, 1.0));\n" +
            "  col = mix(col, vec3(0.07, 0.07, 0.10), baseDark);\n" +
            "  if (uGlassTint.a > 0.005) {\n" +
            "    vec3 absorbed = col * mix(vec3(1.0), uGlassTint.rgb, 0.75);\n" +
            "    vec3 scattered = uGlassTint.rgb * (0.44 * (1.0 - lum));\n" +
            "    col = mix(col, clamp(absorbed + scattered, vec3(0.0), vec3(1.0)), uGlassTint.a);\n" +
            "  }\n" +
            "  // iOS 27 darkened outer separation edge + brighter dual-lobe specular inner rim\n" +
            "  float outerDark = clamp(1.0 - abs(d + 0.4) / 1.8, 0.0, 1.0) * cov;\n" +
            "  col *= (1.0 - outerDark * 0.28);\n" +
            "  float facing = dot(n, -uLightDir);\n" +
            "  float lobeF = pow(max(facing, 0.0), 4.0);\n" +
            "  float lobeB = pow(max(-facing, 0.0), 4.0);\n" +
            "  float bandW = clamp(bevel * 0.30, 2.0, 8.0);\n" +
            "  float glowIn = clamp((-d - 1.2) / 2.2, 0.0, 1.0);\n" +
            "  float glow = glowIn * pow(clamp(1.0 - (-d - 3.0) / bandW, 0.0, 1.0), 1.5) * cov;\n" +
            "  float hair = clamp(1.0 - abs(d + 1.4) / 2.1, 0.0, 1.0) * cov;\n" +
            "  float spec = hair * 0.84 * (lobeF + lobeB) + glow * 0.18 * lobeF + hair * 0.16;\n" +
            "  col = clamp(col + vec3(spec), vec3(0.0), vec3(1.0));\n" +
            "  gl_FragColor = vec4(col, cov);\n" +
            "}\n";

    public static final int DUAL_CAM_OFF = 0;
    public static final int DUAL_CAM_PIP = 1;
    public static final int DUAL_CAM_SPLIT = 2;

    static final String FRAGMENT_SHADER_OVERLAY =
            "precision mediump float;\n" +
            "uniform sampler2D uOverlay;\n" +
            "uniform float uRotated;\n" +
            "varying vec2 vScreenUv;\n" +
            "void main() {\n" +
            "  vec2 uv = (uRotated > 0.5) ? vec2(vScreenUv.y, 1.0 - vScreenUv.x) : vScreenUv;\n" +
            "  gl_FragColor = texture2D(uOverlay, vec2(uv.x, 1.0 - uv.y));\n" +
            "}\n";

    // Dual Cam secondary layer shader (Bubble PiP with smooth SDF rounded corners + glass rim, or crisp 50/50 Split)
    private static final String FRAGMENT_SHADER_DUAL_PIP =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uLiveTex;\n" +
            "uniform sampler2D uLutTex;\n" +
            "uniform float uLutEnabled;\n" +
            "uniform float uLeicaFilter;\n" +
            "uniform float uRotateEnc90;\n" +
            "uniform vec2 uBoxSize;\n" +
            "uniform float uCornerRadius;\n" +
            "uniform float uBorderPx;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vScreenUv;\n" +
            "float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }\n" +
            "vec3 applyLut3D(vec3 c) {\n" +
            "  vec3 cl = clamp(c, 0.0, 1.0);\n" +
            "  float blue = cl.b * 31.0;\n" +
            "  float s0 = floor(blue);\n" +
            "  float s1 = min(31.0, s0 + 1.0);\n" +
            "  float frac = blue - s0;\n" +
            "  float uOff = (cl.r * 31.0 + 0.5) / 1024.0;\n" +
            "  float v = (cl.g * 31.0 + 0.5) / 32.0;\n" +
            "  vec3 c0 = texture2D(uLutTex, vec2(s0 / 32.0 + uOff, v)).rgb;\n" +
            "  vec3 c1 = texture2D(uLutTex, vec2(s1 / 32.0 + uOff, v)).rgb;\n" +
            "  return mix(c0, c1, frac);\n" +
            "}\n" +
            "vec3 applyLeicaColor(vec3 c, float mode, vec2 uv) {\n" +
            "  if (mode < 0.5) return c;\n" +
            "  float l = luma(c);\n" +
            "  float vigDist = length(uv - vec2(0.5)) * 1.414;\n" +
            "  if (mode < 1.5) {\n" +
            "    vec3 sat = mix(vec3(l), c, 1.26);\n" +
            "    sat = clamp((sat - 0.5) * 1.09 + 0.5, 0.0, 1.0);\n" +
            "    sat = vec3(sat.r * 1.025, sat.g * 1.005, sat.b * 0.99);\n" +
            "    float vig = 1.0 - smoothstep(0.62, 1.15, vigDist) * 0.14;\n" +
            "    return clamp(sat * vig, 0.0, 1.0);\n" +
            "  } else if (mode < 2.5) {\n" +
            "    vec3 sat = mix(vec3(l), c, 0.89);\n" +
            "    vec3 sCurve = sat * sat * (3.0 - 2.0 * sat);\n" +
            "    sat = mix(sat, sCurve, 0.36);\n" +
            "    sat = clamp((sat - 0.48) * 1.16 + 0.43, 0.0, 1.0);\n" +
            "    vec3 shTint = vec3(-0.014, 0.002, 0.016) * (1.0 - smoothstep(0.0, 0.45, l));\n" +
            "    vec3 hlTint = vec3(0.022, 0.008, -0.018) * smoothstep(0.52, 1.0, l);\n" +
            "    sat = clamp(sat + shTint + hlTint, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.45, 1.06, vigDist) * 0.38;\n" +
            "    return clamp(sat * vig, 0.0, 1.0);\n" +
            "  } else if (mode < 3.5) {\n" +
            "    float bw = clamp((l - 0.49) * 1.15 + 0.47, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.54, 1.12, vigDist) * 0.22;\n" +
            "    return vec3(bw * vig);\n" +
            "  } else {\n" +
            "    float bw = clamp((l - 0.49) * 1.48 + 0.45, 0.0, 1.0);\n" +
            "    float vig = 1.0 - smoothstep(0.45, 1.05, vigDist) * 0.38;\n" +
            "    return vec3(bw * vig);\n" +
            "  }\n" +
            "}\n" +
            "void main() {\n" +
            "  float alpha = 1.0;\n" +
            "  float borderMix = 0.0;\n" +
            "  if (uCornerRadius > 0.5) {\n" +
            "    vec2 p = (vScreenUv - vec2(0.5)) * uBoxSize;\n" +
            "    vec2 halfB = uBoxSize * 0.5 - vec2(1.5);\n" +
            "    float r = min(uCornerRadius, min(halfB.x, halfB.y));\n" +
            "    vec2 q = abs(p) - halfB + vec2(r);\n" +
            "    float d = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "    alpha = clamp(0.5 - d / 1.5, 0.0, 1.0);\n" +
            "    if (alpha <= 0.004) discard;\n" +
            "    if (uBorderPx > 0.1) {\n" +
            "      borderMix = clamp(1.0 - abs(d + uBorderPx * 0.5) / max(1.0, uBorderPx), 0.0, 1.0);\n" +
            "    }\n" +
            "  }\n" +
            "  vec3 col = texture2D(uLiveTex, vTexOes).rgb;\n" +
            "  vec2 uprightUv = (uRotateEnc90 > 0.5) ? vec2(vScreenUv.y, 1.0 - vScreenUv.x) : vScreenUv;\n" +
            "  col = applyLeicaColor(col, uLeicaFilter, uprightUv);\n" +
            "  if (uLutEnabled > 0.5) {\n" +
            "    col = applyLut3D(col);\n" +
            "  }\n" +
            "  col = mix(col, vec3(1.0), borderMix * 0.72);\n" +
            "  gl_FragColor = vec4(col, alpha);\n" +
            "}\n";

    public interface SurfaceReadyCallback {
        void onCameraSurfaceReady(SurfaceTexture surfaceTexture, Surface cameraSurface);
    }

    public static class GlassShape {
        public float leftPx, topPx, rightPx, bottomPx, radiusPx;
        public float tintR, tintG, tintB, tintA;

        public GlassShape(float l, float t, float r, float b, float radiusPx, int argbTint) {
            this.leftPx = l;
            this.topPx = t;
            this.rightPx = r;
            this.bottomPx = b;
            this.radiusPx = radiusPx;
            this.tintA = ((argbTint >>> 24) & 0xFF) / 255f;
            this.tintR = ((argbTint >>> 16) & 0xFF) / 255f;
            this.tintG = ((argbTint >>> 8) & 0xFF) / 255f;
            this.tintB = (argbTint & 0xFF) / 255f;
        }
    }

    /** Tells when a bokeh subject appears or disappears. */
    public interface SubjectListener {
        void onSubjectChanged(boolean present);
    }

    /** Receives upright copies of whole camera frames, at its own pace. */
    public interface FrameTap {
        /** Asked on the GL thread before each copy; return false while still busy. */
        boolean wantsFrame();

        /** Where to put the next frame; override to reuse memory. */
        default byte[] buffer(int size) {
            return new byte[size];
        }

        /** @param rgba bottom-up pixels as read from OpenGL */
        void onFrame(byte[] rgba);
    }

    public interface FaceListener {
        void onFaceChanged(boolean hasFace, float normX, float normY, float normW, float normH);
    }

    private final GyroStabilizer gyroStabilizer;
    private HandlerThread glThread;
    private Handler glHandler;
    private HandlerThread segThread;
    private Handler segHandler;

    private EglCore eglCore;
    private EGLSurface previewEglSurface;
    private EGLSurface encoderEglSurface;

    private int previewW = 1080;
    private int previewH = 1920;
    // Active WYSIWYG preview sub-rect inside previewW x previewH (16:9, 4:3, or 1:1; 0 = full surface)
    private int vpLeft = 0;
    private int vpTop = 0;
    private int vpW = 0;
    private int vpH = 0;
    private int encoderW = 1920;
    private int encoderH = 1080;
    private int cameraBufW = 1920;
    private int cameraBufH = 1080;
    private boolean frontMirrored = false;
    private volatile boolean frontPreviewMirror = true;

    /** When false the front-camera preview is shown un-mirrored (WYSIWYG with a non-mirrored photo). */
    public void setFrontPreviewMirror(boolean mirror) {
        frontPreviewMirror = mirror;
    }

    private int oesTexId = 0;
    private volatile SurfaceTexture cameraSurfaceTexture;
    private Surface cameraSurface;
    private boolean hasFrame = false;

    // Dual-lens concurrent input slots (slot 0 + slot 1) for zero-delay live 0.6x <-> 1x switch
    private final int[] oesTexIds = new int[2];
    private final SurfaceTexture[] slotSurfaceTextures = new SurfaceTexture[2];
    private final Surface[] slotSurfaces = new Surface[2];
    private final float[][] slotStMatrices = { new float[16], new float[16] };
    private final int[] slotBufW = { 1920, 1920 };
    private final int[] slotBufH = { 1080, 1080 };
    private final boolean[] slotHasFrame = { false, false };
    private final boolean[] slotIsFront = { false, false };
    private int activeSlot = 0;
    private int outgoingSlot = 0;
    private int outgoingBufW = 1920;
    private int outgoingBufH = 1080;
    private boolean outgoingIsFront = false;
    private boolean liveCrossfade = false;
    private boolean outgoingWasAux = false;
    private boolean outgoingGpuMain = false;
    private float outgoingBaseZoom = 0.6f;

    // Dual Cam Video compositing (Bubble PiP or 50/50 Split Atas-Bawah, baked into both Preview and MP4!)
    private volatile int dualCamMode = DUAL_CAM_OFF;
    private volatile boolean dualCamSwapped = false;

    /** Receives smooth highlight-protect Auto-EV trim (in stops <= 0) from the live GL frame meter. */
    public interface HdrExposureListener {
        void onAutoHdrEvChanged(float evStops);
    }

    // Live Ultrawide <-> Main bidirectional midtone WB/luma + optical parallax/scale calibration + HDR highlight protection
    private static final int MATCH_SIZE = 32;
    private final float[] auxColorGain = {
            HdrBalanceMath.DEFAULT_UW_R,
            HdrBalanceMath.DEFAULT_UW_G,
            HdrBalanceMath.DEFAULT_UW_B
    };
    private int colorMatchFbo = 0, colorMatchTex = 0;
    private ByteBuffer colorMatchBuf;
    private final byte[] colorMatchMainPx = new byte[MATCH_SIZE * MATCH_SIZE * 4];
    private final byte[] colorMatchUwPx = new byte[MATCH_SIZE * MATCH_SIZE * 4];
    private final byte[] hdrMeterPx = new byte[MATCH_SIZE * MATCH_SIZE * 4];
    private long lastColorMatchMs = 0L;
    private long lastHdrMeterMs = 0L;
    // Real-time smoothed optical parallax & FOV scale between Ultrawide and Main
    private float alignedUvShiftX = 0f;
    private float alignedUvShiftY = 0f;
    private float alignedUwScaleMul = 1.0f;
    private boolean swapParallaxActive = false;
    private float swapStartUvX = 0f;
    private float swapStartUvY = 0f;
    private volatile boolean hdrBalanceEnabled = true;
    private volatile HdrExposureListener hdrExposureListener;
    private float hdrEvStops = 0f;
    private float lastReportedHdrEv = 0f;
    private float curHdrShadowLift = 0f;
    private float targetHdrShadowLift = 0f;
    private float curHdrHiCompress = 0f;
    private float targetHdrHiCompress = 0f;

    // FBOs:
    // 1. frozenTex (lens-swap crossfade)
    // 2. sharpBackdropTex (display-aligned sharp preview backdrop for blur & Liquid Glass refraction)
    // 3. blurTexA + blurTexB (2-pass smooth separable optical blur for Cinematic Bokeh AND Liquid Glass!)
    // 4. segTex + maskTex (live frame readback + SceneSegmenter matte)
    private int fboFrozenId = 0, frozenTexId = 0;
    private int fboSharpId = 0, sharpTexId = 0;
    private int fboBlurAId = 0, blurTexAId = 0;
    private int fboBlurBId = 0, blurTexBId = 0;
    private int fboSegId = 0, segTexId = 0, maskTexId = 0;
    private int lutTexId = 0;

    private static final int FROZEN_W = 1080, FROZEN_H = 1920;
    private static final int BLUR_W = 360, BLUR_H = 640;
    /** Width of the frame copy the segmenter looks at; its height follows the preview. */
    private static final int SEG_WIDTH = 384, SEG_MAX_HEIGHT = 864;

    private int mainProgram = 0;
    private int fboProgram = 0;
    private int blurProgram = 0;
    private int liquidGlassProgram = 0;
    private int dualPipProgram = 0;
    private FloatBuffer quadBuf;

    private float[] stMatrix = slotStMatrices[0];
    private final float[] liveMatrix = new float[16];
    private final float[] frozenMatrix = new float[16];
    private final float[] secondaryMatrix = new float[16];
    private final float[] identityMatrix = new float[16];

    // Lens transition + Ultrawide GPU zoom state (smooth gradual 0.6x -> 0.7x -> 0.8x -> 0.9x -> 1.0x!)
    private boolean waitingForNewLensFrame = false;
    private boolean newLensSignaled = false;
    private int settleFramesRemaining = 0;
    private boolean crossfading = false;
    private long crossfadeStartMs = 0L;
    private static final long CROSSFADE_DURATION_MS = 220L;
    private static final long LIVE_CROSSFADE_DURATION_MS = 210L;
    private static final long MAIN_TO_UW_CROSSFADE_MS = 195L;
    private long activeCrossfadeDurationMs = CROSSFADE_DURATION_MS;
    private float frozenBaseGlobalZoom = 1.0f;
    private float frozenSourceScale = 1.0f;
    private volatile float liveGlobalZoom = 1.0f;
    private volatile float appliedIspGlobalZoom = 1.0f;
    private volatile boolean auxLensActive = false;
    private volatile boolean gpuZoomForMain = false;
    private volatile float auxLensBaseZoom = 0.6f;

    // Timestamp-matched per-frame ISP zoom ring buffer (bridges Camera2 pipeline lag on Main cleanly!)
    private static final int ISP_ZOOM_RING = 24;
    private final Object ispZoomLock = new Object();
    private final long[] ispZoomTs = new long[ISP_ZOOM_RING];
    private final float[] ispZoomVal = new float[ISP_ZOOM_RING];
    private int ispZoomWriteIdx = 0;
    private volatile float latestDeliveredIspZoom = 1.0f;
    private volatile float currentFrameIspZoom = 1.0f;
    private float outgoingStartIspZoom = 1.0f;
    private float lastGyroGlobalZoom = 1.0f;
    private long currentFrameTs = 0L;

    // Focus peaking, Leica real-time color grading, 3D Cinema LUT & iOS 27 Liquid Glass transparency slider
    private volatile boolean focusPeakingActive = false;
    private volatile int leicaFilterMode = 0;
    private volatile float liquidGlassTint = 0.50f;
    private final Object lutLock = new Object();
    private byte[] pendingLutBytes = null;
    private volatile boolean lutDirty = false;
    private volatile boolean lutActive = false;
    private ByteBuffer lutUploadBuf;

    // Real Person-Following Cinematic / Portrait Bokeh state (top-left origin normalized coords)
    private volatile boolean cinematicBokehEnabled = false;
    private volatile float cinematicFStop = 2.0f;
    private volatile float targetCineX = 0.5f;
    private volatile float targetCineY = 0.45f;
    private volatile float targetCineW = 0.28f;
    private volatile float targetCineH = 0.25f;
    private volatile boolean targetIsFace = false;
    private volatile boolean targetIsManualSubject = false;
    private volatile FaceListener faceListener;
    private volatile SubjectListener subjectListener;
    private volatile boolean reportPresence = false;
    // GL thread only: watermark laid over the encoded frames
    private Bitmap overlayBitmap;
    private Rect overlayContent;
    private int overlayTex = 0, overlayProgram = 0;
    private boolean overlayDirty = false;
    // Tight non-transparent portrait UV bounds [left, bottom, width, height] to scissor 4K watermark blending
    private boolean overlayUseScissor = false;
    private float ovLeft = 0f, ovBottom = 0f, ovWidth = 1f, ovHeight = 1f;
    // GL thread only: 0 = no ghost, else ExposureBlend ordinal + 1
    private int ghostMode = 0;
    private int ghostFbo = 0, ghostTex = 0;
    private volatile FrameTap frameTap;
    private int gyroFbo = 0, gyroTex = 0;
    private ByteBuffer gyroBuf;
    private final byte[] gyroPixels = new byte[GyroCalibrator.WIDTH * GyroCalibrator.HEIGHT * 4];
    private volatile long usualDelayNs = -1L; // between exposure and arrival of a frame
    private int frameTapW = 0, frameTapH = 0;
    private boolean frameTapZoomed = false;
    private FrameTap frameTapDrawn;

    // Small copies for noticing scene changes: the whole picture above, a piece of its middle below
    private static final long SCENE_INTERVAL_MS = 120L;
    private static final long SCENE_RECORDING_INTERVAL_MS = 450L;
    private volatile SceneListener sceneListener;
    private int sceneFbo = 0, sceneTex = 0, patchFbo = 0, patchTex = 0;
    private ByteBuffer sceneBuf;
    private final byte[] sceneSmall = new byte[SceneWatch.SMALL_W * SceneWatch.SMALL_H * 4];
    private final byte[] scenePatch = new byte[SceneWatch.PATCH * SceneWatch.PATCH * 4];
    private boolean sceneDrawn = false;
    private boolean patchDrawn = false;
    private int patchTurn = 0;
    private long lastSceneMs = 0L;
    private int frameTapFbo = 0, frameTapTex = 0;
    private ByteBuffer frameTapBuf;
    private final Supplier<SceneSegmenter> segmenterSource;
    private SceneSegmenter segmenter; // segmentation thread only
    private volatile boolean resetSegmenter = false;
    private volatile boolean cleanEncoder = false;

    // GL thread
    private int segW = 0, segH = 0;
    private ByteBuffer segReadBuf;
    private int maskTexW = 0, maskTexH = 0;
    private ByteBuffer maskUploadBuf;
    // handed from the segmentation thread to the GL thread
    private final Object maskLock = new Object();
    private byte[] pendingMask;
    private int pendingMaskW, pendingMaskH;
    private volatile boolean segInFlight = false;
    private volatile boolean maskNeedsUpload = false;
    private volatile boolean segHasValidMask = false;
    private boolean segHadSubject = false; // segmentation thread only
    private int segFrameTick = 0;
    private float curBokehAlpha = 0f;

    // QWEA0 Liquid Glass shapes rendered on Preview
    private volatile GlassShape[] glassShapes = new GlassShape[0];
    private long lastBlurBackdropMs = 0L;
    private boolean outgoingDirty = false;

    // Encoder state (supports normal, True 4K landscape -90deg rotation, Time-Lapse, and True High-Speed Slo-Mo!)
    private Runnable onEncoderFrameRendered;
    private long recordingStartNs = 0L;
    private long lastEncoderWallNs = 0L;
    private long lastEncoderPtsNs = -1L;
    private volatile long lastPreviewWallNs = 0L;
    private int targetEncoderFps = 30;
    private int timeLapseStride = 1;       // >1 for Time-Lapse (capture 1 of every N frames)
    private int timeLapseFrameCounter = 0;
    private long encodedFrameCount = 0L;
    private float slowMoTimeScale = 1.0f;  // fallback PTS multiplier when sensor only supports 30fps
    private boolean trueHighSpeedSlowMo = false;
    private int slowMoFrameSkip = 1;       // e.g. 1 for 120fps->4x@30fps, 2 for 120fps->2x@30fps
    private float slowMoPtsMultiplier = 1.0f;
    private int slowMoIncomingCounter = 0;
    private boolean encoderRotateLandscape90 = false;
    private volatile boolean bridgeTickerRunning = false;
    private volatile boolean zoomPreviewPending = false;

    private final Runnable zoomPreviewTickRunnable = new Runnable() {
        @Override
        public void run() {
            zoomPreviewPending = false;
            if (!hasFrame || eglCore == null || previewEglSurface == null) return;
            renderPreviewOnly(System.nanoTime());
        }
    };

    private final Runnable bridgeTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!bridgeTickerRunning) return;
            if (waitingForNewLensFrame) {
                renderAllOutputs(System.nanoTime());
                glHandler.postDelayed(this, 16L);
            } else {
                bridgeTickerRunning = false;
            }
        }
    };

    public GlVideoEngine(GyroStabilizer gyroStabilizer, Supplier<SceneSegmenter> segmenterSource) {
        this.gyroStabilizer = gyroStabilizer;
        this.segmenterSource = segmenterSource;
        Matrix.setIdentityM(slotStMatrices[0], 0);
        Matrix.setIdentityM(slotStMatrices[1], 0);
        stMatrix = slotStMatrices[0];
        Matrix.setIdentityM(identityMatrix, 0);
        quadBuf = ByteBuffer.allocateDirect(FULL_QUAD.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        quadBuf.put(FULL_QUAD);
        quadBuf.position(0);
        lutUploadBuf = ByteBuffer.allocateDirect(LutManager.ATLAS_BYTES).order(ByteOrder.nativeOrder());
    }

    public void setFaceListener(FaceListener listener) {
        this.faceListener = listener;
    }

    public void setSubjectListener(SubjectListener listener) {
        this.subjectListener = listener;
    }

    /** Secondary OES input surface (slot 1) for concurrent dual-lens live switching. */
    public Surface getSecondaryCameraSurface() {
        return slotSurfaces[1];
    }

    public void start(SurfaceReadyCallback callback) {
        segThread = new HandlerThread("CineZoomSeg");
        segThread.start();
        segHandler = new Handler(segThread.getLooper());

        glThread = new HandlerThread("CineZoomGL");
        glThread.start();
        glHandler = new Handler(glThread.getLooper());
        glHandler.post(() -> {
            eglCore = new EglCore();
            initGlResources();
            for (int i = 0; i < 2; i++) {
                final int slot = i;
                slotSurfaceTextures[i] = new SurfaceTexture(oesTexIds[i]);
                slotSurfaceTextures[i].setDefaultBufferSize(slotBufW[i], slotBufH[i]);
                slotSurfaceTextures[i].setOnFrameAvailableListener(st -> onSlotFrameAvailable(slot), glHandler);
                slotSurfaces[i] = new Surface(slotSurfaceTextures[i]);
            }
            activeSlot = 0;
            oesTexId = oesTexIds[0];
            stMatrix = slotStMatrices[0];
            cameraSurfaceTexture = slotSurfaceTextures[0];
            cameraSurface = slotSurfaces[0];
            if (callback != null) {
                callback.onCameraSurfaceReady(cameraSurfaceTexture, cameraSurface);
            }
        });
    }

    public void setPreviewSurface(Surface surface, int width, int height) {
        if (glHandler == null) return;
        if (surface == null) {
            final Object lock = new Object();
            boolean posted = glHandler.post(() -> {
                try {
                    if (previewEglSurface != null && eglCore != null) {
                        eglCore.destroySurface(previewEglSurface);
                        previewEglSurface = null;
                    }
                } finally {
                    synchronized (lock) {
                        lock.notifyAll();
                    }
                }
            });
            if (posted) {
                synchronized (lock) {
                    try {
                        lock.wait(450);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
            return;
        }
        glHandler.post(() -> {
            if (eglCore == null) return;
            if (previewEglSurface != null) {
                eglCore.destroySurface(previewEglSurface);
                previewEglSurface = null;
            }
            if (surface.isValid()) {
                try {
                    surface.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
                } catch (Exception ignored) {
                }
                previewW = Math.max(1, width);
                previewH = Math.max(1, height);
                previewEglSurface = eglCore.createWindowSurface(surface);
                if (hasFrame && previewEglSurface != null) {
                    renderAllOutputs(System.nanoTime());
                }
            }
        });
    }

    /** Sets the exact WYSIWYG preview rect (16:9, 4:3, or 1:1) inside previewW x previewH. */
    public void setPreviewFrameRect(int left, int top, int width, int height) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            vpLeft = Math.max(0, left);
            vpTop = Math.max(0, top);
            vpW = Math.max(0, width);
            vpH = Math.max(0, height);
            if (hasFrame && previewEglSurface != null) {
                renderAllOutputs(System.nanoTime());
            }
        });
    }

    private int activePreviewW() {
        return (vpW > 0 && vpH > 0) ? vpW : previewW;
    }

    private int activePreviewH() {
        return (vpW > 0 && vpH > 0) ? vpH : previewH;
    }

    /** Live-calibrated RGB gain matching Ultrawide color/tint to the Main sensor. */
    public float[] getAuxColorGain() {
        synchronized (auxColorGain) {
            return new float[]{auxColorGain[0], auxColorGain[1], auxColorGain[2]};
        }
    }

    public void setHdrExposureListener(HdrExposureListener listener) {
        this.hdrExposureListener = listener;
    }

    public void setHdrBalanceEnabled(boolean enabled) {
        this.hdrBalanceEnabled = enabled;
        if (!enabled && glHandler != null) {
            glHandler.post(() -> {
                hdrEvStops = 0f;
                lastReportedHdrEv = 0f;
                targetHdrShadowLift = 0f;
                targetHdrHiCompress = 0f;
                curHdrShadowLift = 0f;
                curHdrHiCompress = 0f;
                HdrExposureListener l = hdrExposureListener;
                if (l != null) l.onAutoHdrEvChanged(0f);
            });
        }
    }

    /** Configures Dual Cam compositing (DUAL_CAM_OFF, DUAL_CAM_PIP bubble, or DUAL_CAM_SPLIT 50/50). */
    public void setDualCamMode(int mode, boolean swapped) {
        this.dualCamMode = (mode == DUAL_CAM_PIP || mode == DUAL_CAM_SPLIT) ? mode : DUAL_CAM_OFF;
        this.dualCamSwapped = swapped && this.dualCamMode != DUAL_CAM_OFF;
        if (glHandler != null) {
            glHandler.post(() -> {
                if (hasFrame && previewEglSurface != null) {
                    renderPreviewOnly(System.nanoTime());
                }
            });
        }
    }

    public void updateCameraGeometry(int bufWidth, int bufHeight, boolean isFront) {
        updateSlotGeometry(activeSlot, bufWidth, bufHeight, isFront);
    }

    public void updateSlotGeometry(int slot, int bufWidth, int bufHeight, boolean isFront) {
        final int idx = (slot == 1) ? 1 : 0;
        int safeW = Math.max(1, bufWidth);
        int safeH = Math.max(1, bufHeight);
        // Set default buffer size immediately (SurfaceTexture.setDefaultBufferSize is thread-safe)
        // so CameraConstrainedHighSpeedCaptureSession sees exact 1280x720 before createCaptureSession!
        SurfaceTexture st = slotSurfaceTextures[idx];
        if (st != null) {
            try {
                st.setDefaultBufferSize(safeW, safeH);
            } catch (Exception ignored) {
            }
        }
        if (glHandler == null) return;
        glHandler.post(() -> {
            slotBufW[idx] = safeW;
            slotBufH[idx] = safeH;
            slotIsFront[idx] = isFront;
            if (slotSurfaceTextures[idx] != null) {
                slotSurfaceTextures[idx].setDefaultBufferSize(safeW, safeH);
            }
            if (idx == activeSlot) {
                cameraBufW = safeW;
                cameraBufH = safeH;
                frontMirrored = isFront;
                resetSegmenter = true; // another lens or format: forget the old scene
            }
        });
    }

    public void attachEncoderSurface(Surface encoderSurface, int width, int height, int fps, long recordEpochNs, Runnable onFrameDrained) {
        attachEncoderSurface(encoderSurface, width, height, fps, recordEpochNs, 1, 1.0f, false, false, 1, 1.0f, onFrameDrained);
    }

    public void attachEncoderSurface(Surface encoderSurface, int width, int height, int fps, long recordEpochNs,
                                     int timeLapseEveryN, float slowMoScale, Runnable onFrameDrained) {
        attachEncoderSurface(encoderSurface, width, height, fps, recordEpochNs,
                timeLapseEveryN, slowMoScale, false, false, 1, 1.0f, onFrameDrained);
    }

    public void attachEncoderSurface(Surface encoderSurface, int width, int height, int fps, long recordEpochNs,
                                     int timeLapseEveryN, float slowMoScale,
                                     boolean rotateLandscape90, boolean highSpeedSlowMo,
                                     int hsFrameSkip, float hsPtsMultiplier,
                                     Runnable onFrameDrained) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            detachEncoderInternal();
            if (encoderSurface != null && encoderSurface.isValid() && eglCore != null) {
                encoderW = width;
                encoderH = height;
                targetEncoderFps = Math.max(24, fps);
                timeLapseStride = Math.max(1, timeLapseEveryN);
                slowMoTimeScale = Math.max(1.0f, slowMoScale);
                encoderRotateLandscape90 = rotateLandscape90;
                trueHighSpeedSlowMo = highSpeedSlowMo;
                slowMoFrameSkip = Math.max(1, hsFrameSkip);
                slowMoPtsMultiplier = Math.max(0.5f, hsPtsMultiplier);
                slowMoIncomingCounter = 0;
                timeLapseFrameCounter = 0;
                encodedFrameCount = 0L;
                onEncoderFrameRendered = onFrameDrained;
                recordingStartNs = recordEpochNs > 0L ? recordEpochNs : System.nanoTime();
                lastEncoderWallNs = 0L;
                lastEncoderPtsNs = -1L;
                encoderEglSurface = eglCore.createWindowSurface(encoderSurface);
            }
        });
    }

    public void detachEncoderSurface(Runnable onDetached) {
        if (glHandler == null) {
            if (onDetached != null) onDetached.run();
            return;
        }
        glHandler.post(() -> {
            detachEncoderInternal();
            if (onDetached != null) onDetached.run();
        });
    }

    public void detachEncoderSurfaceSync(Runnable onDetached) {
        if (glHandler == null) {
            if (onDetached != null) onDetached.run();
            return;
        }
        final Object lock = new Object();
        boolean posted = glHandler.post(() -> {
            try {
                detachEncoderInternal();
                if (onDetached != null) onDetached.run();
            } finally {
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
        });
        if (posted) {
            synchronized (lock) {
                try {
                    lock.wait(1500);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    private void detachEncoderInternal() {
        if (encoderEglSurface != null && eglCore != null) {
            eglCore.destroySurface(encoderEglSurface);
            encoderEglSurface = null;
        }
        encoderRotateLandscape90 = false;
        trueHighSpeedSlowMo = false;
        cleanEncoder = false;
        overlayBitmap = null;
        overlayContent = null;
        onEncoderFrameRendered = null;
    }

    private boolean isHeavyRecording() {
        return encoderEglSurface != null
                && (trueHighSpeedSlowMo || targetEncoderFps >= 50 || Math.max(encoderW, encoderH) >= 3800);
    }

    private void scheduleZoomPreviewRedraw() {
        Handler h = glHandler;
        if (h == null || zoomPreviewPending) return;
        // bridgeTickRunnable already renders every 16ms while waiting for a single-camera swap
        if (waitingForNewLensFrame && bridgeTickerRunning) return;
        // During heavy 4K or >=50fps recording, never steal GPU time from encoder frames for extra preview ticks
        if (isHeavyRecording()) return;
        // During 1080p <=30fps recording, pace extra preview ticks lightly
        long minIntervalNs = (encoderEglSurface != null) ? 28_000_000L : 14_000_000L;
        zoomPreviewPending = true;
        long nowNs = System.nanoTime();
        long elapsedNs = nowNs - lastPreviewWallNs;
        long delayMs = (elapsedNs >= (minIntervalNs - 2_000_000L))
                ? 0L
                : Math.max(1L, (minIntervalNs - elapsedNs) / 1_000_000L);
        if (delayMs == 0L) {
            h.post(zoomPreviewTickRunnable);
        } else {
            h.postDelayed(zoomPreviewTickRunnable, delayMs);
        }
    }

    public void setLiveGlobalZoom(float globalZoom) {
        float clamped = Math.max(0.4f, globalZoom);
        float prev = this.liveGlobalZoom;
        this.liveGlobalZoom = clamped;
        if (Math.abs(clamped - prev) > 0.0005f) {
            scheduleZoomPreviewRedraw();
        }
    }

    public void setAppliedIspGlobalZoom(float appliedGlobalZoom) {
        this.appliedIspGlobalZoom = Math.max(0.4f, appliedGlobalZoom);
    }

    /** Returns the actual delivered SENSOR_TIMESTAMP-matched ISP zoom on the active stream. */
    public float getDeliveredIspZoom() {
        return currentFrameIspZoom;
    }

    /** Records the exact global ISP zoom for a specific Camera2 SENSOR_TIMESTAMP. */
    public void recordFrameIspZoom(long sensorTimestampNs, float globalIspZoom) {
        float safe = Math.max(0.4f, globalIspZoom);
        boolean matchesCurrent = false;
        synchronized (ispZoomLock) {
            int existing = -1;
            if (sensorTimestampNs > 0L) {
                for (int i = 0; i < ISP_ZOOM_RING; i++) {
                    if (ispZoomTs[i] == sensorTimestampNs) {
                        existing = i;
                        break;
                    }
                }
            }
            if (existing >= 0) {
                ispZoomVal[existing] = safe;
            } else {
                ispZoomTs[ispZoomWriteIdx] = sensorTimestampNs;
                ispZoomVal[ispZoomWriteIdx] = safe;
                ispZoomWriteIdx = (ispZoomWriteIdx + 1) % ISP_ZOOM_RING;
            }
            latestDeliveredIspZoom = safe;
            if (sensorTimestampNs > 0L && sensorTimestampNs == currentFrameTs
                    && Math.abs(currentFrameIspZoom - safe) > 0.004f) {
                currentFrameIspZoom = safe;
                matchesCurrent = true;
            }
        }
        if (matchesCurrent) {
            scheduleZoomPreviewRedraw();
        }
    }

    private float lookupFrameIspZoom(long tsNs) {
        synchronized (ispZoomLock) {
            if (tsNs > 0L) {
                long bestDiff = 5_000_000L; // 5ms tolerance
                float bestVal = -1f;
                for (int i = 0; i < ISP_ZOOM_RING; i++) {
                    long t = ispZoomTs[i];
                    if (t <= 0L) continue;
                    long diff = Math.abs(t - tsNs);
                    if (diff == 0L) {
                        return ispZoomVal[i];
                    }
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        bestVal = ispZoomVal[i];
                    }
                }
                if (bestVal > 0f) return bestVal;
            }
            return latestDeliveredIspZoom;
        }
    }

    private void resetIspZoomHistory(float seedGlobalZoom) {
        float safe = Math.max(0.4f, seedGlobalZoom);
        synchronized (ispZoomLock) {
            for (int i = 0; i < ISP_ZOOM_RING; i++) {
                ispZoomTs[i] = 0L;
            }
            currentFrameTs = 0L;
            latestDeliveredIspZoom = safe;
            currentFrameIspZoom = safe;
        }
    }

    /**
     * @param aux  an ultrawide or telephoto is streaming, so the GPU scales its frames
     * @param base zoom value at which that lens shows its native field of view
     */
    public void setAuxLensZoomState(boolean aux, float base) {
        this.auxLensActive = aux;
        this.auxLensBaseZoom = Math.max(0.4f, base);
    }

    /** In 4K UHD video mode, run silky 60fps floating-point GPU zoom on Main while keeping 4K ISP steady at 1.0x! */
    public void setGpuZoomForMain(boolean enabled) {
        this.gpuZoomForMain = enabled;
    }

    public void setLiquidGlassTint(float level) {
        this.liquidGlassTint = Math.max(0f, Math.min(1f, level));
    }

    public void setGlassShapes(GlassShape[] shapes) {
        this.glassShapes = (shapes != null) ? shapes : new GlassShape[0];
    }

    /** Call before switching {@link #setAuxLensZoomState} to the new lens. */
    public void beginLensTransition(float currentGlobalZoom, boolean fromAux) {
        if (glHandler == null) return;
        final float fromBase = auxLensBaseZoom;
        glHandler.post(() -> {
            if (hasFrame) {
                captureLiveFrameToFbo(fboFrozenId, FROZEN_W, FROZEN_H, identityMatrix);
            }
            outgoingSlot = activeSlot;
            outgoingBufW = cameraBufW;
            outgoingBufH = cameraBufH;
            outgoingIsFront = slotIsFront[activeSlot];
            outgoingWasAux = fromAux;
            outgoingDirty = false;
            liveCrossfade = false;
            swapParallaxActive = false;
            activeCrossfadeDurationMs = fromAux ? CROSSFADE_DURATION_MS : MAIN_TO_UW_CROSSFADE_MS;
            frozenBaseGlobalZoom = Math.max(0.4f, currentGlobalZoom);
            frozenSourceScale = fromAux
                    ? Math.max(1.0f, Math.min(4.0f, (frozenBaseGlobalZoom / Math.max(0.4f, fromBase)) * effectiveUwScaleMul(frozenBaseGlobalZoom)))
                    : (gpuZoomForMain ? Math.max(1.0f, Math.min(8.0f, frozenBaseGlobalZoom)) : 1.0f);
            // Keep volatile liveGlobalZoom advancing from Choreographer (never snap it backwards!)
            waitingForNewLensFrame = true;
            newLensSignaled = false;
            settleFramesRemaining = 2;
            crossfading = false;
            if (!bridgeTickerRunning) {
                bridgeTickerRunning = true;
                glHandler.post(bridgeTickRunnable);
            }
        });
    }

    /**
     * Switches immediately to an already-streaming secondary OES slot (0 or 1), running a
     * zero-freeze live-to-live crossfade where both layers remain live video.
     */
    public void switchActiveSlot(int newSlot, float currentGlobalZoom, boolean fromAux, float fromBase,
                                 boolean toAux, float toBase) {
        if (glHandler == null) return;
        final int target = (newSlot == 1) ? 1 : 0;
        final float safeFromBase = Math.max(0.4f, fromBase);
        final float safeToBase = Math.max(0.4f, toBase);
        glHandler.post(() -> {
            int prev = activeSlot;
            if (target == prev) {
                auxLensActive = toAux;
                auxLensBaseZoom = safeToBase;
                return;
            }
            boolean rearUwMainSwap = (fromAux != toAux)
                    && !slotIsFront[prev] && !slotIsFront[target]
                    && dualCamMode == DUAL_CAM_OFF;

            // Reuse the continuously-updated 32x32 WB/parallax/scale calibration instead of stalling the
            // exact swap frame with synchronous glReadPixels (prevents 66ms dropped frames on lens swap!).
            outgoingSlot = prev;
            outgoingBufW = slotBufW[prev];
            outgoingBufH = slotBufH[prev];
            outgoingIsFront = slotIsFront[prev];
            outgoingWasAux = fromAux;
            outgoingGpuMain = gpuZoomForMain;
            outgoingBaseZoom = safeFromBase;
            outgoingStartIspZoom = Math.max(1.0f, currentFrameIspZoom);

            activeSlot = target;
            oesTexId = oesTexIds[target];
            stMatrix = slotStMatrices[target];
            cameraBufW = slotBufW[target];
            cameraBufH = slotBufH[target];
            frontMirrored = slotIsFront[target];
            cameraSurfaceTexture = slotSurfaceTextures[target];
            cameraSurface = slotSurfaces[target];
            hasFrame = slotHasFrame[target];
            auxLensActive = toAux;
            auxLensBaseZoom = safeToBase;
            resetSegmenter = true;
            // Standby lens always streams at native 1.0x local zoom before promotion
            resetIspZoomHistory(toAux ? safeToBase : 1.0f);

            frozenBaseGlobalZoom = Math.max(0.4f, currentGlobalZoom);
            frozenSourceScale = fromAux
                    ? Math.max(1.0f, Math.min(4.0f, (frozenBaseGlobalZoom / safeFromBase) * effectiveUwScaleMul(frozenBaseGlobalZoom)))
                    : (outgoingGpuMain ? Math.max(1.0f, Math.min(8.0f, frozenBaseGlobalZoom)) : 1.0f);
            // Never snap volatile liveGlobalZoom backwards during a fast Choreographer zoom ramp!

            if (slotHasFrame[target]) {
                // Both cameras are live: zero freeze, immediate parallax-aligned live-to-live optical crossfade!
                waitingForNewLensFrame = false;
                newLensSignaled = false;
                bridgeTickerRunning = false;
                liveCrossfade = slotHasFrame[prev];
                outgoingDirty = slotHasFrame[prev];
                crossfading = slotHasFrame[prev];
                crossfadeStartMs = SystemClock.uptimeMillis();
                activeCrossfadeDurationMs = fromAux ? LIVE_CROSSFADE_DURATION_MS : MAIN_TO_UW_CROSSFADE_MS;
                if (rearUwMainSwap && liveCrossfade
                        && (Math.abs(alignedUvShiftX) > 0.001f || Math.abs(alignedUvShiftY) > 0.001f)) {
                    float sx = Math.max(-0.032f, Math.min(0.032f, alignedUvShiftX));
                    float sy = Math.max(-0.032f, Math.min(0.032f, alignedUvShiftY));
                    swapStartUvX = toAux ? (sx * safeToBase) : -sx;
                    swapStartUvY = toAux ? (sy * safeToBase) : -sy;
                    swapParallaxActive = true;
                } else {
                    swapParallaxActive = false;
                }
                renderAllOutputs(System.nanoTime());
            } else {
                // Target slot hasn't delivered its first frame yet; freeze prev until it arrives
                if (slotHasFrame[prev]) {
                    captureSlotFrameToFbo(prev, fboFrozenId, FROZEN_W, FROZEN_H, identityMatrix);
                }
                liveCrossfade = false;
                outgoingDirty = false;
                swapParallaxActive = false;
                activeCrossfadeDurationMs = fromAux ? CROSSFADE_DURATION_MS : MAIN_TO_UW_CROSSFADE_MS;
                waitingForNewLensFrame = true;
                newLensSignaled = true;
                settleFramesRemaining = 1;
                crossfading = false;
                if (!bridgeTickerRunning) {
                    bridgeTickerRunning = true;
                    glHandler.post(bridgeTickRunnable);
                }
            }
        });
    }

    /**
     * Releases and recreates both OES SurfaceTextures + Surfaces and resets all frame timing/tickers.
     * Call after closing the previous camera when switching resolution/FPS/mode so Android 17
     * BLASTBufferQueue & Qualcomm HAL get brand-new gralloc buffer pools with zero lingering lag.
     */
    public Surface[] recreateCameraSurfacesSync() {
        Handler h = glHandler;
        if (h == null) return null;
        final Surface[][] result = new Surface[1][];
        final Object lock = new Object();
        boolean posted = h.post(() -> {
            try {
                if (eglCore == null) return;
                h.removeCallbacks(bridgeTickRunnable);
                h.removeCallbacks(zoomPreviewTickRunnable);
                bridgeTickerRunning = false;
                zoomPreviewPending = false;
                waitingForNewLensFrame = false;
                newLensSignaled = false;
                crossfading = false;
                liveCrossfade = false;
                outgoingDirty = false;
                swapParallaxActive = false;
                alignedUvShiftX = 0f;
                alignedUvShiftY = 0f;
                alignedUwScaleMul = 1.0f;
                sceneDrawn = false;
                patchDrawn = false;
                usualDelayNs = -1L;
                lastPreviewWallNs = 0L;
                lastBlurBackdropMs = 0L;
                lastSceneMs = 0L;
                lastColorMatchMs = 0L;

                eglCore.makeDummyCurrent();
                for (int i = 0; i < 2; i++) {
                    if (slotSurfaces[i] != null) {
                        try { slotSurfaces[i].release(); } catch (Exception ignored) {}
                        slotSurfaces[i] = null;
                    }
                    if (slotSurfaceTextures[i] != null) {
                        try { slotSurfaceTextures[i].setOnFrameAvailableListener(null); } catch (Exception ignored) {}
                        try { slotSurfaceTextures[i].release(); } catch (Exception ignored) {}
                        slotSurfaceTextures[i] = null;
                    }
                    slotHasFrame[i] = false;
                    slotIsFront[i] = false;
                    Matrix.setIdentityM(slotStMatrices[i], 0);
                }
                for (int i = 0; i < 2; i++) {
                    final int slot = i;
                    slotSurfaceTextures[i] = new SurfaceTexture(oesTexIds[i]);
                    slotSurfaceTextures[i].setDefaultBufferSize(slotBufW[i], slotBufH[i]);
                    slotSurfaceTextures[i].setOnFrameAvailableListener(st -> onSlotFrameAvailable(slot), h);
                    slotSurfaces[i] = new Surface(slotSurfaceTextures[i]);
                }
                activeSlot = 0;
                outgoingSlot = 0;
                outgoingIsFront = false;
                oesTexId = oesTexIds[0];
                stMatrix = slotStMatrices[0];
                cameraBufW = slotBufW[0];
                cameraBufH = slotBufH[0];
                frontMirrored = false;
                cameraSurfaceTexture = slotSurfaceTextures[0];
                cameraSurface = slotSurfaces[0];
                hasFrame = false;
                resetSegmenter = true;
                resetIspZoomHistory(appliedIspGlobalZoom);
                result[0] = new Surface[]{ slotSurfaces[0], slotSurfaces[1] };
            } finally {
                synchronized (lock) {
                    lock.notifyAll();
                }
            }
        });
        if (posted) {
            synchronized (lock) {
                try {
                    lock.wait(600);
                } catch (InterruptedException ignored) {
                }
            }
        }
        return result[0];
    }

    /** Resets GL input to a single slot (e.g. when reopening in single-camera mode). */
    public void resetActiveSlot(int slot) {
        if (glHandler == null) return;
        final int target = (slot == 1) ? 1 : 0;
        glHandler.post(() -> {
            activeSlot = target;
            outgoingSlot = target;
            oesTexId = oesTexIds[target];
            stMatrix = slotStMatrices[target];
            cameraBufW = slotBufW[target];
            cameraBufH = slotBufH[target];
            frontMirrored = slotIsFront[target];
            cameraSurfaceTexture = slotSurfaceTextures[target];
            cameraSurface = slotSurfaces[target];
            slotHasFrame[1 - target] = false;
            hasFrame = slotHasFrame[target];
            liveCrossfade = false;
            outgoingDirty = false;
            swapParallaxActive = false;
            usualDelayNs = -1L;
            lastPreviewWallNs = 0L;
            resetIspZoomHistory(appliedIspGlobalZoom);
        });
    }

    /** Aligns activeSlot with the slot Camera2Engine actually opened, preserving frozen crossfade state. */
    public void ensureActiveSlot(int slot) {
        if (glHandler == null) return;
        final int target = (slot == 1) ? 1 : 0;
        glHandler.post(() -> {
            if (activeSlot == target) return;
            activeSlot = target;
            oesTexId = oesTexIds[target];
            stMatrix = slotStMatrices[target];
            cameraBufW = slotBufW[target];
            cameraBufH = slotBufH[target];
            frontMirrored = slotIsFront[target];
            cameraSurfaceTexture = slotSurfaceTextures[target];
            cameraSurface = slotSurfaces[target];
            hasFrame = slotHasFrame[target];
            liveCrossfade = false;
        });
    }

    public void notifyNewLensReady() {
        if (glHandler == null) return;
        glHandler.post(() -> {
            if (waitingForNewLensFrame) {
                newLensSignaled = true;
                settleFramesRemaining = 2;
            }
        });
    }

    public void setFocusPeakingActive(boolean active) {
        this.focusPeakingActive = active;
    }

    public void setLeicaFilter(int filterMode) {
        this.leicaFilterMode = filterMode;
    }

    public void setComposedLutRgba(byte[] rgba) {
        synchronized (lutLock) {
            if (rgba == null || rgba.length < LutManager.ATLAS_BYTES) {
                pendingLutBytes = null;
                lutActive = false;
                lutDirty = false;
            } else {
                pendingLutBytes = rgba;
                lutActive = true;
                lutDirty = true;
            }
        }
    }

    public void setCinematicBokeh(boolean enabled, float fStop) {
        this.cinematicBokehEnabled = enabled;
        this.cinematicFStop = Math.max(1.4f, Math.min(8.0f, fStop));
        this.reportPresence = true; // the screen may have forgotten what it was told
        if (!enabled) {
            this.segHasValidMask = false;
            this.resetSegmenter = true;
            this.curBokehAlpha = 0f;
        }
    }

    public void setCinematicSubject(float screenNormX, float screenNormY, float normW, float normH,
                                    boolean isPortraitFace, boolean isManualTap) {
        this.targetCineX = Math.max(0.05f, Math.min(0.95f, screenNormX));
        this.targetCineY = Math.max(0.05f, Math.min(0.95f, screenNormY));
        this.targetCineW = Math.max(0.14f, Math.min(0.65f, normW));
        this.targetCineH = Math.max(0.14f, Math.min(0.55f, normH));
        this.targetIsFace = isPortraitFace;
        this.targetIsManualSubject = isManualTap;
    }

    /**
     * Lays a watermark over everything recorded from now until the encoder is detached.
     *
     * @param overlay transparent picture covering the whole frame, in portrait orientation
     * @param content where in it the camera image goes (equal to the whole for plain stamps)
     */
    public void setEncoderOverlay(Bitmap overlay, Rect content) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            overlayBitmap = overlay;
            overlayContent = content;
            overlayDirty = true;
        });
    }

    /**
     * Records the plain picture while the preview keeps its bokeh, so that the finishing pass
     * can redo the blur from untouched pixels.
     */
    public void setCleanRecording(boolean clean) {
        // Queued behind attachEncoderSurface; detaching the encoder switches it off again
        if (glHandler != null) glHandler.post(() -> cleanEncoder = clean);
    }

    public void release() {
        frameTap = null;
        if (glHandler == null) return;
        final Object lock = new Object();
        glHandler.post(() -> {
            bridgeTickerRunning = false;
            detachEncoderInternal();
            if (previewEglSurface != null && eglCore != null) {
                eglCore.destroySurface(previewEglSurface);
                previewEglSurface = null;
            }
            for (int i = 0; i < 2; i++) {
                if (slotSurfaces[i] != null) {
                    slotSurfaces[i].release();
                    slotSurfaces[i] = null;
                }
                if (slotSurfaceTextures[i] != null) {
                    slotSurfaceTextures[i].release();
                    slotSurfaceTextures[i] = null;
                }
                slotHasFrame[i] = false;
            }
            cameraSurface = null;
            cameraSurfaceTexture = null;
            hasFrame = false;
            if (eglCore != null) {
                eglCore.release();
                eglCore = null;
            }
            synchronized (lock) {
                lock.notifyAll();
            }
        });
        synchronized (lock) {
            try {
                lock.wait(1000);
            } catch (InterruptedException ignored) {
            }
        }
        glThread.quitSafely();
        glThread = null;
        glHandler = null;
        if (segThread != null) {
            segThread.quitSafely();
            segThread = null;
            segHandler = null;
        }
    }

    private void onSlotFrameAvailable(int slot) {
        SurfaceTexture st = slotSurfaceTextures[slot];
        if (st == null || eglCore == null) return;
        eglCore.makeDummyCurrent();
        try {
            st.updateTexImage();
            st.getTransformMatrix(slotStMatrices[slot]);
            slotHasFrame[slot] = true;
        } catch (Exception e) {
            Log.w(TAG, "updateTexImage failed on slot " + slot, e);
            return;
        }
        if (slot != activeSlot) {
            if (slot == outgoingSlot) outgoingDirty = true;
            // Standby lens stays hot and drained without triggering extra renders
            return;
        }
        hasFrame = true;
        long timestampNs = st.getTimestamp();
        synchronized (ispZoomLock) {
            currentFrameTs = timestampNs;
            currentFrameIspZoom = lookupFrameIspZoom(timestampNs);
        }
        // Drawn with the last frame and finished by now, so reading does not hold anything up
        readSceneSample();
        readFrameForTap();
        boolean zoomMoving = crossfading || waitingForNewLensFrame
                || Math.abs(liveGlobalZoom - lastGyroGlobalZoom) > 0.008f;
        lastGyroGlobalZoom = liveGlobalZoom;
        gyroStabilizer.onFrame(timestampNs, stMatrix, frontMirrored, cameraBufW, cameraBufH,
                computeLiveMicroZoomScale(), zoomMoving);
        if (waitingForNewLensFrame && newLensSignaled) {
            settleFramesRemaining--;
            if (settleFramesRemaining <= 0) {
                waitingForNewLensFrame = false;
                newLensSignaled = false;
                bridgeTickerRunning = false;
                crossfading = true;
                crossfadeStartMs = SystemClock.uptimeMillis();
            }
        }
        renderAllOutputs(evenTime(timestampNs));
        boolean allowGyroSample = !zoomMoving
                && (!auxLensActive ? Math.abs(liveGlobalZoom - currentFrameIspZoom) < 0.02f : true)
                && !isHeavyRecording();
        if (allowGyroSample && gyroStabilizer.wantsSample()) sampleForGyro();
        copyFrameForTap();
        drawSceneSample();
    }

    /** Receives a tiny copy of the picture and a piece of its middle a few times per second. */
    public interface SceneListener {
        /** @param patch only every other time, else null; {@code place} says where it is from */
        void onSceneSample(byte[] small, byte[] patch, int place);
    }

    public void setSceneListener(SceneListener listener) {
        sceneListener = listener;
    }

    private void drawSceneSample() {
        if (sceneListener == null || (frameTap != null && !frameTapZoomed)) return;
        if (waitingForNewLensFrame || crossfading) return;
        // Never stall Adreno GPU with synchronous glReadPixels during 4K, 60fps, or high-speed recording
        if (isHeavyRecording()) return;
        boolean recording = (encoderEglSurface != null);
        long now = SystemClock.uptimeMillis();
        long interval = recording ? SCENE_RECORDING_INTERVAL_MS : SCENE_INTERVAL_MS;
        if (now - lastSceneMs < interval) return;
        lastSceneMs = now;
        eglCore.makeDummyCurrent();
        if (sceneFbo == 0) {
            int[] ids = new int[2];
            GLES20.glGenTextures(2, ids, 0);
            sceneTex = ids[0];
            patchTex = ids[1];
            GLES20.glGenFramebuffers(2, ids, 0);
            sceneFbo = ids[0];
            patchFbo = ids[1];
            setupFboTexture(sceneFbo, sceneTex, SceneWatch.SMALL_W, SceneWatch.SMALL_H);
            setupFboTexture(patchFbo, patchTex, SceneWatch.PATCH, SceneWatch.PATCH);
            sceneBuf = ByteBuffer.allocateDirect(scenePatch.length).order(ByteOrder.nativeOrder());
        }
        captureLiveFrameToFbo(sceneFbo, SceneWatch.SMALL_W, SceneWatch.SMALL_H, identityMatrix);
        sceneDrawn = true;
        patchDrawn = !patchDrawn;
        if (!patchDrawn) return;
        float[] middle = new float[16];
        Matrix.setIdentityM(middle, 0);
        patchTurn = (patchTurn + 1) % 4; // the middle twice as often: 0, 1, 0, 2
        Matrix.translateM(middle, 0, 0f, patchPlace() == 1 ? 0.2f : patchPlace() == 2 ? -0.2f : 0f, 0f);
        Matrix.scaleM(middle, 0, SceneWatch.PATCH / (float) Math.max(1, Math.min(cameraBufW, cameraBufH)),
                SceneWatch.PATCH / (float) Math.max(1, Math.max(cameraBufW, cameraBufH)), 1f);
        captureLiveFrameToFbo(patchFbo, SceneWatch.PATCH, SceneWatch.PATCH, middle);
    }

    private void readSceneSample() {
        if (!sceneDrawn) return;
        sceneDrawn = false;
        SceneListener listener = sceneListener;
        if (listener == null) return;
        eglCore.makeDummyCurrent();
        readFbo(sceneFbo, SceneWatch.SMALL_W, SceneWatch.SMALL_H, sceneBuf, sceneSmall);
        if (patchDrawn) readFbo(patchFbo, SceneWatch.PATCH, SceneWatch.PATCH, sceneBuf, scenePatch);
        listener.onSceneSample(sceneSmall, patchDrawn ? scenePatch : null, patchPlace());
    }

    private int patchPlace() {
        return patchTurn == 1 ? 1 : patchTurn == 3 ? 2 : 0;
    }

    private static void readFbo(int fbo, int w, int h, ByteBuffer buffer, byte[] into) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo);
        buffer.position(0);
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        buffer.position(0);
        buffer.get(into);
    }

    /** Time a frame usually takes from the sensor to the screen and the recording. */
    public long frameDelayNs() {
        return Math.max(0L, usualDelayNs);
    }

    /** Reads a small copy of the whole camera stream, as it came. */
    private void sampleForGyro() {
        int w = GyroCalibrator.WIDTH;
        int h = GyroCalibrator.HEIGHT;
        eglCore.makeDummyCurrent();
        if (gyroFbo == 0) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            gyroTex = ids[0];
            GLES20.glGenFramebuffers(1, ids, 0);
            gyroFbo = ids[0];
            setupFboTexture(gyroFbo, gyroTex, w, h);
            gyroBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        }
        captureLiveFrameToFbo(gyroFbo, w, h, identityMatrix);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, gyroFbo);
        gyroBuf.position(0);
        GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, gyroBuf);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        gyroBuf.position(0);
        gyroBuf.get(gyroPixels);
        gyroStabilizer.onSample(gyroPixels);
    }

    /**
     * When this frame would have arrived without the hiccups of delivery. Recording by arrival
     * time makes steady movement stutter, and drops frames that come right after a late one.
     */
    private long evenTime(long timestampNs) {
        long now = System.nanoTime();
        long taken = GyroStabilizer.sinceBoot(timestampNs) - (SystemClock.elapsedRealtimeNanos() - now);
        long delay = now - taken;
        if (delay < 0L || delay > 1_000_000_000L) return now; // not a usable clock
        if (usualDelayNs < 0L || Math.abs(delay - usualDelayNs) > 80_000_000L) {
            usualDelayNs = delay;
        } else {
            usualDelayNs += (delay - usualDelayNs) / 20L;
        }
        return taken + usualDelayNs;
    }

    /** Keeps what the viewfinder shows now and blends it over the live picture from here on. */
    public void captureGhost(ExposureBlend blend) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            if (!hasFrame || eglCore == null) return;
            eglCore.makeDummyCurrent();
            int pw = activePreviewW();
            int ph = activePreviewH();
            int w = 720;
            int h = Math.max(16, Math.round(w * ph / (float) Math.max(1, pw)));
            if (ghostTex == 0) {
                int[] ids = new int[1];
                GLES20.glGenTextures(1, ids, 0);
                ghostTex = ids[0];
                GLES20.glGenFramebuffers(1, ids, 0);
                ghostFbo = ids[0];
            }
            setupFboTexture(ghostFbo, ghostTex, w, h);
            float[] matrix = new float[16];
            buildSingleMatrix(matrix, pw, ph, frontMirrored && frontPreviewMirror,
                    computeLiveMicroZoomScale(), false);
            captureLiveFrameToFbo(ghostFbo, w, h, matrix);
            ghostMode = blend.ordinal() + 1;
        });
    }

    public void setGhostBlend(ExposureBlend blend) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            if (ghostMode > 0) ghostMode = blend.ordinal() + 1;
        });
    }

    public void clearGhost() {
        if (glHandler != null) glHandler.post(() -> ghostMode = 0);
    }

    /** Starts or stops copying whole frames (no screen crop, no zoom) at the given size. */
    public void setFrameTap(FrameTap tap, int width, int height) {
        setTap(tap, width, height, false);
    }

    /** Like {@link #setFrameTap}, but with the zoom of the viewfinder; never mirrored. */
    public void setViewfinderTap(FrameTap tap, int width, int height) {
        setTap(tap, width, height, true);
    }

    private void setTap(FrameTap tap, int width, int height, boolean zoomed) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            frameTap = tap;
            if (tap != null) {
                frameTapW = width;
                frameTapH = height;
                frameTapZoomed = zoomed;
                frameTapDrawn = null; // the size may have changed
            }
        });
    }

    /** Camera image into its place inside the encoder frame, then the watermark on top. */
    private void drawWithOverlay(float frozenMix) {
        // Content rectangle as fractions of the portrait frame, origin bottom left
        float fullW = overlayBitmap.getWidth();
        float fullH = overlayBitmap.getHeight();
        float left = overlayContent.left / fullW;
        float bottom = 1f - overlayContent.bottom / fullH;
        float width = overlayContent.width() / fullW;
        float height = overlayContent.height() / fullH;
        boolean rotated = encoderRotateLandscape90;
        int x = Math.round(encoderW * (rotated ? 1f - bottom - height : left));
        int y = Math.round(encoderH * (rotated ? left : bottom));
        int w = Math.round(encoderW * (rotated ? height : width));
        int h = Math.round(encoderH * (rotated ? width : height));

        drawCameraScene(x, y, w, h, frozenMix, false, false, rotated, !cleanEncoder);

        GLES20.glViewport(0, 0, encoderW, encoderH);
        if (overlayProgram == 0) overlayProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_OVERLAY);
        if (overlayTex == 0) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            overlayTex = ids[0];
            overlayDirty = true;
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
        if (overlayDirty) {
            overlayDirty = false;
            computeOverlayScissorBounds(overlayBitmap);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlayBitmap, 0);
        }
        GLES20.glUseProgram(overlayProgram);
        int aPos = GLES20.glGetAttribLocation(overlayProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(overlayProgram, "aTex");
        for (String name : new String[]{"uTexMatrix", "uLiveMatrix", "uFrozenMatrix"}) {
            int location = GLES20.glGetUniformLocation(overlayProgram, name);
            if (location >= 0) GLES20.glUniformMatrix4fv(location, 1, false, identityMatrix, 0);
        }
        GLES20.glUniform1f(GLES20.glGetUniformLocation(overlayProgram, "uRotated"), rotated ? 1f : 0f);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(overlayProgram, "uOverlay"), 0);
        // Bitmaps upload with premultiplied alpha
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        if (overlayUseScissor) {
            int sx = Math.max(0, Math.round(encoderW * (rotated ? 1f - ovBottom - ovHeight : ovLeft)));
            int sy = Math.max(0, Math.round(encoderH * (rotated ? ovLeft : ovBottom)));
            int sw = Math.min(encoderW - sx, Math.max(1, Math.round(encoderW * (rotated ? ovHeight : ovWidth))));
            int sh = Math.min(encoderH - sy, Math.max(1, Math.round(encoderH * (rotated ? ovWidth : ovHeight))));
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
            GLES20.glScissor(sx, sy, sw, sh);
        }
        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        if (overlayUseScissor) {
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        }
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    /** Finds the tight non-transparent rect of the watermark bitmap once at upload (saves ~90% 4K blend fill-rate). */
    private void computeOverlayScissorBounds(Bitmap bmp) {
        overlayUseScissor = false;
        if (bmp == null) return;
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (bw <= 0 || bh <= 0) return;
        int[] row = new int[bw];
        int minX = bw, minY = bh, maxX = -1, maxY = -1;
        for (int y = 0; y < bh; y += 2) {
            bmp.getPixels(row, 0, bw, 0, y, bw, 1);
            for (int x = 0; x < bw; x += 2) {
                if ((row[x] >>> 24) != 0) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < minX || maxY < minY) return;
        int pad = 6;
        minX = Math.max(0, minX - pad);
        minY = Math.max(0, minY - pad);
        maxX = Math.min(bw - 1, maxX + pad);
        maxY = Math.min(bh - 1, maxY + pad);
        float l = minX / (float) bw;
        float w = (maxX - minX + 1) / (float) bw;
        float h = (maxY - minY + 1) / (float) bh;
        float b = 1f - (maxY + 1) / (float) bh;
        if (w * h < 0.80f) {
            ovLeft = l;
            ovBottom = Math.max(0f, b);
            ovWidth = w;
            ovHeight = h;
            overlayUseScissor = true;
        }
    }

    private void copyFrameForTap() {
        FrameTap tap = frameTap;
        if (tap == null || !hasFrame || !tap.wantsFrame()) return;
        eglCore.makeDummyCurrent();
        if (frameTapFbo == 0) {
            int[] ids = new int[1];
            GLES20.glGenTextures(1, ids, 0);
            frameTapTex = ids[0];
            GLES20.glGenFramebuffers(1, ids, 0);
            frameTapFbo = ids[0];
        }
        if (frameTapBuf == null || frameTapBuf.capacity() != frameTapW * frameTapH * 4) {
            frameTapBuf = ByteBuffer.allocateDirect(frameTapW * frameTapH * 4).order(ByteOrder.nativeOrder());
            setupFboTexture(frameTapFbo, frameTapTex, frameTapW, frameTapH);
        }
        float[] matrix = new float[16];
        buildSingleMatrix(matrix, frameTapW, frameTapH, false,
                frameTapZoomed ? computeLiveMicroZoomScale() : 1.0f, false);
        captureLiveFrameToFbo(frameTapFbo, frameTapW, frameTapH, matrix);
        frameTapDrawn = tap;
        if (!frameTapZoomed) readFrameForTap(); // must fit the moment it was taken
    }

    private void readFrameForTap() {
        FrameTap tap = frameTapDrawn;
        frameTapDrawn = null;
        if (tap == null || tap != frameTap) return;
        eglCore.makeDummyCurrent();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frameTapFbo);
        frameTapBuf.position(0);
        GLES20.glReadPixels(0, 0, frameTapW, frameTapH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, frameTapBuf);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        byte[] rgba = tap.buffer(frameTapW * frameTapH * 4);
        frameTapBuf.position(0);
        frameTapBuf.get(rgba);
        tap.onFrame(rgba);
    }

    private float computeFrozenMix() {
        if (waitingForNewLensFrame) {
            return 1.0f;
        } else if (crossfading) {
            long elapsed = SystemClock.uptimeMillis() - crossfadeStartMs;
            long dur = Math.max(40L, activeCrossfadeDurationMs);
            if (elapsed >= dur) {
                crossfading = false;
                liveCrossfade = false;
                swapParallaxActive = false;
                return 0f;
            }
            float p = Math.max(0f, Math.min(1f, elapsed / (float) dur));
            // Smooth cubic S-curve optical crossfade (zero harsh snap)
            float smooth = p * p * (3f - 2f * p);
            return 1f - smooth;
        }
        return 0f;
    }

    private void dispatchAsyncSegmentation() {
        if (segHandler == null || segInFlight || !hasFrame) return;
        ensureSegmentationBuffers();
        // Capture the preview-aligned upright live frame and read it back
        buildSingleMatrix(liveMatrix, activePreviewW(), activePreviewH(), frontMirrored && frontPreviewMirror, computeLiveMicroZoomScale(), false);
        captureLiveFrameToFbo(fboSegId, segW, segH, liveMatrix);

        eglCore.makeDummyCurrent();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboSegId);
        segReadBuf.position(0);
        GLES20.glReadPixels(0, 0, segW, segH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, segReadBuf);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);

        final int w = segW;
        final int h = segH;
        final byte[] rgba = new byte[w * h * 4];
        segReadBuf.position(0);
        segReadBuf.get(rgba);
        segInFlight = true;

        final SceneSegmenter.Target target = new SceneSegmenter.Target(targetIsManualSubject, targetIsFace,
                targetCineX, targetCineY, targetCineW, targetCineH);

        segHandler.post(() -> {
            try {
                if (segmenter == null) segmenter = segmenterSource.get();
                if (resetSegmenter) {
                    resetSegmenter = false;
                    segmenter.reset();
                    segHadSubject = false;
                }
                int[] argb = topDownArgb(rgba, w, h);
                int mw = w / 2;
                int mh = h / 2;
                float[] background = new float[mw * mh];
                SceneSegmenter.Result result = segmenter.segment(argb, w, h, target, mw, mh, background);

                FaceListener faceTarget = faceListener;
                if (faceTarget != null && !target.tap && Segmenters.detectsFaces()) {
                    FaceBox f = result.face;
                    if (f != null) {
                        faceTarget.onFaceChanged(true, f.x, f.y, f.width, f.height);
                    } else {
                        faceTarget.onFaceChanged(false, 0.5f, 0.45f, 0.28f, 0.25f);
                    }
                }
                SubjectListener sl = subjectListener;
                if (sl != null && (result.found != segHadSubject || reportPresence)) {
                    reportPresence = false;
                    sl.onSubjectChanged(result.found);
                }
                segHadSubject = result.found;

                if (result.found) {
                    // Pack the top-left mask back into a GL bottom-up RGBA buffer
                    byte[] packed = new byte[mw * mh * 4];
                    for (int y = 0; y < mh; y++) {
                        int srcRow = (mh - 1 - y) * mw;
                        for (int x = 0; x < mw; x++) {
                            byte v = (byte) Math.round(background[srcRow + x] * 255f);
                            int off = (y * mw + x) * 4;
                            packed[off] = v;
                            packed[off + 1] = v;
                            packed[off + 2] = v;
                            packed[off + 3] = (byte) 255;
                        }
                    }
                    synchronized (maskLock) {
                        pendingMask = packed;
                        pendingMaskW = mw;
                        pendingMaskH = mh;
                        maskNeedsUpload = true;
                    }
                }
                // The last matte stays in the texture while the bokeh fades out
                segHasValidMask = result.found;
            } catch (Throwable t) {
                Log.w(TAG, "Async segmentation failed", t);
            } finally {
                segInFlight = false;
            }
        });
    }

    private static int[] topDownArgb(byte[] rgba, int w, int h) {
        int[] argb = new int[w * h];
        for (int y = 0; y < h; y++) {
            int src = (h - 1 - y) * w * 4;
            for (int x = 0; x < w; x++, src += 4) {
                argb[y * w + x] = 0xFF000000 | ((rgba[src] & 0xFF) << 16)
                        | ((rgba[src + 1] & 0xFF) << 8) | (rgba[src + 2] & 0xFF);
            }
        }
        return argb;
    }

    private void ensureSegmentationBuffers() {
        int w = SEG_WIDTH;
        int h = Math.max(SEG_WIDTH, Math.min(SEG_MAX_HEIGHT,
                Math.round(SEG_WIDTH * activePreviewH() / (float) Math.max(1, activePreviewW())) & ~1));
        if (w == segW && h == segH) return;
        segW = w;
        segH = h;
        segReadBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        eglCore.makeDummyCurrent();
        setupFboTexture(fboSegId, segTexId, w, h);
    }

    private void ensureColorMatchFbo() {
        if (colorMatchFbo != 0) return;
        int[] ids = new int[1];
        GLES20.glGenTextures(1, ids, 0);
        colorMatchTex = ids[0];
        GLES20.glGenFramebuffers(1, ids, 0);
        colorMatchFbo = ids[0];
        setupFboTexture(colorMatchFbo, colorMatchTex, MATCH_SIZE, MATCH_SIZE);
        colorMatchBuf = ByteBuffer.allocateDirect(MATCH_SIZE * MATCH_SIZE * 4).order(ByteOrder.nativeOrder());
    }

    /**
     * Runs two ultra-lightweight 32x32 (~0.15ms) metering passes in both preview and <=30fps recording:
     * 1. Highlight-Protected Auto-EV + Filmic HDR curve on the active rear sensor (prevents white blowout on windows/sky).
     * 2. Fast bidirectional midtone-only WB/brightness + optical parallax & FOV scale matching between Main and Ultrawide.
     */
    private void maybeCalibrateAuxColor() {
        if (eglCore == null || crossfading || waitingForNewLensFrame) return;
        // Never touch glReadPixels during 4K, 60fps, or high-speed slow-mo recording
        if (isHeavyRecording()) return;
        boolean recording = (encoderEglSurface != null);

        long nowMs = SystemClock.uptimeMillis();
        boolean activeFront = slotIsFront[activeSlot];

        // 1. Live Highlight-Protected Auto-EV + shadow recovery target (all rear lenses: 0.6x, 1x, 2x)
        if (hdrBalanceEnabled && !activeFront) {
            long hdrInterval = recording ? 550L : 320L;
            if (nowMs - lastHdrMeterMs >= hdrInterval) {
                lastHdrMeterMs = nowMs;
                eglCore.makeDummyCurrent();
                ensureColorMatchFbo();
                captureSlotFrameToFbo(activeSlot, colorMatchFbo, MATCH_SIZE, MATCH_SIZE, identityMatrix);
                readFbo(colorMatchFbo, MATCH_SIZE, MATCH_SIZE, colorMatchBuf, hdrMeterPx);
                boolean isUw = auxLensActive && auxLensBaseZoom < 0.95f;
                HdrBalanceMath.MeterStats stats = HdrBalanceMath.analyzeRgba(hdrMeterPx);
                hdrEvStops = HdrBalanceMath.stepAutoHdrEv(hdrEvStops, stats, isUw);
                targetHdrShadowLift = HdrBalanceMath.shadowLiftForEv(hdrEvStops, isUw);
                targetHdrHiCompress = HdrBalanceMath.highlightCompressForEv(hdrEvStops, isUw);
                if (Math.abs(hdrEvStops - lastReportedHdrEv) >= 0.08f) {
                    lastReportedHdrEv = hdrEvStops;
                    HdrExposureListener l = hdrExposureListener;
                    if (l != null) l.onAutoHdrEvChanged(hdrEvStops);
                }
            }
        } else {
            targetHdrShadowLift = 0f;
            targetHdrHiCompress = 0f;
        }

        // 2. Bidirectional midtone-only Ultrawide <-> Main WB/brightness + parallax/scale alignment
        if (dualCamMode != DUAL_CAM_OFF || slotIsFront[0] || slotIsFront[1]) return;
        if (!slotHasFrame[0] || !slotHasFrame[1] || liveGlobalZoom > 1.35f) return;
        long wbInterval = recording ? 420L : 220L;
        if (nowMs - lastColorMatchMs < wbInterval) return;
        lastColorMatchMs = nowMs;

        int uwSlot = auxLensActive ? activeSlot : (1 - activeSlot);
        int mainSlot = 1 - uwSlot;
        float uwBase = Math.max(0.45f, Math.min(0.85f, auxLensBaseZoom));
        runOverlapCalibrationNow(mainSlot, uwSlot, uwBase, -1f, false);
    }

    /**
     * Captures overlapping 32x32 center patches from concurrent Main & Ultrawide streams to lock
     * midtone WB/brightness, close-range parallax (dx, dy), and residual FOV scale multiplier.
     */
    private void runOverlapCalibrationNow(int mainSlot, int uwSlot, float uwBase,
                                          float overrideColorAlpha, boolean immediate) {
        eglCore.makeDummyCurrent();
        ensureColorMatchFbo();

        // Center 50% of Main matches center (50% * uwBase) of Ultrawide
        float[] mat = new float[16];
        Matrix.setIdentityM(mat, 0);
        Matrix.scaleM(mat, 0, 0.50f, 0.50f, 1f);
        captureSlotFrameToFbo(mainSlot, colorMatchFbo, MATCH_SIZE, MATCH_SIZE, mat);
        readFbo(colorMatchFbo, MATCH_SIZE, MATCH_SIZE, colorMatchBuf, colorMatchMainPx);

        Matrix.setIdentityM(mat, 0);
        float uwCrop = 0.50f * uwBase;
        Matrix.scaleM(mat, 0, uwCrop, uwCrop, 1f);
        captureSlotFrameToFbo(uwSlot, colorMatchFbo, MATCH_SIZE, MATCH_SIZE, mat);
        readFbo(colorMatchFbo, MATCH_SIZE, MATCH_SIZE, colorMatchBuf, colorMatchUwPx);

        if (hdrBalanceEnabled) {
            float[] target = HdrBalanceMath.computeAuxColorTarget(colorMatchMainPx, colorMatchUwPx);
            if (target != null) {
                synchronized (auxColorGain) {
                    float alpha;
                    if (overrideColorAlpha > 0f) {
                        alpha = overrideColorAlpha;
                    } else {
                        float maxDiff = Math.max(Math.abs(target[0] - auxColorGain[0]),
                                Math.max(Math.abs(target[1] - auxColorGain[1]),
                                        Math.abs(target[2] - auxColorGain[2])));
                        alpha = (maxDiff > 0.08f) ? 0.45f : 0.30f;
                    }
                    float keep = 1f - alpha;
                    auxColorGain[0] = auxColorGain[0] * keep + target[0] * alpha;
                    auxColorGain[1] = auxColorGain[1] * keep + target[1] * alpha;
                    auxColorGain[2] = auxColorGain[2] * keep + target[2] * alpha;
                }
            }
        }

        HdrBalanceMath.AlignmentEstimate est = HdrBalanceMath.estimateParallaxAndScale(
                colorMatchMainPx, colorMatchUwPx, MATCH_SIZE, 0.50f);
        if (est.confident) {
            float shiftAlpha = immediate ? 0.55f : 0.32f;
            float scaleAlpha = immediate ? 0.28f : 0.18f;
            alignedUvShiftX = alignedUvShiftX * (1f - shiftAlpha) + est.uvShiftX * shiftAlpha;
            alignedUvShiftY = alignedUvShiftY * (1f - shiftAlpha) + est.uvShiftY * shiftAlpha;
            alignedUwScaleMul = Math.max(0.93f, Math.min(1.09f,
                    alignedUwScaleMul * (1f - scaleAlpha) + est.uwScaleMul * scaleAlpha));
        } else if (!immediate) {
            // Gently relax parallax toward zero on featureless scenes so stale close-up shift never lingers
            alignedUvShiftX *= 0.90f;
            alignedUvShiftY *= 0.90f;
        }
    }

    private void uploadPendingMaskIfNeeded() {
        if (!maskNeedsUpload || maskTexId == 0) return;
        byte[] data;
        int w, h;
        synchronized (maskLock) {
            data = pendingMask;
            w = pendingMaskW;
            h = pendingMaskH;
            maskNeedsUpload = false;
        }
        if (data == null) return;
        if (maskUploadBuf == null || maskUploadBuf.capacity() < data.length) {
            maskUploadBuf = ByteBuffer.allocateDirect(data.length).order(ByteOrder.nativeOrder());
        }
        maskUploadBuf.position(0);
        maskUploadBuf.put(data);
        maskUploadBuf.position(0);
        eglCore.makeDummyCurrent();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId);
        if (w != maskTexW || h != maskTexH) {
            maskTexW = w;
            maskTexH = h;
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, maskUploadBuf);
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, maskUploadBuf);
        }
    }

    private void uploadPendingLutIfNeeded() {
        if (!lutDirty || lutTexId == 0) return;
        byte[] data;
        synchronized (lutLock) {
            if (!lutDirty) return;
            data = pendingLutBytes;
            lutDirty = false;
        }
        if (data == null || data.length < LutManager.ATLAS_BYTES) return;
        lutUploadBuf.position(0);
        lutUploadBuf.put(data, 0, LutManager.ATLAS_BYTES);
        lutUploadBuf.position(0);
        eglCore.makeDummyCurrent();
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, LutManager.ATLAS_W, LutManager.ATLAS_H,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, lutUploadBuf);
    }

    /** Lightweight preview-only redraw at 60fps during zoom/crossfade without touching encoder or segmentation. */
    private void renderPreviewOnly(long nowNs) {
        if (!hasFrame || eglCore == null || previewEglSurface == null) return;
        uploadPendingLutIfNeeded();

        float frozenMix = computeFrozenMix();
        if (liveCrossfade && outgoingDirty && frozenMix > 0.001f && slotHasFrame[outgoingSlot]) {
            captureSlotFrameToFbo(outgoingSlot, fboFrozenId, FROZEN_W, FROZEN_H, identityMatrix);
            outgoingDirty = false;
        }
        GlassShape[] activeGlass = glassShapes;
        boolean needGlass = (activeGlass != null && activeGlass.length > 0);
        int pw = activePreviewW();
        int ph = activePreviewH();

        lastPreviewWallNs = nowNs;
        eglCore.makeCurrent(previewEglSurface);
        GLES20.glViewport(0, 0, previewW, previewH);
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

        int glX = (vpW > 0 && vpH > 0) ? vpLeft : 0;
        int glY = (vpW > 0 && vpH > 0) ? Math.max(0, previewH - (vpTop + vpH)) : 0;
        drawCameraScene(glX, glY, pw, ph, frozenMix, focusPeakingActive, true, false, true);

        if (needGlass) {
            GLES20.glViewport(0, 0, previewW, previewH);
            drawLiquidGlassPass(activeGlass);
        }
        eglCore.swapBuffers(previewEglSurface);

        if (crossfading && !waitingForNewLensFrame && !zoomPreviewPending && glHandler != null) {
            zoomPreviewPending = true;
            glHandler.postDelayed(zoomPreviewTickRunnable, 16L);
        }
    }

    private void renderAllOutputs(long nowNs) {
        if (!hasFrame || eglCore == null) return;
        uploadPendingLutIfNeeded();
        curHdrShadowLift += (targetHdrShadowLift - curHdrShadowLift) * 0.14f;
        curHdrHiCompress += (targetHdrHiCompress - curHdrHiCompress) * 0.14f;
        if (curHdrShadowLift < 0.003f && targetHdrShadowLift == 0f) curHdrShadowLift = 0f;
        if (curHdrHiCompress < 0.003f && targetHdrHiCompress == 0f) curHdrHiCompress = 0f;

        float frozenMix = computeFrozenMix();
        if (liveCrossfade && outgoingDirty && frozenMix > 0.001f && slotHasFrame[outgoingSlot]) {
            captureSlotFrameToFbo(outgoingSlot, fboFrozenId, FROZEN_W, FROZEN_H, identityMatrix);
            outgoingDirty = false;
        }
        GlassShape[] activeGlass = glassShapes;
        boolean needGlass = (previewEglSurface != null && activeGlass != null && activeGlass.length > 0);
        boolean recording = (encoderEglSurface != null);
        boolean is4kRecording = recording && Math.max(encoderW, encoderH) >= 3800;
        boolean heavyRec = isHeavyRecording();

        // During 4K / 60fps / high-speed recording, pace preview redraws so Adreno 610 never drops encoder frames!
        long wallNowNs = System.nanoTime();
        boolean doPreview = previewEglSurface != null;
        if (doPreview && heavyRec) {
            long previewMinNs = is4kRecording ? 48_000_000L : 34_000_000L;
            if ((wallNowNs - lastPreviewWallNs) < previewMinNs) {
                doPreview = false;
            }
        }

        // Smooth rack-in / rack-out bokeh alpha: ZERO blur when scene is empty!
        float targetAlpha = (cinematicBokehEnabled && segHasValidMask) ? 1.0f : 0.0f;
        curBokehAlpha += (targetAlpha - curBokehAlpha) * 0.18f;
        if (curBokehAlpha < 0.003f && targetAlpha == 0f) curBokehAlpha = 0f;

        if (cinematicBokehEnabled && frozenMix < 0.5f) {
            uploadPendingMaskIfNeeded();
            if ((segFrameTick++ & 1) == 0) {
                dispatchAsyncSegmentation();
            }
        }

        boolean bokehVisibleNow = cinematicBokehEnabled && curBokehAlpha > 0.005f && frozenMix < 0.5f;
        boolean encoderNeedsBokeh = recording && bokehVisibleNow && !cleanEncoder;

        // 1. Prioritize Encoder Surface FIRST (unless Cinematic bokeh is baked into MP4)
        //    so video recording never stalls behind preview VSync or Liquid Glass blur!
        if (recording && !encoderNeedsBokeh) {
            renderEncoderFrame(nowNs, frozenMix);
        }

        int pw = activePreviewW();
        int ph = activePreviewH();

        // Shared 2-Pass Separable Smooth Blur (zero ghosting!) for Cinematic Bokeh & Liquid Glass UI.
        // Skip UI-only blur updates during 4K/60fps recording (reuse existing blurred backdrop for zero GPU overhead!).
        boolean runBlur = bokehVisibleNow;
        if (!runBlur && doPreview && needGlass && !heavyRec) {
            long nowMs = SystemClock.uptimeMillis();
            long blurIntervalMs = recording ? 110L : 50L;
            if (lastBlurBackdropMs == 0L || (nowMs - lastBlurBackdropMs) >= blurIntervalMs) {
                lastBlurBackdropMs = nowMs;
                runBlur = true;
            }
        }
        if (runBlur) {
            buildSingleMatrix(liveMatrix, pw, ph, frontMirrored && frontPreviewMirror, computeLiveMicroZoomScale(), false);
            captureLiveFrameToFbo(fboSharpId, BLUR_W, BLUR_H, liveMatrix);

            float stepScale;
            float hlBoost;
            if (bokehVisibleNow) {
                float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - cinematicFStop) / 7.1f));
                stepScale = 1.15f + fFactor * 2.15f;
                hlBoost = 0.45f;
            } else {
                stepScale = 1.85f;
                hlBoost = 0.0f;
            }

            float maskWeight = bokehVisibleNow ? 1f : 0f;
            // Two tighter iterations look smoother than one wide one, which shows ghost edges
            float step = bokehVisibleNow ? stepScale * 0.8f : stepScale;
            runSeparableBlurPass(sharpTexId, fboBlurAId, step / BLUR_W, 0f, hlBoost, maskWeight);
            runSeparableBlurPass(blurTexAId, fboBlurBId, 0f, step / BLUR_H, hlBoost, maskWeight);
            if (bokehVisibleNow) {
                float fine = stepScale * 0.45f;
                runSeparableBlurPass(blurTexBId, fboBlurAId, fine / BLUR_W, 0f, 0f, maskWeight);
                runSeparableBlurPass(blurTexAId, fboBlurBId, 0f, fine / BLUR_H, 0f, maskWeight);
            }
        }

        if (encoderNeedsBokeh) {
            renderEncoderFrame(nowNs, frozenMix);
        }

        // 2. Render Preview (exact 16:9 / 4:3 / 1:1 WYSIWYG viewport with crisp black bars + Liquid Glass UI!)
        if (doPreview) {
            lastPreviewWallNs = System.nanoTime();
            eglCore.makeCurrent(previewEglSurface);
            GLES20.glViewport(0, 0, previewW, previewH);
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

            int glX = (vpW > 0 && vpH > 0) ? vpLeft : 0;
            int glY = (vpW > 0 && vpH > 0) ? Math.max(0, previewH - (vpTop + vpH)) : 0;
            drawCameraScene(glX, glY, pw, ph, frozenMix, focusPeakingActive, true, false, true);

            if (needGlass) {
                GLES20.glViewport(0, 0, previewW, previewH);
                drawLiquidGlassPass(activeGlass);
            }
            eglCore.swapBuffers(previewEglSurface);
        }

        // 3. Run lightweight 32x32 metering/alignment AFTER encoder & preview submit so recording never drops frames
        maybeCalibrateAuxColor();
    }

    private void renderEncoderFrame(long nowNs, float frozenMix) {
        if (encoderEglSurface == null) return;
        // 0.50x guard prevents duplicate bridge ticks without ever dropping jittered 24/30/60fps sensor frames
        long minIntervalNs = trueHighSpeedSlowMo
                ? 0L
                : (long) (0.50 * (1_000_000_000L / Math.max(24, targetEncoderFps)));
        if (lastEncoderWallNs != 0L && (nowNs - lastEncoderWallNs) < minIntervalNs) {
            return;
        }
        lastEncoderWallNs = nowNs;

        // True High-Speed Slo-Mo optional frame skip (e.g. skip every 2nd frame for 2x on 120fps sensor)
        if (trueHighSpeedSlowMo && slowMoFrameSkip > 1) {
            int idx = slowMoIncomingCounter++;
            if ((idx % slowMoFrameSkip) != 0) {
                return;
            }
        }

        // Time-Lapse decimation: only encode 1 of every timeLapseStride frames
        if (timeLapseStride > 1) {
            int idx = timeLapseFrameCounter++;
            if ((idx % timeLapseStride) != 0) {
                return;
            }
        }

        long ptsNs;
        if (trueHighSpeedSlowMo) {
            // Constant buttery 30fps playback timeline from real 60/120/240fps hardware frames!
            double frameDurNs = (1_000_000_000.0 / Math.max(24, targetEncoderFps)) * slowMoPtsMultiplier;
            ptsNs = Math.round(encodedFrameCount * frameDurNs);
        } else if (timeLapseStride > 1) {
            long frameDurNs = 1_000_000_000L / Math.max(24, targetEncoderFps);
            ptsNs = encodedFrameCount * frameDurNs;
        } else if (slowMoTimeScale > 1.05f) {
            long relNs = Math.max(0L, nowNs - recordingStartNs);
            long scaledNs = (long) (relNs * slowMoTimeScale);
            ptsNs = (lastEncoderPtsNs < 0L) ? scaledNs : Math.max(lastEncoderPtsNs + 1_000_000L, scaledNs);
        } else {
            long relNs = Math.max(0L, nowNs - recordingStartNs);
            ptsNs = (lastEncoderPtsNs < 0L) ? relNs : Math.max(lastEncoderPtsNs + 1_000_000L, relNs);
        }
        lastEncoderPtsNs = ptsNs;
        encodedFrameCount++;

        eglCore.makeCurrent(encoderEglSurface);
        GLES20.glViewport(0, 0, encoderW, encoderH);
        if (overlayBitmap == null) {
            drawCameraScene(0, 0, encoderW, encoderH, frozenMix, false, false, encoderRotateLandscape90, !cleanEncoder);
        } else {
            if (!overlayUseScissor) {
                GLES20.glClearColor(0f, 0f, 0f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            }
            drawWithOverlay(frozenMix);
        }
        eglCore.setPresentationTime(encoderEglSurface, ptsNs);
        eglCore.swapBuffers(encoderEglSurface);
        if (onEncoderFrameRendered != null) {
            onEncoderFrameRendered.run();
        }
    }

    /**
     * - On Ultrawide (0.6x..0.99x): drive exact 60fps GPU zoom (liveGlobalZoom / ultrawideBase)
     *   while Camera2 UW stays at native 1.0x -> smooth gradual 0.6 -> 0.7 -> 0.8 -> 0.9 -> 1.0.
     * - In 4K UHD video mode (gpuZoomForMain): drive exact 60fps floating-point GPU zoom (1.0x..8.0x)
     *   on the full 3840x2160 OES stream while keeping SD665 4K ISP steady at 1.0x -> zero stutter/twitch!
     * - On 1080p / Photo Main: hybrid GPU bridge (liveGlobalZoom / currentFrameIspZoom) so preview and
     *   recording never pause at 1.0x waiting for Camera2 ISP zoom latency, then settle cleanly back
     *   to 1.0x (native ISP sharpness) once the exact SENSOR_TIMESTAMP frame catches up.
     */
    /**
     * Smoothly blends in the live-measured Ultrawide FOV scale multiplier as zoom approaches 1.0x,
     * preserving native wide 0.6x FOV while eliminating any size pop at the 0.6x <-> 1.0x handoff.
     */
    private float effectiveUwScaleMul(float globalZoom) {
        float base = Math.max(0.45f, auxLensBaseZoom);
        float span = Math.max(0.15f, 0.98f - base);
        float t = Math.max(0f, Math.min(1f, (globalZoom - base) / span));
        float smooth = t * t * (3f - 2f * t);
        return 1.0f + (alignedUwScaleMul - 1.0f) * smooth;
    }

    private float computeLiveMicroZoomScale() {
        if (auxLensActive) {
            float raw = (liveGlobalZoom / Math.max(0.4f, auxLensBaseZoom)) * effectiveUwScaleMul(liveGlobalZoom);
            return Math.max(1.0f, Math.min(6.0f, raw));
        }
        if (gpuZoomForMain) {
            return Math.max(1.0f, Math.min(8.0f, liveGlobalZoom));
        }
        if (frontMirrored) {
            return 1.0f;
        }
        float bridge = liveGlobalZoom / Math.max(0.4f, currentFrameIspZoom);
        if (Math.abs(bridge - 1.0f) < 0.006f) {
            return 1.0f;
        }
        return Math.max(1.0f, Math.min(3.0f, bridge));
    }

    private void buildMatrices(int outW, int outH, boolean isPreview, boolean rotateLandscape90, float frozenMix) {
        boolean liveMirror = isPreview && slotIsFront[activeSlot] && frontPreviewMirror;
        boolean frozenIsFront = (waitingForNewLensFrame || crossfading) ? outgoingIsFront : slotIsFront[activeSlot];
        boolean frozenMirror = isPreview && frozenIsFront && frontPreviewMirror;
        float liveScale = computeLiveMicroZoomScale();
        float liveShiftX = (crossfading && swapParallaxActive && frozenMix > 0.001f) ? (swapStartUvX * frozenMix) : 0f;
        float liveShiftY = (crossfading && swapParallaxActive && frozenMix > 0.001f) ? (swapStartUvY * frozenMix) : 0f;
        buildSingleMatrix(liveMatrix, outW, outH, cameraBufW, cameraBufH, liveMirror,
                liveScale, rotateLandscape90, liveShiftX, liveShiftY, 1.0f);
        float frozenScale = 1.0f;
        int fBufW = (waitingForNewLensFrame || crossfading) ? outgoingBufW : cameraBufW;
        int fBufH = (waitingForNewLensFrame || crossfading) ? outgoingBufH : cameraBufH;
        if (liveCrossfade && crossfading) {
            if (outgoingWasAux) {
                // Live Main tracks liveGlobalZoom immediately via hybrid GPU bridge,
                // so outgoing Ultrawide scales to the exact same liveGlobalZoom FOV!
                float raw = (liveGlobalZoom / Math.max(0.4f, outgoingBaseZoom)) * effectiveUwScaleMul(liveGlobalZoom);
                frozenScale = Math.max(1.0f, Math.min(3.5f, raw));
            } else if (outgoingGpuMain) {
                frozenScale = Math.max(0.95f, Math.min(8.0f, liveGlobalZoom));
            } else {
                float refZoom = Math.max(0.4f, Math.max(frozenBaseGlobalZoom, outgoingStartIspZoom));
                float ratio = liveGlobalZoom / refZoom;
                frozenScale = Math.max(0.85f, Math.min(4.0f, ratio));
            }
        } else if ((waitingForNewLensFrame || crossfading) && frozenBaseGlobalZoom > 0.4f) {
            float rawFrozen = frozenSourceScale * (liveGlobalZoom / frozenBaseGlobalZoom);
            // Never shrink the frozen 1x Main frame down tiny before UW arrives,
            // and allow frozen UW to glide smoothly past 1x -> 2x without halting at 1.32x!
            float minFrozen = (frozenSourceScale <= 1.02f) ? 0.94f : 0.60f;
            float maxFrozen = (frozenSourceScale > 1.02f) ? 3.60f : 4.0f;
            frozenScale = Math.max(minFrozen, Math.min(maxFrozen, rawFrozen));
        }
        // Match EIS screen-space translation between live and outgoing layers despite differing GPU zoom scales
        float frozenEisScale = Math.max(0.60f, liveScale) / Math.max(0.60f, frozenScale);
        buildSingleMatrix(frozenMatrix, outW, outH, fBufW, fBufH, frozenMirror,
                frozenScale, rotateLandscape90, 0f, 0f, frozenEisScale);
    }

    private void buildSingleMatrix(float[] outMat, int outW, int outH, boolean mirrorX,
                                   float extraScale, boolean rotateLandscape90) {
        buildSingleMatrix(outMat, outW, outH, cameraBufW, cameraBufH, mirrorX, extraScale, rotateLandscape90, 0f, 0f, 1.0f);
    }

    private void buildSingleMatrix(float[] outMat, int outW, int outH, int bufW, int bufH,
                                   boolean mirrorX, float extraScale, boolean rotateLandscape90,
                                   float uvShiftX, float uvShiftY, float eisTransScale) {
        Matrix.setIdentityM(outMat, 0);

        int effW = rotateLandscape90 ? outH : outW;
        int effH = rotateLandscape90 ? outW : outH;
        float camW = (effH >= effW) ? Math.min(bufW, bufH) : Math.max(bufW, bufH);
        float camH = (effH >= effW) ? Math.max(bufW, bufH) : Math.min(bufW, bufH);
        float camAspect = camW / Math.max(1f, camH);
        float outAspect = effW / (float) Math.max(1, effH);

        float scaleX = 1f;
        float scaleY = 1f;
        if (camAspect > outAspect) {
            scaleX = outAspect / camAspect;
        } else {
            scaleY = camAspect / outAspect;
        }

        float totalZoom = gyroStabilizer.getCropScale() * Math.max(0.60f, extraScale);
        float invZoom = 1.0f / totalZoom;

        float sx = scaleX * invZoom * (mirrorX ? -1f : 1f);
        float sy = scaleY * invZoom;

        float[] steady = gyroStabilizer.affine();
        outMat[0] = steady[0];
        outMat[4] = steady[1];
        float eisTx = steady[2] * eisTransScale;
        float eisTy = steady[5] * eisTransScale;
        if (eisTransScale != 1.0f) {
            float maxRoom = Math.max(0f, 0.5f - 0.5f / Math.max(1.0f, totalZoom));
            eisTx = Math.max(-maxRoom, Math.min(maxRoom, eisTx));
            eisTy = Math.max(-maxRoom, Math.min(maxRoom, eisTy));
        }
        outMat[12] = eisTx;
        outMat[1] = steady[3];
        outMat[5] = steady[4];
        outMat[13] = eisTy;
        if (uvShiftX != 0f || uvShiftY != 0f) {
            Matrix.translateM(outMat, 0, uvShiftX, uvShiftY, 0f);
        }
        Matrix.scaleM(outMat, 0, sx, sy, 1f);
        if (rotateLandscape90) {
            // Maps landscape 3840x2160 buffer coords -> upright portrait coords before scaling
            // (matches MediaMuxer orientationHint + 90deg CW playback!)
            Matrix.rotateM(outMat, 0, -90f, 0f, 0f, 1f);
        }
    }

    private void captureLiveFrameToFbo(int targetFbo, int w, int h, float[] userMat) {
        captureSlotFrameToFbo(activeSlot, targetFbo, w, h, userMat);
    }

    private void captureSlotFrameToFbo(int slot, int targetFbo, int w, int h, float[] userMat) {
        int idx = (slot == 1) ? 1 : 0;
        eglCore.makeDummyCurrent();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(fboProgram);

        int aPos = GLES20.glGetAttribLocation(fboProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(fboProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(fboProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(fboProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(fboProgram, "uFrozenMatrix");
        int uLive = GLES20.glGetUniformLocation(fboProgram, "uLiveTex");

        GLES20.glUniformMatrix4fv(uTexM, 1, false, slotStMatrices[idx], 0);
        GLES20.glUniformMatrix4fv(uLiveM, 1, false, userMat, 0);
        if (uFrzM >= 0) GLES20.glUniformMatrix4fv(uFrzM, 1, false, identityMatrix, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexIds[idx]);
        GLES20.glUniform1i(uLive, 0);

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void runSeparableBlurPass(int srcTexId, int dstFboId, float stepX, float stepY,
                                      float highlightBoost, float maskWeight) {
        eglCore.makeDummyCurrent();
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, dstFboId);
        GLES20.glViewport(0, 0, BLUR_W, BLUR_H);
        GLES20.glUseProgram(blurProgram);

        int aPos = GLES20.glGetAttribLocation(blurProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(blurProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(blurProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(blurProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(blurProgram, "uFrozenMatrix");
        int uSrc = GLES20.glGetUniformLocation(blurProgram, "uSrcTex");
        int uStep = GLES20.glGetUniformLocation(blurProgram, "uStep");
        int uHl = GLES20.glGetUniformLocation(blurProgram, "uHighlightBoost");

        if (uTexM >= 0) GLES20.glUniformMatrix4fv(uTexM, 1, false, identityMatrix, 0);
        if (uLiveM >= 0) GLES20.glUniformMatrix4fv(uLiveM, 1, false, identityMatrix, 0);
        if (uFrzM >= 0) GLES20.glUniformMatrix4fv(uFrzM, 1, false, identityMatrix, 0);
        GLES20.glUniform2f(uStep, stepX, stepY);
        GLES20.glUniform1f(uHl, highlightBoost);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(blurProgram, "uMaskWeight"), maskWeight);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(blurProgram, "uMaskTex"), 1);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTexId);
        GLES20.glUniform1i(uSrc, 0);

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    /**
     * Draws either a single camera stream or a Dual Cam Video composition (Bubble PiP / 50-50 Split)
     * into the target viewport, handling portrait preview, portrait encoder, and 90-deg rotated landscape encoder.
     */
    private void drawCameraScene(int vpX, int vpY, int outW, int outH, float frozenMix,
                                 boolean peaking, boolean isPreview, boolean rotateEnc90, boolean withBokeh) {
        int secSlot = 1 - activeSlot;
        int mode = dualCamMode;
        boolean dualActive = (mode != DUAL_CAM_OFF) && slotHasFrame[secSlot] && dualPipProgram != 0;
        if (!dualActive) {
            GLES20.glViewport(vpX, vpY, outW, outH);
            buildMatrices(outW, outH, isPreview, rotateEnc90, frozenMix);
            drawMainPass(frozenMix, peaking, outW, outH, isPreview, rotateEnc90, withBokeh);
            return;
        }

        boolean swapped = dualCamSwapped;
        if (mode == DUAL_CAM_SPLIT) {
            // Upright 50/50 Top & Bottom split with a crisp 0.4% dark divider line
            float topBottom = 0.502f;
            float halfH = 0.498f;
            int tx = vpX + Math.round(outW * (rotateEnc90 ? (1f - topBottom - halfH) : 0f));
            int ty = vpY + Math.round(outH * (rotateEnc90 ? 0f : topBottom));
            int tw = Math.max(2, Math.round(outW * (rotateEnc90 ? halfH : 1f)));
            int th = Math.max(2, Math.round(outH * (rotateEnc90 ? 1f : halfH)));

            int bx = vpX + Math.round(outW * (rotateEnc90 ? (1f - halfH) : 0f));
            int by = vpY;
            int bw = Math.max(2, Math.round(outW * (rotateEnc90 ? halfH : 1f)));
            int bh = Math.max(2, Math.round(outH * (rotateEnc90 ? 1f : halfH)));

            if (!swapped) {
                drawDualSlotBox(secSlot, tx, ty, tw, th, isPreview, rotateEnc90, false);
                GLES20.glViewport(bx, by, bw, bh);
                buildMatrices(bw, bh, isPreview, rotateEnc90, frozenMix);
                drawMainPass(frozenMix, peaking, bw, bh, isPreview, rotateEnc90, withBokeh);
            } else {
                GLES20.glViewport(tx, ty, tw, th);
                buildMatrices(tw, th, isPreview, rotateEnc90, frozenMix);
                drawMainPass(frozenMix, peaking, tw, th, isPreview, rotateEnc90, withBokeh);
                drawDualSlotBox(secSlot, bx, by, bw, bh, isPreview, rotateEnc90, false);
            }
            return;
        }

        // DUAL_CAM_PIP: full-frame main camera + sleek rounded floating Bubble in top-right upright corner
        if (!swapped) {
            GLES20.glViewport(vpX, vpY, outW, outH);
            buildMatrices(outW, outH, isPreview, rotateEnc90, frozenMix);
            drawMainPass(frozenMix, peaking, outW, outH, isPreview, rotateEnc90, withBokeh);
        } else {
            drawDualSlotBox(secSlot, vpX, vpY, outW, outH, isPreview, rotateEnc90, false);
        }

        float pipW = 0.30f;
        float pipH = 0.30f;
        float pipLeft = 1.0f - 0.045f - pipW;
        float pipBottom = 1.0f - 0.135f - pipH;
        int px = vpX + Math.round(outW * (rotateEnc90 ? (1f - pipBottom - pipH) : pipLeft));
        int py = vpY + Math.round(outH * (rotateEnc90 ? pipLeft : pipBottom));
        int pw = Math.max(2, Math.round(outW * (rotateEnc90 ? pipH : pipW)));
        int ph = Math.max(2, Math.round(outH * (rotateEnc90 ? pipW : pipH)));
        int pipSlot = swapped ? activeSlot : secSlot;
        drawDualSlotBox(pipSlot, px, py, pw, ph, isPreview, rotateEnc90, true);
    }

    private void drawDualSlotBox(int slot, int x, int y, int w, int h,
                                 boolean isPreview, boolean rotateEnc90, boolean roundedBubble) {
        int idx = (slot == 1) ? 1 : 0;
        GLES20.glViewport(x, y, w, h);
        boolean mirror = isPreview && slotIsFront[idx] && frontPreviewMirror;
        float zoomScale = (idx == activeSlot) ? computeLiveMicroZoomScale() : 1.0f;
        buildDualSlotMatrix(secondaryMatrix, w, h, slotBufW[idx], slotBufH[idx], mirror, zoomScale, rotateEnc90);

        GLES20.glUseProgram(dualPipProgram);
        int aPos = GLES20.glGetAttribLocation(dualPipProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(dualPipProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(dualPipProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(dualPipProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(dualPipProgram, "uFrozenMatrix");
        int uLive = GLES20.glGetUniformLocation(dualPipProgram, "uLiveTex");
        int uLut = GLES20.glGetUniformLocation(dualPipProgram, "uLutTex");
        int uLutEn = GLES20.glGetUniformLocation(dualPipProgram, "uLutEnabled");
        int uLeica = GLES20.glGetUniformLocation(dualPipProgram, "uLeicaFilter");
        int uRot90 = GLES20.glGetUniformLocation(dualPipProgram, "uRotateEnc90");
        int uBoxSize = GLES20.glGetUniformLocation(dualPipProgram, "uBoxSize");
        int uCorner = GLES20.glGetUniformLocation(dualPipProgram, "uCornerRadius");
        int uBorder = GLES20.glGetUniformLocation(dualPipProgram, "uBorderPx");

        GLES20.glUniformMatrix4fv(uTexM, 1, false, slotStMatrices[idx], 0);
        GLES20.glUniformMatrix4fv(uLiveM, 1, false, secondaryMatrix, 0);
        if (uFrzM >= 0) GLES20.glUniformMatrix4fv(uFrzM, 1, false, identityMatrix, 0);
        if (uLeica >= 0) GLES20.glUniform1f(uLeica, (float) leicaFilterMode);
        if (uLutEn >= 0) GLES20.glUniform1f(uLutEn, (lutActive && lutTexId != 0) ? 1.0f : 0.0f);
        if (uRot90 >= 0) GLES20.glUniform1f(uRot90, rotateEnc90 ? 1.0f : 0.0f);
        if (uBoxSize >= 0) GLES20.glUniform2f(uBoxSize, (float) w, (float) h);
        float minDim = Math.min(w, h);
        if (uCorner >= 0) GLES20.glUniform1f(uCorner, roundedBubble ? minDim * 0.16f : 0f);
        if (uBorder >= 0) GLES20.glUniform1f(uBorder, roundedBubble ? Math.max(2f, minDim * 0.014f) : 0f);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexIds[idx]);
        GLES20.glUniform1i(uLive, 0);

        if (uLut >= 0 && lutTexId != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE4);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId);
            GLES20.glUniform1i(uLut, 4);
        }

        if (roundedBubble) {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        }
        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        if (roundedBubble) {
            GLES20.glDisable(GLES20.GL_BLEND);
        }
    }

    /** Aspect-correct center crop matrix for secondary/front Dual Cam box without rear-gyro warp. */
    private static void buildDualSlotMatrix(float[] outMat, int outW, int outH, int bufW, int bufH,
                                            boolean mirrorX, float extraScale, boolean rotateLandscape90) {
        Matrix.setIdentityM(outMat, 0);
        int effW = rotateLandscape90 ? outH : outW;
        int effH = rotateLandscape90 ? outW : outH;
        float camW = (effH >= effW) ? Math.min(bufW, bufH) : Math.max(bufW, bufH);
        float camH = (effH >= effW) ? Math.max(bufW, bufH) : Math.min(bufW, bufH);
        float camAspect = camW / Math.max(1f, camH);
        float outAspect = effW / (float) Math.max(1, effH);

        float scaleX = 1f;
        float scaleY = 1f;
        if (camAspect > outAspect) {
            scaleX = outAspect / camAspect;
        } else {
            scaleY = camAspect / outAspect;
        }
        float invZoom = 1.0f / Math.max(1.0f, extraScale);
        Matrix.scaleM(outMat, 0, scaleX * invZoom * (mirrorX ? -1f : 1f), scaleY * invZoom, 1f);
        if (rotateLandscape90) {
            Matrix.rotateM(outMat, 0, -90f, 0f, 0f, 1f);
        }
    }

    private void drawMainPass(float frozenMix, boolean peaking, int w, int h,
                              boolean isPreview, boolean rotateEnc90, boolean withBokeh) {
        GLES20.glUseProgram(mainProgram);

        int aPos = GLES20.glGetAttribLocation(mainProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(mainProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(mainProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(mainProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(mainProgram, "uFrozenMatrix");
        int uLive = GLES20.glGetUniformLocation(mainProgram, "uLiveTex");
        int uFrozen = GLES20.glGetUniformLocation(mainProgram, "uFrozenTex");
        int uBokeh = GLES20.glGetUniformLocation(mainProgram, "uBokehTex");
        int uMask = GLES20.glGetUniformLocation(mainProgram, "uMaskTex");
        int uLut = GLES20.glGetUniformLocation(mainProgram, "uLutTex");
        int uLutEn = GLES20.glGetUniformLocation(mainProgram, "uLutEnabled");
        int uMix = GLES20.glGetUniformLocation(mainProgram, "uFrozenMix");
        int uPeak = GLES20.glGetUniformLocation(mainProgram, "uPeaking");
        int uBokehStr = GLES20.glGetUniformLocation(mainProgram, "uBokehStrength");
        int uRot90 = GLES20.glGetUniformLocation(mainProgram, "uRotateEnc90");
        int uFlipX = GLES20.glGetUniformLocation(mainProgram, "uFlipMaskX");
        int uLeica = GLES20.glGetUniformLocation(mainProgram, "uLeicaFilter");
        int uStep = GLES20.glGetUniformLocation(mainProgram, "uTexelStep");
        int uAuxSh = GLES20.glGetUniformLocation(mainProgram, "uAuxSharpen");
        int uAuxCol = GLES20.glGetUniformLocation(mainProgram, "uAuxColorGain");
        int uLiveAux = GLES20.glGetUniformLocation(mainProgram, "uLiveIsAux");
        int uFrzAux = GLES20.glGetUniformLocation(mainProgram, "uFrozenIsAux");
        int uHdrLift = GLES20.glGetUniformLocation(mainProgram, "uHdrShadowLift");
        int uHdrComp = GLES20.glGetUniformLocation(mainProgram, "uHdrHiCompress");

        GLES20.glUniformMatrix4fv(uTexM, 1, false, stMatrix, 0);
        GLES20.glUniformMatrix4fv(uLiveM, 1, false, liveMatrix, 0);
        GLES20.glUniformMatrix4fv(uFrzM, 1, false, frozenMatrix, 0);
        GLES20.glUniform1f(uMix, frozenMix);
        GLES20.glUniform1f(uPeak, peaking ? 1.0f : 0.0f);

        boolean liveIsUw = auxLensActive && auxLensBaseZoom < 0.95f && !frontMirrored;
        boolean frzIsUw = outgoingWasAux && outgoingBaseZoom < 0.95f && !frontMirrored;
        if (uAuxSh >= 0) {
            float uwSharp = 0.0f;
            if (liveIsUw) {
                float base = Math.max(0.45f, auxLensBaseZoom);
                float prog = Math.max(0f, Math.min(1f, (liveGlobalZoom - base) / Math.max(0.15f, 1.0f - base)));
                uwSharp = 0.58f + 0.40f * prog;
            }
            GLES20.glUniform1f(uAuxSh, uwSharp);
        }
        if (uLiveAux >= 0) GLES20.glUniform1f(uLiveAux, liveIsUw ? 1.0f : 0.0f);
        if (uFrzAux >= 0) GLES20.glUniform1f(uFrzAux, frzIsUw ? 1.0f : 0.0f);
        if (uAuxCol >= 0) {
            float gR, gG, gB;
            synchronized (auxColorGain) {
                gR = auxColorGain[0];
                gG = auxColorGain[1];
                gB = auxColorGain[2];
            }
            GLES20.glUniform3f(uAuxCol, gR, gG, gB);
        }
        boolean applyHdr = hdrBalanceEnabled && !frontMirrored;
        if (uHdrLift >= 0) GLES20.glUniform1f(uHdrLift, applyHdr ? curHdrShadowLift : 0f);
        if (uHdrComp >= 0) GLES20.glUniform1f(uHdrComp, applyHdr ? curHdrHiCompress : 0f);

        float bokehStrength = 0f;
        if (withBokeh && cinematicBokehEnabled && curBokehAlpha > 0.005f) {
            float fStr = Math.max(0.32f, Math.min(1.0f, (8.8f - cinematicFStop) / 7.4f));
            bokehStrength = fStr * curBokehAlpha;
        }
        // The ghost takes the bokeh texture's place; the two are never used together
        boolean ghost = isPreview && ghostMode > 0;
        if (ghost) bokehStrength = 0f;
        GLES20.glUniform1f(GLES20.glGetUniformLocation(mainProgram, "uGhostMode"), ghost ? ghostMode : 0f);
        GLES20.glUniform1f(uBokehStr, bokehStrength);
        if (uRot90 >= 0) GLES20.glUniform1f(uRot90, rotateEnc90 ? 1.0f : 0.0f);
        if (uFlipX >= 0) {
            boolean flip = !isPreview && frontMirrored && frontPreviewMirror;
            GLES20.glUniform1f(uFlipX, flip ? 1.0f : 0.0f);
        }
        setMaskScale(w, h, rotateEnc90);
        GLES20.glUniform1f(uLeica, (float) leicaFilterMode);
        if (uLutEn >= 0) GLES20.glUniform1f(uLutEn, (lutActive && lutTexId != 0) ? 1.0f : 0.0f);
        GLES20.glUniform2f(uStep, 1.5f / Math.max(1, w), 1.5f / Math.max(1, h));

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glUniform1i(uLive, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frozenTexId);
        GLES20.glUniform1i(uFrozen, 1);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ghost ? ghostTex : blurTexBId);
        GLES20.glUniform1i(uBokeh, 2);

        if (uMask >= 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId);
            GLES20.glUniform1i(uMask, 3);
        }

        if (uLut >= 0 && lutTexId != 0) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE4);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId);
            GLES20.glUniform1i(uLut, 4);
        }

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    /**
     * The mask and blur textures cover what the preview shows. Video has its own aspect ratio,
     * so its coordinates are scaled to line up (both are center crops of the camera frame).
     */
    private void setMaskScale(int outW, int outH, boolean rotated) {
        float camera = Math.min(cameraBufW, cameraBufH) / (float) Math.max(1, Math.max(cameraBufW, cameraBufH));
        float out = (rotated ? outH : outW) / (float) Math.max(1, rotated ? outW : outH);
        float preview = activePreviewW() / (float) Math.max(1, activePreviewH());
        float x = Math.min(1f, out / camera) / Math.min(1f, preview / camera);
        float y = Math.min(1f, camera / out) / Math.min(1f, camera / preview);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(mainProgram, "uMaskScale"), x, y);
    }

    private void drawLiquidGlassPass(GlassShape[] shapes) {
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glUseProgram(liquidGlassProgram);

        int aPos = GLES20.glGetAttribLocation(liquidGlassProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(liquidGlassProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(liquidGlassProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(liquidGlassProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(liquidGlassProgram, "uFrozenMatrix");
        int uBlur = GLES20.glGetUniformLocation(liquidGlassProgram, "uBackdropBlur");
        int uSharp = GLES20.glGetUniformLocation(liquidGlassProgram, "uBackdropSharp");
        int uVp = GLES20.glGetUniformLocation(liquidGlassProgram, "uViewport");
        int uRect = GLES20.glGetUniformLocation(liquidGlassProgram, "uShapeRect");
        int uRad = GLES20.glGetUniformLocation(liquidGlassProgram, "uRadius");
        int uLight = GLES20.glGetUniformLocation(liquidGlassProgram, "uLightDir");
        int uTint = GLES20.glGetUniformLocation(liquidGlassProgram, "uGlassTint");
        int uOpacity = GLES20.glGetUniformLocation(liquidGlassProgram, "uGlassOpacity");

        if (uTexM >= 0) GLES20.glUniformMatrix4fv(uTexM, 1, false, identityMatrix, 0);
        if (uLiveM >= 0) GLES20.glUniformMatrix4fv(uLiveM, 1, false, identityMatrix, 0);
        if (uFrzM >= 0) GLES20.glUniformMatrix4fv(uFrzM, 1, false, identityMatrix, 0);
        GLES20.glUniform2f(uVp, previewW, previewH);
        // Flip Y for GL bottom-left coordinate space
        GLES20.glUniform2f(uLight, gyroStabilizer.getLightDirX(), -gyroStabilizer.getLightDirY());
        if (uOpacity >= 0) GLES20.glUniform1f(uOpacity, liquidGlassTint);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexBId);
        GLES20.glUniform1i(uBlur, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sharpTexId);
        GLES20.glUniform1i(uSharp, 1);

        bindQuad(aPos, aTex);

        int count = Math.min(MAX_GLASS_SHAPES, shapes.length);
        for (int i = 0; i < count; i++) {
            GlassShape s = shapes[i];
            if (s == null) continue;
            float w = s.rightPx - s.leftPx;
            float h = s.bottomPx - s.topPx;
            if (w < 4f || h < 4f) continue;

            float cx = (s.leftPx + s.rightPx) * 0.5f;
            float cy = previewH - (s.topPx + s.bottomPx) * 0.5f; // Android top-left -> GL bottom-left
            GLES20.glUniform4f(uRect, cx, cy, w * 0.5f, h * 0.5f);
            GLES20.glUniform1f(uRad, s.radiusPx);
            GLES20.glUniform4f(uTint, s.tintR, s.tintG, s.tintB, s.tintA);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private void bindQuad(int aPos, int aTex) {
        quadBuf.position(0);
        GLES20.glEnableVertexAttribArray(aPos);
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quadBuf);
        quadBuf.position(2);
        GLES20.glEnableVertexAttribArray(aTex);
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 16, quadBuf);
    }

    private void initGlResources() {
        mainProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_MAIN);
        fboProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_CAPTURE_FBO);
        blurProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_SEPARABLE_BLUR);
        liquidGlassProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_LIQUID_GLASS);
        dualPipProgram = createProgram(VERTEX_SHADER, FRAGMENT_SHADER_DUAL_PIP);

        int[] tex = new int[9];
        GLES20.glGenTextures(9, tex, 0);
        oesTexIds[0] = tex[0];
        oesTexIds[1] = tex[8];
        oesTexId = oesTexIds[0];
        frozenTexId = tex[1];
        sharpTexId = tex[2];
        blurTexAId = tex[3];
        blurTexBId = tex[4];
        segTexId = tex[5];
        maskTexId = tex[6];
        lutTexId = tex[7];

        for (int i = 0; i < 2; i++) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexIds[i]);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        }

        int[] fbos = new int[5];
        GLES20.glGenFramebuffers(5, fbos, 0);
        fboFrozenId = fbos[0];
        fboSharpId = fbos[1];
        fboBlurAId = fbos[2];
        fboBlurBId = fbos[3];
        fboSegId = fbos[4];

        setupFboTexture(fboFrozenId, frozenTexId, FROZEN_W, FROZEN_H);
        setupFboTexture(fboSharpId, sharpTexId, BLUR_W, BLUR_H);
        setupFboTexture(fboBlurAId, blurTexAId, BLUR_W, BLUR_H);
        setupFboTexture(fboBlurBId, blurTexBId, BLUR_W, BLUR_H);

        // A single black texel until the first matte arrives: nothing is blurred
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        ByteBuffer black = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, black);

        // Initialize 1024x32 3D LUT texture strip (GL_LINEAR for exact hardware bilinear RG + shader mix B)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, LutManager.ATLAS_W, LutManager.ATLAS_H, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
    }

    private void setupFboTexture(int targetFbo, int targetTex, int w, int h) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, targetTex);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targetFbo);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, targetTex, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    static int createProgram(String vSrc, String fSrc) {
        int vs = compileShader(GLES20.GL_VERTEX_SHADER, vSrc);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fSrc);
        int prog = GLES20.glCreateProgram();
        GLES20.glAttachShader(prog, vs);
        GLES20.glAttachShader(prog, fs);
        GLES20.glLinkProgram(prog);
        int[] linkStatus = new int[1];
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0);
        if (linkStatus[0] != GLES20.GL_TRUE) {
            String log = GLES20.glGetProgramInfoLog(prog);
            GLES20.glDeleteProgram(prog);
            throw new RuntimeException("GL program link failed: " + log);
        }
        return prog;
    }

    private static int compileShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] compiled = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0);
        if (compiled[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new RuntimeException("GL shader compile failed: " + log);
        }
        return shader;
    }
}
