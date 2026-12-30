package id.ginkgo.cinezoom.controller;

import android.app.Activity;
import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PersistableBundle;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.google.zxing.client.result.AddressBookParsedResult;
import com.google.zxing.client.result.CalendarParsedResult;
import com.google.zxing.client.result.EmailAddressParsedResult;
import com.google.zxing.client.result.GeoParsedResult;
import com.google.zxing.client.result.SMSParsedResult;
import com.google.zxing.client.result.TelParsedResult;
import com.google.zxing.client.result.WifiParsedResult;

import id.ginkgo.cinezoom.scan.ScannedCode;
import id.ginkgo.cinezoom.view.CameraScreenView;
import id.ginkgo.cinezoom.view.GlassDialog;

/**
 * Hands a scanned code to the app that deals with it. Nothing is sent, saved or paid here: the
 * other app always shows its own screen first.
 */
final class CodeOpener {
    private static final String TAG = "CineZoom.Codes";

    private final Activity activity;
    private final CameraScreenView view;

    CodeOpener(Activity activity, CameraScreenView view) {
        this.activity = activity;
        this.view = view;
    }

    void open(ScannedCode code) {
        switch (code.kind) {
            case WIFI:
                joinWifi((WifiParsedResult) code.parsed);
                return;
            case PAYMENT:
            case TEXT:
                showDetails(code);
                return;
            default:
                try {
                    activity.startActivity(intentFor(code));
                } catch (ActivityNotFoundException | SecurityException e) {
                    copy(code.text, false);
                    toast("Tidak ada aplikasi untuk ini. Isinya sudah disalin");
                }
        }
    }

    /** The whole content, to read, copy or share. */
    void showDetails(ScannedCode code) {
        GlassDialog dialog;
        if (code.kind == ScannedCode.Kind.PAYMENT) {
            dialog = view.dialog("Kode Pembayaran");
            addRow(dialog, "Merchant", ScannedCode.paymentField(code.text, "59"));
            addRow(dialog, "Kota", ScannedCode.paymentField(code.text, "60"));
            addRow(dialog, "Nominal", ScannedCode.paymentField(code.text, "54"));
            dialog.message("Untuk membayar, scan kode ini dari aplikasi bank atau e-wallet kamu.");
        } else {
            dialog = view.dialog(code.kind == ScannedCode.Kind.TEXT ? "Isi Kode" : code.label).message(code.text);
        }
        dialog.button("Salin", GlassDialog.Style.PRIMARY, () -> {
            copy(code.text, code.kind == ScannedCode.Kind.WIFI);
            toast("Disalin");
        }).button("Bagikan", GlassDialog.Style.PLAIN, () -> activity.startActivity(Intent.createChooser(
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, code.text), null))
        ).button("Tutup", GlassDialog.Style.PLAIN, null).show();
    }

    private static void addRow(GlassDialog dialog, String name, String value) {
        if (value != null && !value.isEmpty()) dialog.row(name, value);
    }

    private Intent intentFor(ScannedCode code) {
        switch (code.kind) {
            case LINK:
                return new Intent(Intent.ACTION_VIEW, Uri.parse(code.url).normalizeScheme())
                        .addCategory(Intent.CATEGORY_BROWSABLE);
            case PHONE:
                return new Intent(Intent.ACTION_DIAL,
                        Uri.fromParts("tel", ((TelParsedResult) code.parsed).getNumber(), null));
            case SMS: {
                SMSParsedResult sms = (SMSParsedResult) code.parsed;
                return new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", join(sms.getNumbers()), null))
                        .putExtra("sms_body", sms.getBody());
            }
            case EMAIL: {
                EmailAddressParsedResult mail = (EmailAddressParsedResult) code.parsed;
                return new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                        .putExtra(Intent.EXTRA_EMAIL, mail.getTos())
                        .putExtra(Intent.EXTRA_CC, mail.getCCs())
                        .putExtra(Intent.EXTRA_BCC, mail.getBCCs())
                        .putExtra(Intent.EXTRA_SUBJECT, mail.getSubject())
                        .putExtra(Intent.EXTRA_TEXT, mail.getBody());
            }
            case PLACE:
                return new Intent(Intent.ACTION_VIEW, Uri.parse(((GeoParsedResult) code.parsed).getGeoURI()));
            case CONTACT:
                return contact((AddressBookParsedResult) code.parsed);
            case EVENT:
                return event((CalendarParsedResult) code.parsed);
            case PRODUCT:
                return new Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, code.text);
            default:
                throw new IllegalArgumentException("No intent for " + code.kind);
        }
    }

    private static Intent contact(AddressBookParsedResult c) {
        return new Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                .putExtra(ContactsContract.Intents.Insert.NAME, at(c.getNames(), 0))
                .putExtra(ContactsContract.Intents.Insert.PHONE, at(c.getPhoneNumbers(), 0))
                .putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, at(c.getPhoneNumbers(), 1))
                .putExtra(ContactsContract.Intents.Insert.EMAIL, at(c.getEmails(), 0))
                .putExtra(ContactsContract.Intents.Insert.POSTAL, at(c.getAddresses(), 0))
                .putExtra(ContactsContract.Intents.Insert.COMPANY, c.getOrg())
                .putExtra(ContactsContract.Intents.Insert.JOB_TITLE, c.getTitle())
                .putExtra(ContactsContract.Intents.Insert.NOTES, c.getNote());
    }

    private static Intent event(CalendarParsedResult e) {
        Intent intent = new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.getStartTimestamp())
                .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, e.isStartAllDay())
                .putExtra(CalendarContract.Events.TITLE, e.getSummary())
                .putExtra(CalendarContract.Events.EVENT_LOCATION, e.getLocation())
                .putExtra(CalendarContract.Events.DESCRIPTION, e.getDescription());
        if (e.getEndTimestamp() >= 0) intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.getEndTimestamp());
        return intent;
    }

    /**
     * Shows the network and leads to the WiFi list with the password copied. Apps may not connect
     * by themselves, and Android's own panel for adding a network stays blank on some phones.
     */
    private void joinWifi(WifiParsedResult wifi) {
        String password = wifi.getPassword();
        boolean open = password == null || password.isEmpty();
        GlassDialog dialog = view.dialog("Sambung WiFi").row("Jaringan", wifi.getSsid());
        if (!open) dialog.row("Password", password);
        dialog.message(open ? "Jaringan ini tanpa password. Pilih namanya di daftar WiFi."
                        : "Password akan disalin. Pilih jaringannya di daftar WiFi, lalu tempel.")
                .button(open ? "Buka WiFi" : "Salin & Buka WiFi", GlassDialog.Style.PRIMARY, () -> openWifiList(wifi))
                .button("Tutup", GlassDialog.Style.PLAIN, null)
                .show();
    }

    private void openWifiList(WifiParsedResult wifi) {
        String password = wifi.getPassword();
        if (password != null && !password.isEmpty()) {
            copy(password, true);
            toast("Password disalin. Pilih " + wifi.getSsid() + " lalu tempel");
        }
        try {
            activity.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No WiFi settings", e);
        }
    }

    private void copy(String text, boolean secret) {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        ClipData clip = ClipData.newPlainText("CineZoom", text);
        if (secret) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true); // hides the preview
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
    }

    private static String at(String[] values, int index) {
        return values != null && index < values.length ? values[index] : null;
    }

    private static String join(String[] values) {
        return values == null ? "" : String.join(";", values);
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
