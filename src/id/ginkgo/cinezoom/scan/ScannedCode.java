package id.ginkgo.cinezoom.scan;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.Result;
import com.google.zxing.client.result.AddressBookParsedResult;
import com.google.zxing.client.result.CalendarParsedResult;
import com.google.zxing.client.result.EmailAddressParsedResult;
import com.google.zxing.client.result.GeoParsedResult;
import com.google.zxing.client.result.ISBNParsedResult;
import com.google.zxing.client.result.ParsedResult;
import com.google.zxing.client.result.ProductParsedResult;
import com.google.zxing.client.result.ResultParser;
import com.google.zxing.client.result.SMSParsedResult;
import com.google.zxing.client.result.TelParsedResult;
import com.google.zxing.client.result.URIParsedResult;
import com.google.zxing.client.result.WifiParsedResult;

import java.net.IDN;
import java.util.Locale;

/** What a scanned code means and what the button says that acts on it. */
public final class ScannedCode {
    public enum Kind { LINK, WIFI, CONTACT, PHONE, SMS, EMAIL, PLACE, EVENT, PRODUCT, PAYMENT, TEXT }

    private static final int MAX_LABEL = 34;

    public final Kind kind;
    /** Exactly what the code contains. */
    public final String text;
    /** What tapping will do, for example "Buka tokopedia.com". */
    public final String label;
    /** The address to open; only set for {@link Kind#LINK}. */
    public final String url;
    /** Details by type, as ZXing understands them. */
    public final ParsedResult parsed;

    private ScannedCode(Kind kind, String text, String label, String url, ParsedResult parsed) {
        this.kind = kind;
        this.text = text;
        this.label = label;
        this.url = url;
        this.parsed = parsed;
    }

    public static ScannedCode of(String text, BarcodeFormat format) {
        ParsedResult parsed = ResultParser.parseResult(new Result(text, null, null, format));
        if (text.startsWith("000201")) {
            String merchant = paymentField(text, "59");
            if (merchant != null) {
                String name = text.contains("ID.CO.QRIS") ? "QRIS" : "Pembayaran";
                return new ScannedCode(Kind.PAYMENT, text, name + " · " + head(merchant), null, parsed);
            }
        }
        // ZXing takes unusual web addresses for text, so look for those first
        boolean web = host(text.trim()) != null && !text.trim().matches("(?s).*\\s.*");
        if (web || parsed instanceof URIParsedResult) {
            String url = web ? text.trim() : ((URIParsedResult) parsed).getURI();
            String host = host(url);
            // Only web pages: other schemes could start any app with any data
            if (host != null) return new ScannedCode(Kind.LINK, text, "Buka " + tail(host), url, parsed);
        } else if (parsed instanceof WifiParsedResult) {
            String ssid = ((WifiParsedResult) parsed).getSsid();
            return new ScannedCode(Kind.WIFI, text, "Sambung WiFi " + head(ssid), null, parsed);
        } else if (parsed instanceof AddressBookParsedResult) {
            String[] names = ((AddressBookParsedResult) parsed).getNames();
            return new ScannedCode(Kind.CONTACT, text,
                    "Simpan kontak" + (names != null && names.length > 0 ? " " + head(names[0]) : ""), null, parsed);
        } else if (parsed instanceof TelParsedResult) {
            return new ScannedCode(Kind.PHONE, text, "Telepon " + head(((TelParsedResult) parsed).getNumber()),
                    null, parsed);
        } else if (parsed instanceof SMSParsedResult) {
            String[] to = ((SMSParsedResult) parsed).getNumbers();
            return new ScannedCode(Kind.SMS, text,
                    "Kirim SMS" + (to != null && to.length > 0 ? " ke " + head(to[0]) : ""), null, parsed);
        } else if (parsed instanceof EmailAddressParsedResult) {
            String[] to = ((EmailAddressParsedResult) parsed).getTos();
            return new ScannedCode(Kind.EMAIL, text,
                    "Email" + (to != null && to.length > 0 ? " " + head(to[0]) : ""), null, parsed);
        } else if (parsed instanceof GeoParsedResult) {
            return new ScannedCode(Kind.PLACE, text, "Buka lokasi di peta", null, parsed);
        } else if (parsed instanceof CalendarParsedResult) {
            String title = ((CalendarParsedResult) parsed).getSummary();
            return new ScannedCode(Kind.EVENT, text, "Tambah acara" + (title != null ? " " + head(title) : ""),
                    null, parsed);
        } else if (parsed instanceof ISBNParsedResult) {
            return new ScannedCode(Kind.PRODUCT, text, "Cari buku " + text, null, parsed);
        } else if (parsed instanceof ProductParsedResult) {
            return new ScannedCode(Kind.PRODUCT, text, "Cari produk " + text, null, parsed);
        }
        return new ScannedCode(Kind.TEXT, text, "Lihat teks: " + head(text), null, parsed);
    }

    /**
     * The site a web address really leads to, or null when it is not one. Lookalike letters
     * from other alphabets come out as "xn--...", and a fake name before an @ is dropped.
     */
    static String host(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        int start = lower.startsWith("https://") ? 8 : lower.startsWith("http://") ? 7 : -1;
        if (start < 0) return null;
        int end = start;
        while (end < lower.length() && "/\\?#".indexOf(lower.charAt(end)) < 0) end++;
        String host = lower.substring(start, end);
        host = host.substring(host.lastIndexOf('@') + 1);
        if (!host.startsWith("[")) host = host.replaceFirst(":\\d*$", "");
        try {
            host = IDN.toASCII(host);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (host.startsWith("www.")) host = host.substring(4);
        return host.isEmpty() ? null : host;
    }

    /** A top level field of an EMV payment code: two digit tag, two digit length, value. */
    public static String paymentField(String text, String tag) {
        int at = 0;
        while (at + 4 <= text.length()) {
            int length;
            try {
                length = Integer.parseInt(text.substring(at + 2, at + 4));
            } catch (NumberFormatException e) {
                return null;
            }
            int end = at + 4 + length;
            if (length < 0 || end > text.length()) return null;
            if (text.startsWith(tag, at)) return text.substring(at + 4, end).trim();
            at = end;
        }
        return null;
    }

    private static String head(String s) {
        String line = s.trim().replaceAll("\\s+", " ");
        return line.length() <= MAX_LABEL ? line : line.substring(0, MAX_LABEL - 1) + "…";
    }

    /** Keeps the end, which is what decides whom a web address belongs to. */
    private static String tail(String s) {
        return s.length() <= MAX_LABEL ? s : "…" + s.substring(s.length() - MAX_LABEL + 1);
    }
}
