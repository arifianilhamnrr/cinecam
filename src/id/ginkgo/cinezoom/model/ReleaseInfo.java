package id.ginkgo.cinezoom.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Pure-Java model and parser for GitHub Releases latest-version metadata and SHA-256 checksums.
 */
public final class ReleaseInfo {
    public final String tagName;
    public final String version;
    public final String title;
    public final String notes;
    public final String apkName;
    public final String apkUrl;
    public final long apkBytes;
    public final String sha256Url;

    public ReleaseInfo(String tagName, String version, String title, String notes,
                       String apkName, String apkUrl, long apkBytes, String sha256Url) {
        this.tagName = tagName;
        this.version = version;
        this.title = title;
        this.notes = notes;
        this.apkName = apkName;
        this.apkUrl = apkUrl;
        this.apkBytes = apkBytes;
        this.sha256Url = sha256Url;
    }

    public boolean isNewerThan(String currentVersion) {
        return compareVersions(version, currentVersion) > 0;
    }

    public static ReleaseInfo parseGitHubReleaseJson(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        String tag = root.optString("tag_name", "").trim();
        String ver = stripLeadingV(tag);
        String title = root.optString("name", tag).trim();
        String body = root.optString("body", "").trim();

        String apkName = null;
        String apkUrl = null;
        long apkBytes = 0L;
        String shaUrl = null;

        JSONArray assets = root.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                String url = a.optString("browser_download_url", "");
                if (url.isEmpty()) continue;
                String lower = name.toLowerCase(Locale.US);
                if (lower.endsWith(".apk") && apkUrl == null) {
                    apkName = name;
                    apkUrl = url;
                    apkBytes = a.optLong("size", 0L);
                } else if (lower.contains("sha256") && shaUrl == null) {
                    shaUrl = url;
                }
            }
        }
        return new ReleaseInfo(tag, ver, title, body, apkName, apkUrl, apkBytes, shaUrl);
    }

    public static String parseExpectedSha256(String sumsText, String apkName) {
        if (sumsText == null || sumsText.isEmpty()) return null;
        String fallback = null;
        for (String line : sumsText.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("\\s+", 2);
            if (parts.length < 1) continue;
            String hash = parts[0].trim().toLowerCase(Locale.US);
            if (!hash.matches("[0-9a-f]{64}")) continue;
            if (parts.length == 2 && apkName != null && parts[1].trim().endsWith(apkName)) {
                return hash;
            }
            if (fallback == null) fallback = hash;
        }
        return fallback;
    }

    /** Compares dotted numeric semantic versions like "0.17.2" vs "0.18.0". */
    public static int compareVersions(String a, String b) {
        int[] pa = parseParts(stripLeadingV(a));
        int[] pb = parseParts(stripLeadingV(b));
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? pa[i] : 0;
            int vb = i < pb.length ? pb[i] : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    public static String stripLeadingV(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        return s;
    }

    private static int[] parseParts(String v) {
        if (v == null || v.isEmpty()) return new int[0];
        String[] raw = v.split("\\.");
        int[] out = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            String digits = raw[i].replaceAll("[^0-9]", "");
            try {
                out[i] = digits.isEmpty() ? 0 : Integer.parseInt(digits);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }
}
