package id.ginkgo.cinezoom.gl;

import android.graphics.SurfaceTexture;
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

    private static final String VERTEX_SHADER =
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
    private static final String FRAGMENT_SHADER_CAPTURE_FBO =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uLiveTex;\n" +
            "varying vec2 vTexOes;\n" +
            "void main() {\n" +
            "  gl_FragColor = texture2D(uLiveTex, vTexOes);\n" +
            "}\n";

    // Smooth 9-tap separable Gaussian blur on display-aligned 2D texture (2 passes -> creamy DSLR bokeh, 0 ghosting!)
    private static final String FRAGMENT_SHADER_SEPARABLE_BLUR =
            "precision mediump float;\n" +
            "uniform sampler2D uSrcTex;\n" +
            "uniform vec2 uStep;\n" +
            "uniform float uHighlightBoost;\n" +
            "varying vec2 vScreenUv;\n" +
            "vec3 sampleWeighted(vec2 uv, float baseW, inout float wSum) {\n" +
            "  vec3 c = texture2D(uSrcTex, clamp(uv, vec2(0.002), vec2(0.998))).rgb;\n" +
            "  float l = dot(c, vec3(0.299, 0.587, 0.114));\n" +
            "  float w = baseW * (1.0 + uHighlightBoost * smoothstep(0.68, 0.98, l));\n" +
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

    // Main camera composition shader (Live + Lens-Swap Crossfade + Natural Cinematic Depth Bokeh + Preview Focus Peaking)
    private static final String FRAGMENT_SHADER_MAIN =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float;\n" +
            "uniform samplerExternalOES uLiveTex;\n" +
            "uniform sampler2D uFrozenTex;\n" +
            "uniform sampler2D uBokehTex;\n" +
            "uniform float uFrozenMix;\n" +
            "uniform float uPeaking;\n" +
            "uniform float uBokehStrength;\n" +
            "uniform float uIsPortraitFace;\n" +
            "uniform vec4 uSubjectRect;\n" +
            "uniform float uLeicaFilter;\n" +
            "uniform vec2 uTexelStep;\n" +
            "varying vec2 vTexOes;\n" +
            "varying vec2 vTexFrozen;\n" +
            "varying vec2 vScreenUv;\n" +
            "float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }\n" +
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
            "    // Filmic S-curve toe & shoulder for Leica M-style micro-contrast\n" +
            "    vec3 sCurve = sat * sat * (3.0 - 2.0 * sat);\n" +
            "    sat = mix(sat, sCurve, 0.36);\n" +
            "    sat = clamp((sat - 0.48) * 1.16 + 0.43, 0.0, 1.0);\n" +
            "    // Subtle cool shadows + warm ivory highlights\n" +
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
            "  vec4 col = live;\n" +
            "  if (uFrozenMix > 0.001) {\n" +
            "    vec4 frz = texture2D(uFrozenTex, vTexFrozen);\n" +
            "    col = mix(live, frz, uFrozenMix);\n" +
            "  }\n" +
            "  if (uBokehStrength > 0.01 && uFrozenMix < 0.5) {\n" +
            "    float blurMask;\n" +
            "    if (uIsPortraitFace > 0.5) {\n" +
            "      // Anatomical Person Silhouette (Head+Hair + Neck + Shoulders/Torso extending cleanly to bottom edge)\n" +
            "      vec2 headCenter = vec2(uSubjectRect.x, min(0.96, uSubjectRect.y + uSubjectRect.w * 0.08));\n" +
            "      vec2 headRad = max(vec2(0.11, 0.085), vec2(uSubjectRect.z * 1.18, uSubjectRect.w * 1.38));\n" +
            "      float distHead = length((vScreenUv - headCenter) / headRad);\n" +
            "      // Neck bridge\n" +
            "      vec2 neckCenter = vec2(uSubjectRect.x, uSubjectRect.y - uSubjectRect.w * 0.95);\n" +
            "      vec2 neckRad = vec2(headRad.x * 0.68, headRad.y * 0.85);\n" +
            "      float distNeck = length((vScreenUv - neckCenter) / neckRad);\n" +
            "      // Full shoulders & body extending all the way down to bottom of frame (y <= shoulderTop)\n" +
            "      float shoulderTop = uSubjectRect.y - uSubjectRect.w * 0.82;\n" +
            "      float belowShoulder = max(0.0, shoulderTop - vScreenUv.y);\n" +
            "      float bodyHalfW = mix(headRad.x * 1.78, headRad.x * 2.45, clamp(belowShoulder * 2.4, 0.0, 1.0));\n" +
            "      float dxBody = abs(vScreenUv.x - uSubjectRect.x) / max(0.18, bodyHalfW);\n" +
            "      float dyTop = max(0.0, vScreenUv.y - shoulderTop) / max(0.08, headRad.y * 0.85);\n" +
            "      float distBody = length(vec2(dxBody, dyTop));\n" +
            "      float geoDist = min(min(distHead, distNeck), distBody);\n" +
            "      // Tight sharp core (<0.86) and smooth outer background (>1.42)\n" +
            "      float baseMask = smoothstep(0.84, 1.44, geoDist);\n" +
            "      // Real-time Edge-Aware Color-Affinity Refinement inside the transition band\n" +
            "      if (baseMask > 0.04 && baseMask < 0.96) {\n" +
            "        vec2 uvFace = clamp(uSubjectRect.xy, vec2(0.05), vec2(0.95));\n" +
            "        vec2 uvHair = clamp(vec2(uSubjectRect.x, uSubjectRect.y + uSubjectRect.w * 0.72), vec2(0.05), vec2(0.95));\n" +
            "        vec2 uvTorso = clamp(vec2(uSubjectRect.x, uSubjectRect.y - uSubjectRect.w * 1.90), vec2(0.05), vec2(0.95));\n" +
            "        vec3 cFace = texture2D(uBokehTex, uvFace).rgb;\n" +
            "        vec3 cHair = texture2D(uBokehTex, uvHair).rgb;\n" +
            "        vec3 cTorso = texture2D(uBokehTex, uvTorso).rgb;\n" +
            "        float dCol = min(length(col.rgb - cFace), min(length(col.rgb - cHair), length(col.rgb - cTorso)));\n" +
            "        // Pixels similar to subject stay sharp; high-contrast background pixels drop sharply into blur\n" +
            "        float fgAffinity = 1.0 - smoothstep(0.14, 0.42, dCol);\n" +
            "        baseMask = clamp(baseMask + (0.45 - fgAffinity) * 0.65 * (1.0 - abs(baseMask - 0.5) * 2.0), 0.0, 1.0);\n" +
            "      }\n" +
            "      blurMask = baseMask;\n" +
            "    } else {\n" +
            "      // Rack-focus tapped object plane with color-affinity edge preservation\n" +
            "      vec2 objRad = max(vec2(0.20, 0.16), vec2(uSubjectRect.z * 1.45, uSubjectRect.w * 1.35));\n" +
            "      float geoDist = length((vScreenUv - uSubjectRect.xy) / objRad);\n" +
            "      float baseMask = smoothstep(0.76, 1.55, geoDist);\n" +
            "      if (baseMask > 0.04 && baseMask < 0.96) {\n" +
            "        vec3 cObj = texture2D(uBokehTex, clamp(uSubjectRect.xy, vec2(0.05), vec2(0.95))).rgb;\n" +
            "        float fgAffinity = 1.0 - smoothstep(0.15, 0.45, length(col.rgb - cObj));\n" +
            "        baseMask = clamp(baseMask + (0.42 - fgAffinity) * 0.58 * (1.0 - abs(baseMask - 0.5) * 2.0), 0.0, 1.0);\n" +
            "      }\n" +
            "      blurMask = baseMask;\n" +
            "    }\n" +
            "    blurMask = clamp(blurMask * blurMask * (3.0 - 2.0 * blurMask) * uBokehStrength, 0.0, 1.0);\n" +
            "    if (blurMask > 0.005) {\n" +
            "      vec4 bokeh = texture2D(uBokehTex, vTexFrozen);\n" +
            "      col = mix(col, bokeh, blurMask);\n" +
            "    }\n" +
            "  }\n" +
            "  col.rgb = applyLeicaColor(col.rgb, uLeicaFilter, vScreenUv);\n" +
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

    private final GyroStabilizer gyroStabilizer;
    private HandlerThread glThread;
    private Handler glHandler;

    private EglCore eglCore;
    private EGLSurface previewEglSurface;
    private EGLSurface encoderEglSurface;

    private int previewW = 1080;
    private int previewH = 1920;
    private int encoderW = 1920;
    private int encoderH = 1080;
    private int cameraBufW = 1920;
    private int cameraBufH = 1080;
    private boolean frontMirrored = false;

    private int oesTexId = 0;
    private SurfaceTexture cameraSurfaceTexture;
    private Surface cameraSurface;
    private boolean hasFrame = false;

    // FBOs:
    // 1. frozenTex (lens-swap crossfade)
    // 2. sharpBackdropTex (display-aligned sharp preview backdrop for blur & Liquid Glass refraction)
    // 3. blurTexA + blurTexB (2-pass smooth separable optical blur for Cinematic Bokeh AND Liquid Glass!)
    private int fboFrozenId = 0, frozenTexId = 0;
    private int fboSharpId = 0, sharpTexId = 0;
    private int fboBlurAId = 0, blurTexAId = 0;
    private int fboBlurBId = 0, blurTexBId = 0;

    private static final int FROZEN_W = 720, FROZEN_H = 1280;
    private static final int BLUR_W = 360, BLUR_H = 640;

    private int mainProgram = 0;
    private int fboProgram = 0;
    private int blurProgram = 0;
    private int liquidGlassProgram = 0;
    private FloatBuffer quadBuf;

    private final float[] stMatrix = new float[16];
    private final float[] liveMatrix = new float[16];
    private final float[] frozenMatrix = new float[16];
    private final float[] identityMatrix = new float[16];

    // Lens transition state (bidirectional FOV-matched optical crossfade)
    private boolean waitingForNewLensFrame = false;
    private boolean newLensSignaled = false;
    private int settleFramesRemaining = 0;
    private boolean crossfading = false;
    private long crossfadeStartMs = 0L;
    private static final long CROSSFADE_DURATION_MS = 220L;
    private float frozenBaseGlobalZoom = 1.0f;
    private volatile float liveGlobalZoom = 1.0f;
    private volatile float appliedIspGlobalZoom = 1.0f;

    // Focus peaking, Leica real-time color grading & iOS 27 Liquid Glass transparency slider
    private volatile boolean focusPeakingActive = false;
    private volatile int leicaFilterMode = 0;
    private volatile float liquidGlassTint = 0.50f;

    // Cinematic Mode bokeh state
    private volatile boolean cinematicBokehEnabled = false;
    private volatile float cinematicFStop = 2.0f;
    private volatile float targetCineX = 0.5f;
    private volatile float targetCineY = 0.55f;
    private volatile float targetCineRx = 0.24f;
    private volatile float targetCineRy = 0.22f;
    private volatile boolean targetIsFace = false;
    private float curCineX = 0.5f, curCineY = 0.55f, curCineRx = 0.24f, curCineRy = 0.22f;

    // QWEA0 Liquid Glass shapes rendered on Preview
    private volatile GlassShape[] glassShapes = new GlassShape[0];

    // Encoder state (supports normal, Time-Lapse frame decimation, and Slo-Mo PTS scaling)
    private Runnable onEncoderFrameRendered;
    private long recordingStartNs = 0L;
    private long lastEncoderWallNs = 0L;
    private long lastEncoderPtsNs = -1L;
    private int targetEncoderFps = 30;
    private int timeLapseStride = 1;      // >1 for Time-Lapse (capture 1 of every N frames)
    private int timeLapseFrameCounter = 0;
    private long encodedFrameCount = 0L;
    private float slowMoTimeScale = 1.0f; // >1.0f for Slo-Mo (e.g. 2.0f or 4.0f)
    private boolean bridgeTickerRunning = false;

    private final Runnable bridgeTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!bridgeTickerRunning) return;
            if (waitingForNewLensFrame) {
                renderAllOutputs(System.nanoTime());
                glHandler.postDelayed(this, 33L);
            } else {
                bridgeTickerRunning = false;
            }
        }
    };

    public GlVideoEngine(GyroStabilizer gyroStabilizer) {
        this.gyroStabilizer = gyroStabilizer;
        Matrix.setIdentityM(stMatrix, 0);
        Matrix.setIdentityM(identityMatrix, 0);
        quadBuf = ByteBuffer.allocateDirect(FULL_QUAD.length * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer();
        quadBuf.put(FULL_QUAD);
        quadBuf.position(0);
    }

    public void start(SurfaceReadyCallback callback) {
        glThread = new HandlerThread("CineZoomGL");
        glThread.start();
        glHandler = new Handler(glThread.getLooper());
        glHandler.post(() -> {
            eglCore = new EglCore();
            initGlResources();
            cameraSurfaceTexture = new SurfaceTexture(oesTexId);
            cameraSurfaceTexture.setDefaultBufferSize(cameraBufW, cameraBufH);
            cameraSurfaceTexture.setOnFrameAvailableListener(st -> onCameraFrameAvailable(), glHandler);
            cameraSurface = new Surface(cameraSurfaceTexture);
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
                previewW = Math.max(1, width);
                previewH = Math.max(1, height);
                previewEglSurface = eglCore.createWindowSurface(surface);
                if (hasFrame && previewEglSurface != null) {
                    renderAllOutputs(System.nanoTime());
                }
            }
        });
    }

    public void updateCameraGeometry(int bufWidth, int bufHeight, boolean isFront) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            cameraBufW = Math.max(1, bufWidth);
            cameraBufH = Math.max(1, bufHeight);
            frontMirrored = isFront;
            if (cameraSurfaceTexture != null) {
                cameraSurfaceTexture.setDefaultBufferSize(cameraBufW, cameraBufH);
            }
        });
    }

    public void attachEncoderSurface(Surface encoderSurface, int width, int height, int fps, long recordEpochNs, Runnable onFrameDrained) {
        attachEncoderSurface(encoderSurface, width, height, fps, recordEpochNs, 1, 1.0f, onFrameDrained);
    }

    public void attachEncoderSurface(Surface encoderSurface, int width, int height, int fps, long recordEpochNs,
                                     int timeLapseEveryN, float slowMoScale, Runnable onFrameDrained) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            detachEncoderInternal();
            if (encoderSurface != null && encoderSurface.isValid() && eglCore != null) {
                encoderW = width;
                encoderH = height;
                targetEncoderFps = Math.max(24, fps);
                timeLapseStride = Math.max(1, timeLapseEveryN);
                slowMoTimeScale = Math.max(1.0f, slowMoScale);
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
        onEncoderFrameRendered = null;
    }

    public void setLiveGlobalZoom(float globalZoom) {
        this.liveGlobalZoom = Math.max(0.5f, globalZoom);
    }

    public void setAppliedIspGlobalZoom(float appliedGlobalZoom) {
        this.appliedIspGlobalZoom = Math.max(0.5f, appliedGlobalZoom);
    }

    public void setLiquidGlassTint(float level) {
        this.liquidGlassTint = Math.max(0f, Math.min(1f, level));
    }

    public void setGlassShapes(GlassShape[] shapes) {
        this.glassShapes = (shapes != null) ? shapes : new GlassShape[0];
    }

    public void beginLensTransition(float currentGlobalZoom) {
        if (glHandler == null) return;
        glHandler.post(() -> {
            if (hasFrame) {
                captureLiveFrameToFbo(fboFrozenId, FROZEN_W, FROZEN_H, identityMatrix);
            }
            frozenBaseGlobalZoom = Math.max(0.5f, currentGlobalZoom);
            liveGlobalZoom = frozenBaseGlobalZoom;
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

    public void setCinematicBokeh(boolean enabled, float fStop) {
        this.cinematicBokehEnabled = enabled;
        this.cinematicFStop = Math.max(1.4f, Math.min(8.0f, fStop));
    }

    public void setCinematicSubject(float screenNormX, float screenNormY, float normW, float normH, boolean isPortraitFace) {
        this.targetCineX = Math.max(0.05f, Math.min(0.95f, screenNormX));
        this.targetCineY = Math.max(0.05f, Math.min(0.95f, 1.0f - screenNormY));
        this.targetCineRx = Math.max(0.14f, Math.min(0.45f, normW * 0.65f));
        this.targetCineRy = Math.max(0.14f, Math.min(0.42f, normH * 0.68f));
        this.targetIsFace = isPortraitFace;
    }

    public void release() {
        if (glHandler == null) return;
        final Object lock = new Object();
        glHandler.post(() -> {
            bridgeTickerRunning = false;
            detachEncoderInternal();
            if (previewEglSurface != null && eglCore != null) {
                eglCore.destroySurface(previewEglSurface);
                previewEglSurface = null;
            }
            if (cameraSurface != null) {
                cameraSurface.release();
                cameraSurface = null;
            }
            if (cameraSurfaceTexture != null) {
                cameraSurfaceTexture.release();
                cameraSurfaceTexture = null;
            }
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
    }

    private void onCameraFrameAvailable() {
        if (cameraSurfaceTexture == null || eglCore == null) return;
        eglCore.makeDummyCurrent();
        try {
            cameraSurfaceTexture.updateTexImage();
            cameraSurfaceTexture.getTransformMatrix(stMatrix);
            hasFrame = true;
        } catch (Exception e) {
            Log.w(TAG, "updateTexImage failed", e);
            return;
        }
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
        renderAllOutputs(System.nanoTime());
    }

    private float computeFrozenMix() {
        if (waitingForNewLensFrame) {
            return 1.0f;
        } else if (crossfading) {
            long elapsed = SystemClock.uptimeMillis() - crossfadeStartMs;
            if (elapsed >= CROSSFADE_DURATION_MS) {
                crossfading = false;
                return 0f;
            }
            float p = Math.max(0f, Math.min(1f, elapsed / (float) CROSSFADE_DURATION_MS));
            // Smooth cubic S-curve optical crossfade (zero harsh snap)
            float smooth = p * p * (3f - 2f * p);
            return 1f - smooth;
        }
        return 0f;
    }

    private void renderAllOutputs(long nowNs) {
        if (!hasFrame || eglCore == null) return;

        float frozenMix = computeFrozenMix();
        GlassShape[] activeGlass = glassShapes;
        boolean needGlass = (previewEglSurface != null && activeGlass != null && activeGlass.length > 0);

        if (cinematicBokehEnabled) {
            curCineX += (targetCineX - curCineX) * 0.16f;
            curCineY += (targetCineY - curCineY) * 0.16f;
            curCineRx += (targetCineRx - curCineRx) * 0.14f;
            curCineRy += (targetCineRy - curCineRy) * 0.14f;
        }

        // Shared 2-Pass Separable Smooth Blur (zero ghosting!) for BOTH Cinematic Bokeh & Liquid Glass UI!
        if ((cinematicBokehEnabled && frozenMix < 0.5f) || needGlass) {
            // 1. Capture display-aligned live frame into sharpTexId (360x640)
            //    When Cinematic Bokeh is ON, capture with identityMatrix so vTexFrozen aligns for both preview & encoder!
            buildSingleMatrix(liveMatrix, previewW, previewH, frontMirrored, computeLiveMicroZoomScale());
            captureLiveFrameToFbo(fboSharpId, BLUR_W, BLUR_H, cinematicBokehEnabled ? identityMatrix : liveMatrix);

            // Blur radius: wide creamy DSLR blur for Cinematic f/1.4-f/8.0, or crisp frosted glass blur for UI
            float stepScale;
            float hlBoost;
            if (cinematicBokehEnabled) {
                float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - cinematicFStop) / 7.1f));
                stepScale = 1.15f + fFactor * 2.15f; // smooth 2-pass ~13px effective optical radius on 360x640!
                hlBoost = 0.45f;
            } else {
                // iOS 27 diffuses busy backgrounds more uniformly (slightly softer frost)
                stepScale = 1.85f;
                hlBoost = 0.0f;
            }

            // Pass H: sharpTexId -> blurTexAId
            runSeparableBlurPass(sharpTexId, fboBlurAId, stepScale / BLUR_W, 0f, hlBoost);
            // Pass V: blurTexAId -> blurTexBId
            runSeparableBlurPass(blurTexAId, fboBlurBId, 0f, stepScale / BLUR_H, hlBoost);
        }

        // 1. Render Preview (60fps, optional focus peaking, + live iOS 27 Liquid Glass UI pass!)
        if (previewEglSurface != null) {
            eglCore.makeCurrent(previewEglSurface);
            GLES20.glViewport(0, 0, previewW, previewH);
            buildMatrices(previewW, previewH, frontMirrored);
            drawMainPass(frozenMix, focusPeakingActive, previewW, previewH, true);

            if (needGlass) {
                // If Cinematic mode captured identity-aligned sharpTex, also prepare preview-aligned backdrop for glass
                if (cinematicBokehEnabled) {
                    captureLiveFrameToFbo(fboSharpId, BLUR_W, BLUR_H, liveMatrix);
                    runSeparableBlurPass(sharpTexId, fboBlurAId, 1.85f / BLUR_W, 0f, 0f);
                    runSeparableBlurPass(blurTexAId, fboBlurBId, 0f, 1.85f / BLUR_H, 0f);
                    eglCore.makeCurrent(previewEglSurface);
                    GLES20.glViewport(0, 0, previewW, previewH);
                }
                drawLiquidGlassPass(activeGlass);
            }
            eglCore.swapBuffers(previewEglSurface);
        }

        // 2. Render Encoder Surface (continuous 1-file MP4, unmirrored, NO focus peaking, NO UI glass!)
        if (encoderEglSurface != null) {
            long minIntervalNs = (long) (0.72 * (1_000_000_000L / Math.max(24, targetEncoderFps)));
            if (lastEncoderWallNs == 0L || (nowNs - lastEncoderWallNs) >= minIntervalNs) {
                lastEncoderWallNs = nowNs;

                // Time-Lapse decimation: only encode 1 of every timeLapseStride frames
                if (timeLapseStride > 1) {
                    int idx = timeLapseFrameCounter++;
                    if ((idx % timeLapseStride) != 0) {
                        return;
                    }
                }

                long ptsNs;
                if (timeLapseStride > 1) {
                    // Clean constant 30fps playback timeline for Time-Lapse
                    long frameDurNs = 1_000_000_000L / Math.max(24, targetEncoderFps);
                    ptsNs = encodedFrameCount * frameDurNs;
                } else if (slowMoTimeScale > 1.05f) {
                    // Stretch presentation timestamps cleanly for buttery slow-motion playback
                    long relNs = Math.max(0L, nowNs - recordingStartNs);
                    long scaledNs = (long) (relNs * slowMoTimeScale);
                    ptsNs = (lastEncoderPtsNs < 0L) ? scaledNs : Math.max(lastEncoderPtsNs + 1_000_000L, scaledNs);
                } else {
                    long relNs = Math.max(0L, nowNs - recordingStartNs);
                    ptsNs = (lastEncoderPtsNs < 0L) ? relNs : Math.max(lastEncoderPtsNs + 1_000_000L, relNs);
                }
                lastEncoderPtsNs = ptsNs;
                encodedFrameCount++;

                // Ensure blurTexB has identity-aligned bokeh if cinematic mode overwrote it for preview glass
                if (cinematicBokehEnabled && needGlass && frozenMix < 0.5f) {
                    captureLiveFrameToFbo(fboSharpId, BLUR_W, BLUR_H, identityMatrix);
                    float fFactor = Math.max(0.25f, Math.min(1.0f, (8.5f - cinematicFStop) / 7.1f));
                    float s = 1.15f + fFactor * 2.15f;
                    runSeparableBlurPass(sharpTexId, fboBlurAId, s / BLUR_W, 0f, 0.45f);
                    runSeparableBlurPass(blurTexAId, fboBlurBId, 0f, s / BLUR_H, 0.45f);
                }

                eglCore.makeCurrent(encoderEglSurface);
                GLES20.glViewport(0, 0, encoderW, encoderH);
                buildMatrices(encoderW, encoderH, false);
                drawMainPass(frozenMix, false, encoderW, encoderH, false);
                eglCore.setPresentationTime(encoderEglSurface, ptsNs);
                eglCore.swapBuffers(encoderEglSurface);
                if (onEncoderFrameRendered != null) {
                    onEncoderFrameRendered.run();
                }
            }
        }
    }

    /**
     * Keep live matrix at 1.0x during normal zoom so Camera2's native CONTROL_ZOOM_RATIO
     * never fights GPU scaling across the 2-3 frame ISP pipeline latency (eliminates zoom twitching).
     */
    private float computeLiveMicroZoomScale() {
        return 1.0f;
    }

    private void buildMatrices(int outW, int outH, boolean mirrorX) {
        buildSingleMatrix(liveMatrix, outW, outH, mirrorX, computeLiveMicroZoomScale());
        float frozenScale = 1.0f;
        if ((waitingForNewLensFrame || crossfading) && frozenBaseGlobalZoom > 0.4f) {
            // Bidirectional scaling: smoothly zooms BOTH in (0.6x -> 1x) AND out (1x -> 0.6x)!
            frozenScale = Math.max(0.62f, Math.min(3.5f, liveGlobalZoom / frozenBaseGlobalZoom));
        }
        buildSingleMatrix(frozenMatrix, outW, outH, mirrorX, frozenScale);
    }

    private void buildSingleMatrix(float[] outMat, int outW, int outH, boolean mirrorX, float extraScale) {
        Matrix.setIdentityM(outMat, 0);

        float camW = (outH > outW) ? Math.min(cameraBufW, cameraBufH) : Math.max(cameraBufW, cameraBufH);
        float camH = (outH > outW) ? Math.max(cameraBufW, cameraBufH) : Math.min(cameraBufW, cameraBufH);
        float camAspect = camW / Math.max(1f, camH);
        float outAspect = outW / (float) Math.max(1, outH);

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

        Matrix.translateM(outMat, 0, gyroStabilizer.getShiftX(), gyroStabilizer.getShiftY(), 0f);
        float rollDeg = (float) Math.toDegrees(gyroStabilizer.getRollRad());
        if (Math.abs(rollDeg) > 0.01f) {
            Matrix.rotateM(outMat, 0, rollDeg, 0f, 0f, 1f);
        }
        Matrix.scaleM(outMat, 0, sx, sy, 1f);
    }

    private void captureLiveFrameToFbo(int targetFbo, int w, int h, float[] userMat) {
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

        GLES20.glUniformMatrix4fv(uTexM, 1, false, stMatrix, 0);
        GLES20.glUniformMatrix4fv(uLiveM, 1, false, userMat, 0);
        if (uFrzM >= 0) GLES20.glUniformMatrix4fv(uFrzM, 1, false, identityMatrix, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glUniform1i(uLive, 0);

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void runSeparableBlurPass(int srcTexId, int dstFboId, float stepX, float stepY, float highlightBoost) {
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

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTexId);
        GLES20.glUniform1i(uSrc, 0);

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    private void drawMainPass(float frozenMix, boolean peaking, int w, int h, boolean isPreview) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glUseProgram(mainProgram);

        int aPos = GLES20.glGetAttribLocation(mainProgram, "aPos");
        int aTex = GLES20.glGetAttribLocation(mainProgram, "aTex");
        int uTexM = GLES20.glGetUniformLocation(mainProgram, "uTexMatrix");
        int uLiveM = GLES20.glGetUniformLocation(mainProgram, "uLiveMatrix");
        int uFrzM = GLES20.glGetUniformLocation(mainProgram, "uFrozenMatrix");
        int uLive = GLES20.glGetUniformLocation(mainProgram, "uLiveTex");
        int uFrozen = GLES20.glGetUniformLocation(mainProgram, "uFrozenTex");
        int uBokeh = GLES20.glGetUniformLocation(mainProgram, "uBokehTex");
        int uMix = GLES20.glGetUniformLocation(mainProgram, "uFrozenMix");
        int uPeak = GLES20.glGetUniformLocation(mainProgram, "uPeaking");
        int uBokehStr = GLES20.glGetUniformLocation(mainProgram, "uBokehStrength");
        int uIsFace = GLES20.glGetUniformLocation(mainProgram, "uIsPortraitFace");
        int uSubj = GLES20.glGetUniformLocation(mainProgram, "uSubjectRect");
        int uLeica = GLES20.glGetUniformLocation(mainProgram, "uLeicaFilter");
        int uStep = GLES20.glGetUniformLocation(mainProgram, "uTexelStep");

        GLES20.glUniformMatrix4fv(uTexM, 1, false, stMatrix, 0);
        GLES20.glUniformMatrix4fv(uLiveM, 1, false, liveMatrix, 0);
        GLES20.glUniformMatrix4fv(uFrzM, 1, false, frozenMatrix, 0);
        GLES20.glUniform1f(uMix, frozenMix);
        GLES20.glUniform1f(uPeak, peaking ? 1.0f : 0.0f);

        float bokehStrength = 0f;
        if (cinematicBokehEnabled) {
            bokehStrength = Math.max(0.28f, Math.min(1.0f, (8.8f - cinematicFStop) / 7.4f));
        }
        GLES20.glUniform1f(uBokehStr, bokehStrength);
        GLES20.glUniform1f(uIsFace, targetIsFace ? 1.0f : 0.0f);
        float subjX = (frontMirrored && !isPreview) ? (1.0f - curCineX) : curCineX;
        GLES20.glUniform4f(uSubj, subjX, curCineY, curCineRx, curCineRy);
        GLES20.glUniform1f(uLeica, (float) leicaFilterMode);
        GLES20.glUniform2f(uStep, 1.5f / Math.max(1, w), 1.5f / Math.max(1, h));

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glUniform1i(uLive, 0);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, frozenTexId);
        GLES20.glUniform1i(uFrozen, 1);

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, blurTexBId);
        GLES20.glUniform1i(uBokeh, 2);

        bindQuad(aPos, aTex);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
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

        int[] tex = new int[4];
        GLES20.glGenTextures(4, tex, 0);
        oesTexId = tex[0];
        frozenTexId = tex[1];
        sharpTexId = tex[2];
        blurTexAId = tex[3];

        int[] texB = new int[1];
        GLES20.glGenTextures(1, texB, 0);
        blurTexBId = texB[0];

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        int[] fbos = new int[4];
        GLES20.glGenFramebuffers(4, fbos, 0);
        fboFrozenId = fbos[0];
        fboSharpId = fbos[1];
        fboBlurAId = fbos[2];
        fboBlurBId = fbos[3];

        setupFboTexture(fboFrozenId, frozenTexId, FROZEN_W, FROZEN_H);
        setupFboTexture(fboSharpId, sharpTexId, BLUR_W, BLUR_H);
        setupFboTexture(fboBlurAId, blurTexAId, BLUR_W, BLUR_H);
        setupFboTexture(fboBlurBId, blurTexBId, BLUR_W, BLUR_H);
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

    private static int createProgram(String vSrc, String fSrc) {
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
