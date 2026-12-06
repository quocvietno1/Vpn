package com.vietmagic.app;

/*
    Key login for VietMagic, using the same Supabase project as the admin app.

    The key is checked by the public.activate_key() SQL function
    (see tools/supabase_activate_key.sql):
    - the first login activates the key (activated_at / expires_at)
    - the device is registered in device_ids, up to max_devices
    - config.xml of the VPN item is downloaded and loaded (BlockConfig)
*/

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

public class LicenseManager {
    private static final String TAG = "VietMagic.License";

    // Same Supabase project as the admin app
    private static final String API = "https://pshqmstyjfqbkwxdisxy.supabase.co";
    private static final String ANON_KEY = "sb_publishable_f8ZqvUYGVdt1B12T1n7wgw_5HyEbTXL";

    private static final String PREFS = "vm_license";
    private static final String PREF_KEY = "key";
    private static final String PREF_EXPIRY = "expiry";
    private static final String PREF_ITEM = "item_name";
    private static final String PREF_LAST_SEEN = "last_seen";

    private static final String CONFIG = "config.xml";

    public static class License {
        public final String key;
        public final long expiry;
        public final String itemName;

        License(String key, long expiry, String itemName) {
            this.key = key;
            this.expiry = expiry;
            this.itemName = itemName;
        }
    }

    public interface Callback {
        // license != null when the login succeeded, otherwise error is the message to show
        void onResult(License license, String error);
    }

    public interface RefreshCallback {
        // false = key is no longer valid (deleted, expired or device limit)
        void onResult(boolean stillValid);
    }

    private static class ServerException extends Exception {
        final int code;

        ServerException(int code, String body) {
            super("HTTP " + code + ": " + body);
            this.code = code;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Stable per app install / signing key
    private static String deviceId(Context context) {
        String id = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        if (id == null)
            id = "unknown";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest((id + "|" + context.getPackageName()).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash)
                sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception ex) {
            return id;
        }
    }

    private static long parseIso(String iso) {
        try {
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date date = sdf.parse(iso.substring(0, 19));
            return date.getTime();
        } catch (Exception ex) {
            return -1;
        }
    }

    public static String formatExpiry(long expiry) {
        return new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(new Date(expiry));
    }

    // Effective "now": remembers the latest time seen, so setting the clock
    // back does not extend a license.
    private static long effectiveNow(Context context) {
        SharedPreferences p = prefs(context);
        long now = System.currentTimeMillis();
        long lastSeen = p.getLong(PREF_LAST_SEEN, 0);
        if (now > lastSeen)
            p.edit().putLong(PREF_LAST_SEEN, now).apply();
        return Math.max(now, lastSeen);
    }

    // Saved license, still valid?
    public static License getSaved(Context context) {
        SharedPreferences p = prefs(context);
        String key = p.getString(PREF_KEY, null);
        long expiry = p.getLong(PREF_EXPIRY, 0);
        if (key == null || expiry <= 0 || expiry < effectiveNow(context))
            return null;
        return new License(key, expiry, p.getString(PREF_ITEM, ""));
    }

    public static boolean isLicensed(Context context) {
        return getSaved(context) != null;
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(PREF_KEY).remove(PREF_EXPIRY).remove(PREF_ITEM).apply();
    }

    // Calls public.activate_key(p_key, p_device), returns the parsed JSON response
    private static JSONObject callRpc(Context context, String rawKey) throws Exception {
        JSONObject body = new JSONObject();
        body.put("p_key", rawKey.trim());
        body.put("p_device", deviceId(context));

        HttpURLConnection c = (HttpURLConnection)
                new URL(API + "/rest/v1/rpc/activate_key").openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setDoOutput(true);
        c.setRequestProperty("apikey", ANON_KEY);
        c.setRequestProperty("Authorization", "Bearer " + ANON_KEY);
        c.setRequestProperty("Content-Type", "application/json");

        try {
            try (OutputStream o = c.getOutputStream()) {
                o.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = c.getResponseCode();
            StringBuilder sb = new StringBuilder();
            InputStream in = (code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
            if (in != null)
                try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null)
                        sb.append(line);
                }

            if (code < 200 || code >= 300)
                throw new ServerException(code, sb.toString().trim());

            return new JSONObject(sb.toString().trim());
        } finally {
            c.disconnect();
        }
    }

    // Downloads config.xml to the app files dir and reloads the block list
    private static void downloadConfig(Context context, String url) {
        if (url == null || url.isEmpty())
            return;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(20000);
            try {
                File tmp = new File(context.getFilesDir(), CONFIG + ".tmp");
                try (InputStream in = c.getInputStream();
                     OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0)
                        out.write(buf, 0, n);
                }
                File dst = new File(context.getFilesDir(), CONFIG);
                if (dst.exists() && !dst.delete())
                    throw new Exception("Cannot replace " + dst);
                if (!tmp.renameTo(dst))
                    throw new Exception("Cannot rename " + tmp);
            } finally {
                c.disconnect();
            }
            BlockConfig.load(context);
            Log.i(TAG, "Config updated");
        } catch (Exception ex) {
            Log.e(TAG, "Config download failed: " + ex);
        }
    }

    // Logs in with a key; the config.xml of the VPN item is downloaded before returning
    public static void activate(final Context context, final String rawKey, final Callback callback) {
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                License license = null;
                String error = null;
                try {
                    JSONObject res = callRpc(app, rawKey);
                    String status = res.optString("status");
                    if ("ok".equals(status)) {
                        long expiry = parseIso(res.optString("expires_at"));
                        if (expiry <= 0)
                            throw new Exception("Missing expires_at: " + res);
                        downloadConfig(app, res.optString("config_url", ""));
                        license = new License(
                                res.optString("key", rawKey.trim().toUpperCase(Locale.US)),
                                expiry,
                                res.optString("item_name", ""));
                        prefs(app).edit()
                                .putString(PREF_KEY, license.key)
                                .putLong(PREF_EXPIRY, license.expiry)
                                .putString(PREF_ITEM, license.itemName)
                                .apply();
                    } else if ("expired".equals(status)) {
                        long expiry = parseIso(res.optString("expires_at"));
                        error = expiry > 0
                                ? app.getString(R.string.login_expired_at, formatExpiry(expiry))
                                : app.getString(R.string.login_expired);
                    } else if ("device_limit".equals(status)) {
                        error = app.getString(R.string.login_device_limit);
                    } else {
                        error = app.getString(R.string.login_invalid);
                    }
                } catch (ServerException ex) {
                    Log.e(TAG, ex.toString());
                    error = app.getString(ex.code == 404
                            ? R.string.login_server_missing : R.string.login_network);
                } catch (Exception ex) {
                    Log.e(TAG, ex + "\n" + Log.getStackTraceString(ex));
                    error = app.getString(R.string.login_network);
                }

                final License result = license;
                final String message = error;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null)
                            callback.onResult(result, message);
                    }
                });
            }
        }).start();
    }

    // Re-checks the saved key with the server and refreshes config.xml (best effort).
    // Offline: keeps the saved license.
    public static void refresh(final Context context, final RefreshCallback callback) {
        final Context app = context.getApplicationContext();
        final License saved = getSaved(app);
        if (saved == null) {
            if (callback != null)
                callback.onResult(false);
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean valid = true;
                try {
                    JSONObject res = callRpc(app, saved.key);
                    if ("ok".equals(res.optString("status"))) {
                        long expiry = parseIso(res.optString("expires_at"));
                        if (expiry > 0)
                            prefs(app).edit()
                                    .putLong(PREF_EXPIRY, expiry)
                                    .putString(PREF_ITEM, res.optString("item_name", saved.itemName))
                                    .apply();
                        downloadConfig(app, res.optString("config_url", ""));
                    } else {
                        clear(app);
                        valid = false;
                    }
                } catch (Exception ex) {
                    // Offline or server error: keep the saved license
                    Log.w(TAG, "Refresh failed: " + ex);
                }
                final boolean stillValid = valid;
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        if (callback != null)
                            callback.onResult(stillValid);
                    }
                });
            }
        }).start();
    }
}
