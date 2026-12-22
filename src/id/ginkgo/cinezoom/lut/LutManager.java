package id.ginkgo.cinezoom.lut;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full 3D Cinema LUT Engine (.cube parser + Built-in Cinema Presets + Custom Import + Dual LUT Stacking):
 * - Parses standard Adobe/DaVinci/Sony .cube files (both 3D LUT of any size 17/25/32/33/64/65 and 1D LUT).
 * - Resamples cleanly to a 32x32x32 3D grid (packed into a 1024x32 RGBA GL_TEXTURE_2D strip).
 * - Composes Dual LUT Stacking (LUT 1 @ intensity1 -> LUT 2 @ intensity2) into a single exact 32^3 atlas
 *   so live 60fps OpenGL preview, 4K/1080p MP4 video recording, AND JPEG photos share identical zero-overhead color!
 */
public class LutManager {
    private static final String TAG = "CineZoom.LutMgr";

    public static final int LUT_DIM = 32;
    public static final int ATLAS_W = LUT_DIM * LUT_DIM; // 1024
    public static final int ATLAS_H = LUT_DIM;           // 32
    public static final int ATLAS_BYTES = ATLAS_W * ATLAS_H * 4;

    public static final String ID_OFF = "off";
    public static final String ID_KODAK_2383 = "builtin:kodak2383";
    public static final String ID_TEAL_ORANGE = "builtin:teal_orange";
    public static final String ID_FUJI_ETERNA = "builtin:fuji_eterna";
    public static final String ID_CINELOG_WARM = "builtin:cinelog_warm";
    public static final String ID_NOIR_35MM = "builtin:noir_35mm";

    public static class LutEntry {
        public final String id;
        public final String name;
        public final boolean isCustom;
        public final String fileName;
        public final int badgeColor;

        public LutEntry(String id, String name, boolean isCustom, String fileName, int badgeColor) {
            this.id = id;
            this.name = name;
            this.isCustom = isCustom;
            this.fileName = fileName;
            this.badgeColor = badgeColor;
        }
    }

    private final Context context;
    private final File lutDir;
    private final Map<String, float[]> tableCache = new HashMap<>();

    public LutManager(Context context) {
        this.context = context.getApplicationContext();
        this.lutDir = new File(this.context.getFilesDir(), "luts");
        if (!lutDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            lutDir.mkdirs();
        }
    }

    /** Returns full catalog: OFF + Built-in Cinema LUTs + all user-imported custom .cube LUTs */
    public List<LutEntry> getAllLuts() {
        List<LutEntry> list = new ArrayList<>();
        list.add(new LutEntry(ID_OFF, "OFF", false, null, 0xFF888890));
        list.add(new LutEntry(ID_KODAK_2383, "Kodak 2383", false, null, 0xFFE8A44A));
        list.add(new LutEntry(ID_TEAL_ORANGE, "Teal & Orange", false, null, 0xFF2EA8B8));
        list.add(new LutEntry(ID_FUJI_ETERNA, "Fuji Eterna", false, null, 0xFF6BA87D));
        list.add(new LutEntry(ID_CINELOG_WARM, "CineLog Warm", false, null, 0xFFD9845B));
        list.add(new LutEntry(ID_NOIR_35MM, "Noir 35mm", false, null, 0xFFB8B8C0));

        File[] files = lutDir.listFiles();
        if (files != null && files.length > 0) {
            Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
            for (File f : files) {
                if (!f.isFile()) continue;
                String fn = f.getName();
                if (!fn.toLowerCase(Locale.US).endsWith(".cube")) continue;
                String display = stripExtension(fn).replace('_', ' ');
                if (display.length() > 18) display = display.substring(0, 18);
                list.add(new LutEntry("custom:" + fn, display, true, fn, 0xFFFFD60A));
            }
        }
        return list;
    }

    public LutEntry findById(String id) {
        if (id == null || id.isEmpty()) return getAllLuts().get(0);
        for (LutEntry e : getAllLuts()) {
            if (e.id.equals(id)) return e;
        }
        return getAllLuts().get(0);
    }

    /**
     * Imports a user-selected .cube LUT file from SAF Uri, validates its 3D/1D table,
     * persists it inside app storage, and caches its 32x32x32 table.
     */
    public LutEntry importCubeFromUri(Uri uri) throws Exception {
        if (uri == null) throw new IllegalArgumentException("URI file kosong");

        String rawName = queryDisplayName(uri);
        if (rawName == null || rawName.trim().isEmpty()) {
            rawName = "Custom_LUT_" + (System.currentTimeMillis() % 100000) + ".cube";
        }
        String base = stripExtension(rawName).replaceAll("[^a-zA-Z0-9 _.-]", "").trim();
        if (base.isEmpty()) base = "LUT_" + (System.currentTimeMillis() % 100000);
        if (base.length() > 36) base = base.substring(0, 36).trim();
        String safeFileName = base.replace(' ', '_') + ".cube";

        // Copy raw bytes into temp file first, validate parse, then move into luts/
        File tmpFile = new File(context.getCacheDir(), "import_tmp_" + System.nanoTime() + ".cube");
        try {
            try (InputStream is = context.getContentResolver().openInputStream(uri);
                 FileOutputStream fos = new FileOutputStream(tmpFile)) {
                if (is == null) throw new IllegalStateException("Tidak bisa membaca file LUT");
                byte[] buf = new byte[16384];
                int n;
                long total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > 24L * 1024L * 1024L) {
                        throw new IllegalArgumentException("File LUT terlalu besar (>24MB)");
                    }
                    fos.write(buf, 0, n);
                }
            }

            // Parse and validate .cube format before saving permanently
            float[] parsed = parseCubeFileTo32(tmpFile);
            if (parsed == null) {
                throw new IllegalArgumentException("Format .cube tidak valid (pastikan file 3D/1D .cube)");
            }

            if (!lutDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                lutDir.mkdirs();
            }
            File dest = new File(lutDir, safeFileName);
            int suffix = 2;
            while (dest.exists()) {
                safeFileName = base.replace(' ', '_') + "_" + suffix + ".cube";
                dest = new File(lutDir, safeFileName);
                suffix++;
            }
            copyFile(tmpFile, dest);

            String id = "custom:" + safeFileName;
            synchronized (tableCache) {
                tableCache.put(id, parsed);
            }
            String display = stripExtension(safeFileName).replace('_', ' ');
            if (display.length() > 18) display = display.substring(0, 18);
            return new LutEntry(id, display, true, safeFileName, 0xFFFFD60A);
        } finally {
            if (tmpFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
            }
        }
    }

    public boolean deleteCustomLut(String id) {
        if (id == null || !id.startsWith("custom:")) return false;
        String fn = id.substring("custom:".length());
        File f = new File(lutDir, fn);
        synchronized (tableCache) {
            tableCache.remove(id);
        }
        return f.exists() && f.delete();
    }

    /**
     * Composes Dual LUT Stacking (LUT 1 @ alpha1 followed by LUT 2 @ alpha2) into a single
     * 1024x32 RGBA texture strip ready for OpenGL ES 2.0 and PhotoPostProcessor!
     * Returns null when both slots are OFF or 0% intensity.
     */
    public byte[] composeStackRgba(String lut1Id, float intensity1, String lut2Id, float intensity2) {
        float a1 = clamp01(intensity1);
        float a2 = clamp01(intensity2);
        float[] t1 = (a1 > 0.005f && lut1Id != null && !ID_OFF.equals(lut1Id)) ? getOrLoadTable32(lut1Id) : null;
        float[] t2 = (a2 > 0.005f && lut2Id != null && !ID_OFF.equals(lut2Id)) ? getOrLoadTable32(lut2Id) : null;
        if (t1 == null && t2 == null) {
            return null;
        }

        byte[] rgba = new byte[ATLAS_BYTES];
        float[] tmp = new float[3];
        final float inv = 1.0f / (LUT_DIM - 1);

        // Pack into 1024x32 strip: x = b*32 + r, y = g (OpenGL row 0 = g=0, row 31 = g=31)
        for (int b = 0; b < LUT_DIM; b++) {
            float bf = b * inv;
            for (int g = 0; g < LUT_DIM; g++) {
                float gf = g * inv;
                int rowOff = g * ATLAS_W;
                for (int r = 0; r < LUT_DIM; r++) {
                    float rf = r * inv;
                    float cr = rf, cg = gf, cb = bf;

                    if (t1 != null) {
                        int idx = (b * LUT_DIM * LUT_DIM + g * LUT_DIM + r) * 3;
                        cr = cr + (t1[idx] - cr) * a1;
                        cg = cg + (t1[idx + 1] - cg) * a1;
                        cb = cb + (t1[idx + 2] - cb) * a1;
                    }
                    if (t2 != null) {
                        // True cascaded LUT + LUT: sample LUT 2 using output of LUT 1 via trilinear interpolation!
                        sampleTrilinear32(t2, cr, cg, cb, tmp);
                        cr = cr + (tmp[0] - cr) * a2;
                        cg = cg + (tmp[1] - cg) * a2;
                        cb = cb + (tmp[2] - cb) * a2;
                    }

                    int px = rowOff + (b * LUT_DIM + r);
                    int off = px * 4;
                    rgba[off]     = (byte) Math.max(0, Math.min(255, Math.round(cr * 255f)));
                    rgba[off + 1] = (byte) Math.max(0, Math.min(255, Math.round(cg * 255f)));
                    rgba[off + 2] = (byte) Math.max(0, Math.min(255, Math.round(cb * 255f)));
                    rgba[off + 3] = (byte) 255;
                }
            }
        }
        return rgba;
    }

    /**
     * Applies a composed 1024x32 RGBA 3D LUT directly to a mutable ARGB_8888 Bitmap using exact
     * trilinear interpolation so captured JPEG photos match live GL preview & MP4 video 1:1.
     */
    public static void applyLutToBitmap(Bitmap bmp, byte[] composedRgba) {
        if (bmp == null || composedRgba == null || composedRgba.length < ATLAS_BYTES) return;
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] row = new int[w];
        final float scale = (LUT_DIM - 1) / 255.0f;

        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int argb = row[x];
                int a = argb & 0xFF000000;
                float rF = ((argb >> 16) & 0xFF) * scale;
                float gF = ((argb >> 8) & 0xFF) * scale;
                float bF = (argb & 0xFF) * scale;

                int r0 = (int) rF;
                int g0 = (int) gF;
                int b0 = (int) bF;
                int r1 = Math.min(LUT_DIM - 1, r0 + 1);
                int g1 = Math.min(LUT_DIM - 1, g0 + 1);
                int b1 = Math.min(LUT_DIM - 1, b0 + 1);
                float fr = rF - r0;
                float fg = gF - g0;
                float fb = bF - b0;

                // 8 cube corners in 1024x32 RGBA strip (offset = (g * 1024 + b * 32 + r) * 4)
                int o000 = ((g0 << 10) + (b0 << 5) + r0) << 2;
                int o100 = ((g0 << 10) + (b0 << 5) + r1) << 2;
                int o010 = ((g1 << 10) + (b0 << 5) + r0) << 2;
                int o110 = ((g1 << 10) + (b0 << 5) + r1) << 2;
                int o001 = ((g0 << 10) + (b1 << 5) + r0) << 2;
                int o101 = ((g0 << 10) + (b1 << 5) + r1) << 2;
                int o011 = ((g1 << 10) + (b1 << 5) + r0) << 2;
                int o111 = ((g1 << 10) + (b1 << 5) + r1) << 2;

                int outR = trilinearByte(composedRgba, o000, o100, o010, o110, o001, o101, o011, o111, 0, fr, fg, fb);
                int outG = trilinearByte(composedRgba, o000, o100, o010, o110, o001, o101, o011, o111, 1, fr, fg, fb);
                int outB = trilinearByte(composedRgba, o000, o100, o010, o110, o001, o101, o011, o111, 2, fr, fg, fb);
                row[x] = a | (outR << 16) | (outG << 8) | outB;
            }
            bmp.setPixels(row, 0, w, 0, y, w, 1);
        }
    }

    private static int trilinearByte(byte[] buf, int o000, int o100, int o010, int o110,
                                     int o001, int o101, int o011, int o111, int ch,
                                     float fr, float fg, float fb) {
        float c000 = buf[o000 + ch] & 0xFF;
        float c100 = buf[o100 + ch] & 0xFF;
        float c010 = buf[o010 + ch] & 0xFF;
        float c110 = buf[o110 + ch] & 0xFF;
        float c001 = buf[o001 + ch] & 0xFF;
        float c101 = buf[o101 + ch] & 0xFF;
        float c011 = buf[o011 + ch] & 0xFF;
        float c111 = buf[o111 + ch] & 0xFF;

        float c00 = c000 + (c100 - c000) * fr;
        float c10 = c010 + (c110 - c010) * fr;
        float c01 = c001 + (c101 - c001) * fr;
        float c11 = c011 + (c111 - c011) * fr;

        float c0 = c00 + (c10 - c00) * fg;
        float c1 = c01 + (c11 - c01) * fg;
        int val = Math.round(c0 + (c1 - c0) * fb);
        return Math.max(0, Math.min(255, val));
    }

    private float[] getOrLoadTable32(String id) {
        if (id == null || ID_OFF.equals(id)) return null;
        synchronized (tableCache) {
            float[] cached = tableCache.get(id);
            if (cached != null) return cached;
        }
        float[] loaded = null;
        if (id.startsWith("builtin:")) {
            loaded = buildBuiltinLut32(id);
        } else if (id.startsWith("custom:")) {
            File f = new File(lutDir, id.substring("custom:".length()));
            if (f.exists()) {
                try {
                    loaded = parseCubeFileTo32(f);
                } catch (Exception e) {
                    Log.w(TAG, "Failed parsing custom LUT " + f.getName(), e);
                }
            }
        }
        if (loaded != null) {
            synchronized (tableCache) {
                tableCache.put(id, loaded);
            }
        }
        return loaded;
    }

    /** Parses any standard .cube file (3D or 1D) and resamples cleanly into a 32x32x32 float RGB table */
    private static float[] parseCubeFileTo32(File file) throws Exception {
        int size3d = -1;
        int size1d = -1;
        float[] domMin = {0f, 0f, 0f};
        float[] domMax = {1f, 1f, 1f};
        float[] raw = null;
        int rawCursor = 0;

        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8), 32768)) {
            String line;
            while ((line = br.readLine()) != null) {
                int commentIdx = line.indexOf('#');
                if (commentIdx >= 0) line = line.substring(0, commentIdx);
                line = line.trim();
                if (line.isEmpty()) continue;

                char first = line.charAt(0);
                if ((first >= '0' && first <= '9') || first == '-' || first == '.' || first == '+') {
                    // Numeric RGB triplet
                    if (raw == null) {
                        int cap = (size3d > 0) ? (size3d * size3d * size3d * 3)
                                : ((size1d > 0) ? (size1d * 3) : (33 * 33 * 33 * 3));
                        raw = new float[cap];
                    }
                    String[] parts = line.split("\\s+");
                    if (parts.length >= 3) {
                        if (rawCursor + 3 > raw.length) {
                            raw = Arrays.copyOf(raw, raw.length * 2);
                        }
                        raw[rawCursor++] = parseFloatSafe(parts[0]);
                        raw[rawCursor++] = parseFloatSafe(parts[1]);
                        raw[rawCursor++] = parseFloatSafe(parts[2]);
                    }
                } else {
                    String upper = line.toUpperCase(Locale.US);
                    if (upper.startsWith("LUT_3D_SIZE")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 2) {
                            size3d = Integer.parseInt(p[1]);
                            if (size3d < 2 || size3d > 129) return null;
                            raw = new float[size3d * size3d * size3d * 3];
                        }
                    } else if (upper.startsWith("LUT_1D_SIZE")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 2) {
                            size1d = Integer.parseInt(p[1]);
                            if (size1d < 2 || size1d > 65536) return null;
                            raw = new float[size1d * 3];
                        }
                    } else if (upper.startsWith("DOMAIN_MIN")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 4) {
                            domMin[0] = parseFloatSafe(p[1]);
                            domMin[1] = parseFloatSafe(p[2]);
                            domMin[2] = parseFloatSafe(p[3]);
                        }
                    } else if (upper.startsWith("DOMAIN_MAX")) {
                        String[] p = line.split("\\s+");
                        if (p.length >= 4) {
                            domMax[0] = parseFloatSafe(p[1]);
                            domMax[1] = parseFloatSafe(p[2]);
                            domMax[2] = parseFloatSafe(p[3]);
                        }
                    }
                }
            }
        }

        if (raw == null || rawCursor < 6) return null;

        // Handle 1D LUT by expanding into 32x32x32 3D LUT
        if (size3d < 0 && size1d > 0) {
            int entries = rawCursor / 3;
            if (entries < 2) return null;
            float[] out32 = new float[LUT_DIM * LUT_DIM * LUT_DIM * 3];
            float inv = 1.0f / (LUT_DIM - 1);
            for (int b = 0; b < LUT_DIM; b++) {
                float bOut = sample1D(raw, entries, 2, normDomain(b * inv, domMin[2], domMax[2]));
                for (int g = 0; g < LUT_DIM; g++) {
                    float gOut = sample1D(raw, entries, 1, normDomain(g * inv, domMin[1], domMax[1]));
                    for (int r = 0; r < LUT_DIM; r++) {
                        float rOut = sample1D(raw, entries, 0, normDomain(r * inv, domMin[0], domMax[0]));
                        int idx = (b * LUT_DIM * LUT_DIM + g * LUT_DIM + r) * 3;
                        out32[idx] = clamp01(rOut);
                        out32[idx + 1] = clamp01(gOut);
                        out32[idx + 2] = clamp01(bOut);
                    }
                }
            }
            return out32;
        }

        // Infer 3D size if header omitted LUT_3D_SIZE
        int count = rawCursor / 3;
        if (size3d < 0) {
            int cubeRoot = (int) Math.round(Math.cbrt(count));
            if (cubeRoot >= 2 && cubeRoot * cubeRoot * cubeRoot == count) {
                size3d = cubeRoot;
            } else {
                return null;
            }
        }
        int expected = size3d * size3d * size3d;
        if (count < expected) return null;

        // If already 32^3 and default domain [0..1], clamp and return directly!
        boolean defaultDom = (Math.abs(domMin[0]) < 1e-4f && Math.abs(domMin[1]) < 1e-4f && Math.abs(domMin[2]) < 1e-4f
                && Math.abs(domMax[0] - 1f) < 1e-4f && Math.abs(domMax[1] - 1f) < 1e-4f && Math.abs(domMax[2] - 1f) < 1e-4f);
        if (size3d == LUT_DIM && defaultDom) {
            float[] out = new float[LUT_DIM * LUT_DIM * LUT_DIM * 3];
            for (int i = 0; i < out.length; i++) out[i] = clamp01(raw[i]);
            return out;
        }

        // Trilinearly resample size3d^3 -> 32^3
        float[] out32 = new float[LUT_DIM * LUT_DIM * LUT_DIM * 3];
        float[] tmp = new float[3];
        float inv = 1.0f / (LUT_DIM - 1);
        for (int b = 0; b < LUT_DIM; b++) {
            float bf = normDomain(b * inv, domMin[2], domMax[2]);
            for (int g = 0; g < LUT_DIM; g++) {
                float gf = normDomain(g * inv, domMin[1], domMax[1]);
                for (int r = 0; r < LUT_DIM; r++) {
                    float rf = normDomain(r * inv, domMin[0], domMax[0]);
                    sampleTrilinearN(raw, size3d, rf, gf, bf, tmp);
                    int idx = (b * LUT_DIM * LUT_DIM + g * LUT_DIM + r) * 3;
                    out32[idx] = clamp01(tmp[0]);
                    out32[idx + 1] = clamp01(tmp[1]);
                    out32[idx + 2] = clamp01(tmp[2]);
                }
            }
        }
        return out32;
    }

    /** Generates clean cinema-grade procedural 32x32x32 LUTs for instant built-in presets */
    private static float[] buildBuiltinLut32(String id) {
        float[] t = new float[LUT_DIM * LUT_DIM * LUT_DIM * 3];
        float inv = 1.0f / (LUT_DIM - 1);
        for (int bi = 0; bi < LUT_DIM; bi++) {
            float b0 = bi * inv;
            for (int gi = 0; gi < LUT_DIM; gi++) {
                float g0 = gi * inv;
                for (int ri = 0; ri < LUT_DIM; ri++) {
                    float r0 = ri * inv;
                    float r = r0, g = g0, b = b0;
                    float l = 0.299f * r + 0.587f * g + 0.114f * b;

                    if (ID_KODAK_2383.equals(id)) {
                        // Kodak 2383 Print Film: rich S-curve, warm creamy highlights, cool cyan-teal shadows
                        r = sCurve(r, 0.42f);
                        g = sCurve(g, 0.40f);
                        b = sCurve(b, 0.38f);
                        float sh = 1.0f - smoothstep(0.0f, 0.46f, l);
                        float hl = smoothstep(0.48f, 1.0f, l);
                        r = clamp01(r - 0.025f * sh + 0.048f * hl);
                        g = clamp01(g + 0.012f * sh + 0.022f * hl);
                        b = clamp01(b + 0.042f * sh - 0.045f * hl);
                        // Gentle filmic saturation + slightly lifted blacks
                        float l2 = 0.299f * r + 0.587f * g + 0.114f * b;
                        r = clamp01(0.022f + (l2 + (r - l2) * 1.12f) * 0.965f);
                        g = clamp01(0.020f + (l2 + (g - l2) * 1.10f) * 0.965f);
                        b = clamp01(0.026f + (l2 + (b - l2) * 1.08f) * 0.960f);
                    } else if (ID_TEAL_ORANGE.equals(id)) {
                        // Blockbuster Teal & Orange split-tone
                        float sh = 1.0f - smoothstep(0.08f, 0.55f, l);
                        float hl = smoothstep(0.42f, 0.95f, l);
                        // Push blues/cyans toward teal and warm skin/highlights toward amber-orange
                        float warmth = Math.max(0f, r - b);
                        r = clamp01(sCurve(r, 0.30f) - 0.055f * sh + 0.075f * hl + 0.05f * warmth);
                        g = clamp01(sCurve(g, 0.28f) + 0.028f * sh + 0.015f * hl);
                        b = clamp01(sCurve(b, 0.28f) + 0.085f * sh - 0.075f * hl - 0.03f * warmth);
                        float l2 = 0.299f * r + 0.587f * g + 0.114f * b;
                        r = clamp01(l2 + (r - l2) * 1.18f);
                        g = clamp01(l2 + (g - l2) * 1.14f);
                        b = clamp01(l2 + (b - l2) * 1.16f);
                    } else if (ID_FUJI_ETERNA.equals(id)) {
                        // Fuji Eterna Cinema: soft highlights, subtle emerald shadows, low-key restrained pastel color
                        float l2 = l;
                        r = l2 + (r - l2) * 0.86f;
                        g = l2 + (g - l2) * 0.90f;
                        b = l2 + (b - l2) * 0.88f;
                        float sh = 1.0f - smoothstep(0.0f, 0.48f, l);
                        float hl = smoothstep(0.58f, 1.0f, l);
                        r = clamp01(0.030f + r * 0.93f - 0.015f * sh + 0.018f * hl);
                        g = clamp01(0.034f + g * 0.94f + 0.018f * sh + 0.012f * hl);
                        b = clamp01(0.032f + b * 0.93f + 0.010f * sh - 0.012f * hl);
                    } else if (ID_CINELOG_WARM.equals(id)) {
                        // Golden hour warm editorial cinema grade
                        r = sCurve(r, 0.32f);
                        g = sCurve(g, 0.30f);
                        b = sCurve(b, 0.28f);
                        r = clamp01(r * 1.08f + 0.020f);
                        g = clamp01(g * 1.02f + 0.010f);
                        b = clamp01(b * 0.88f + 0.012f);
                    } else if (ID_NOIR_35MM.equals(id)) {
                        // Dramatic silver-halide 35mm cinema monochrome (red-filter sky darkening)
                        float mono = clamp01(0.42f * r + 0.48f * g + 0.10f * b);
                        mono = sCurve(mono, 0.72f);
                        mono = clamp01((mono - 0.48f) * 1.22f + 0.47f);
                        r = clamp01(mono * 1.01f);
                        g = mono;
                        b = clamp01(mono * 0.985f + 0.008f);
                    }

                    int idx = (bi * LUT_DIM * LUT_DIM + gi * LUT_DIM + ri) * 3;
                    t[idx] = clamp01(r);
                    t[idx + 1] = clamp01(g);
                    t[idx + 2] = clamp01(b);
                }
            }
        }
        return t;
    }

    private static void sampleTrilinear32(float[] table, float r, float g, float b, float[] out3) {
        sampleTrilinearN(table, LUT_DIM, r, g, b, out3);
    }

    private static void sampleTrilinearN(float[] table, int n, float r, float g, float b, float[] out3) {
        float rf = clamp01(r) * (n - 1);
        float gf = clamp01(g) * (n - 1);
        float bf = clamp01(b) * (n - 1);
        int r0 = (int) rf;
        int g0 = (int) gf;
        int b0 = (int) bf;
        int r1 = Math.min(n - 1, r0 + 1);
        int g1 = Math.min(n - 1, g0 + 1);
        int b1 = Math.min(n - 1, b0 + 1);
        float fr = rf - r0;
        float fg = gf - g0;
        float fb = bf - b0;

        int n2 = n * n;
        int i000 = (b0 * n2 + g0 * n + r0) * 3;
        int i100 = (b0 * n2 + g0 * n + r1) * 3;
        int i010 = (b0 * n2 + g1 * n + r0) * 3;
        int i110 = (b0 * n2 + g1 * n + r1) * 3;
        int i001 = (b1 * n2 + g0 * n + r0) * 3;
        int i101 = (b1 * n2 + g0 * n + r1) * 3;
        int i011 = (b1 * n2 + g1 * n + r0) * 3;
        int i111 = (b1 * n2 + g1 * n + r1) * 3;

        for (int ch = 0; ch < 3; ch++) {
            float c00 = table[i000 + ch] + (table[i100 + ch] - table[i000 + ch]) * fr;
            float c10 = table[i010 + ch] + (table[i110 + ch] - table[i010 + ch]) * fr;
            float c01 = table[i001 + ch] + (table[i101 + ch] - table[i001 + ch]) * fr;
            float c11 = table[i011 + ch] + (table[i111 + ch] - table[i011 + ch]) * fr;
            float c0 = c00 + (c10 - c00) * fg;
            float c1 = c01 + (c11 - c01) * fg;
            out3[ch] = c0 + (c1 - c0) * fb;
        }
    }

    private static float sample1D(float[] raw, int count, int ch, float v) {
        float f = clamp01(v) * (count - 1);
        int i0 = (int) f;
        int i1 = Math.min(count - 1, i0 + 1);
        float frac = f - i0;
        float a = raw[i0 * 3 + ch];
        float b = raw[i1 * 3 + ch];
        return a + (b - a) * frac;
    }

    private static float normDomain(float v, float lo, float hi) {
        float span = hi - lo;
        if (Math.abs(span) < 1e-5f) return clamp01(v);
        return clamp01((v - lo) / span);
    }

    private static float sCurve(float x, float strength) {
        float s = x * x * (3.0f - 2.0f * x);
        return x + (s - x) * strength;
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = clamp01((x - e0) / Math.max(1e-5f, e1 - e0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float parseFloatSafe(String s) {
        try {
            return Float.parseFloat(s);
        } catch (Exception e) {
            return 0f;
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        if (last != null) {
            int slash = last.lastIndexOf('/');
            return (slash >= 0) ? last.substring(slash + 1) : last;
        }
        return null;
    }

    private static String stripExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return (dot > 0) ? name.substring(0, dot) : name;
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = fis.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
        }
    }
}
