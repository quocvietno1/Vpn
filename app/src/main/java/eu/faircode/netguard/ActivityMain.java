package eu.faircode.netguard;

/*
    This file is part of NetGuard.

    NetGuard is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    NetGuard is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with NetGuard.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2015-2026 by Marcel Bokhorst (M66B)
*/

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.zip.CRC32;

public class ActivityMain extends AppCompatActivity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "NetGuard.Main";

    private static final int REQUEST_VPN = 1;
    public static final int REQUEST_ROAMING = 3;

    // Giu lai cac hang so nay vi cac file khac (ServiceSinkhole, AdapterRule...) con dung
    public static final String ACTION_RULES_CHANGED = "eu.faircode.netguard.ACTION_RULES_CHANGED";
    public static final String ACTION_QUEUE_CHANGED = "eu.faircode.netguard.ACTION_QUEUE_CHANGED";
    public static final String EXTRA_REFRESH = "Refresh";
    public static final String EXTRA_SEARCH = "Search";
    public static final String EXTRA_RELATED = "Related";
    public static final String EXTRA_APPROVE = "Approve";
    public static final String EXTRA_CONNECTED = "Connected";
    public static final String EXTRA_METERED = "Metered";
    public static final String EXTRA_SIZE = "Size";

    // Luu ma kiem tra (CRC) cua default_config.xml da nap; XML doi noi dung thi nap lai
    private static final String PREF_DEFAULTS_HASH = "defaults_hash";

    private Button btnToggle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean initialized = prefs.getBoolean("initialized", false);

        ReceiverAutostart.upgrade(initialized, this);

        // Nap cau hinh XML nhung san (res/raw/default_config.xml).
        // Tu nap lai moi khi noi dung file XML thay doi.
        importDefaultConfig(prefs);

        // Ep bat san 3 muc ghi nhat ky / loc / thong bao (ghi de ca gia tri trong XML)
        applyFixedSettings(prefs);

        // Bo qua man hinh dieu khoan cua ban goc
        prefs.edit().putBoolean("initialized", true).apply();

        boolean enabled = prefs.getBoolean("enabled", false);
        if (!getIntent().hasExtra(EXTRA_APPROVE)) {
            if (enabled)
                ServiceSinkhole.start("UI", this);
            else
                ServiceSinkhole.stop("UI", this, false);
        }

        if (getSupportActionBar() != null)
            getSupportActionBar().hide();

        buildUi();
        updateButton(enabled);

        prefs.registerOnSharedPreferenceChangeListener(this);

        checkExtras(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        checkExtras(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateButton(PreferenceManager.getDefaultSharedPreferences(this).getBoolean("enabled", false));
    }

    @Override
    protected void onDestroy() {
        PreferenceManager.getDefaultSharedPreferences(this).unregisterOnSharedPreferenceChangeListener(this);
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);

        btnToggle = new Button(this);
        btnToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        btnToggle.setTextColor(Color.WHITE);
        btnToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                onToggle();
            }
        });

        int size = Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 200, getResources().getDisplayMetrics()));
        root.addView(btnToggle, new FrameLayout.LayoutParams(size, size, Gravity.CENTER));

        setContentView(root);
    }

    private void updateButton(boolean enabled) {
        if (btnToggle == null)
            return;

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(enabled ? "#2E7D32" : "#C62828"));
        btnToggle.setBackground(bg);

        // "B\u1EACT" = BẬT, "T\u1EAET" = TẮT
        btnToggle.setText(enabled ? "B\u1EACT" : "T\u1EAET");
    }

    // ---------------------------------------------------------------- Bat / tat

    private void onToggle() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        if (prefs.getBoolean("enabled", false)) {
            prefs.edit().putBoolean("enabled", false).apply();
            ServiceSinkhole.stop("switch off", this, false);
        } else
            turnOn(prefs);
    }

    private void turnOn(SharedPreferences prefs) {
        try {
            String alwaysOn = Settings.Secure.getString(getContentResolver(), "always_on_vpn_app");
            Log.i(TAG, "Always-on=" + alwaysOn);
            if (!TextUtils.isEmpty(alwaysOn)) {
                if (getPackageName().equals(alwaysOn)) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && prefs.getBoolean("filter", false)) {
                        int lockdown = Settings.Secure.getInt(getContentResolver(), "always_on_vpn_lockdown", 0);
                        if (lockdown != 0) {
                            Toast.makeText(this, R.string.msg_always_on_lockdown, Toast.LENGTH_LONG).show();
                            return;
                        }
                    }
                } else {
                    Toast.makeText(this, R.string.msg_always_on, Toast.LENGTH_LONG).show();
                    return;
                }
            }
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
        }

        if (prefs.getBoolean("filter", false) && Util.isPrivateDns(this))
            Toast.makeText(this, R.string.msg_private_dns, Toast.LENGTH_LONG).show();

        try {
            Intent prepare = VpnService.prepare(this);
            if (prepare == null) {
                Log.i(TAG, "Prepare done");
                onActivityResult(REQUEST_VPN, RESULT_OK, null);
            } else {
                try {
                    // Hop thoai xin quyen VPN cua he thong
                    startActivityForResult(prepare, REQUEST_VPN);
                } catch (Throwable ex) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                    onActivityResult(REQUEST_VPN, RESULT_CANCELED, null);
                }
            }
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            prefs.edit().putBoolean("enabled", false).apply();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        Log.i(TAG, "onActivityResult request=" + requestCode + " ok=" + (resultCode == RESULT_OK));

        if (requestCode == REQUEST_VPN) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            prefs.edit().putBoolean("enabled", resultCode == RESULT_OK).apply();
            if (resultCode == RESULT_OK) {
                ServiceSinkhole.start("prepared", this);
                Toast.makeText(this, R.string.msg_on, Toast.LENGTH_LONG).show();
            } else if (resultCode == RESULT_CANCELED)
                Toast.makeText(this, R.string.msg_vpn_cancelled, Toast.LENGTH_LONG).show();
        } else
            super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String name) {
        if ("enabled".equals(name))
            updateButton(prefs.getBoolean("enabled", false));
    }

    // Thong bao "can duyet lai VPN" tu service se mo app voi extra nay
    private void checkExtras(Intent intent) {
        if (intent.hasExtra(EXTRA_APPROVE)) {
            Log.i(TAG, "Requesting VPN approval");
            turnOn(PreferenceManager.getDefaultSharedPreferences(this));
        }
    }

    // ---------------------------------------------------------------- Nap cau hinh XML

    private SharedPreferences sectionPrefs(String tag) {
        if ("application".equals(tag))
            return PreferenceManager.getDefaultSharedPreferences(this);
        if ("mobile".equals(tag) || "other".equals(tag))
            return getSharedPreferences("other", Context.MODE_PRIVATE);
        if ("wifi".equals(tag) ||
                "screen_wifi".equals(tag) ||
                "screen_other".equals(tag) ||
                "roaming".equals(tag) ||
                "lockdown".equals(tag) ||
                "apply".equals(tag) ||
                "notify".equals(tag))
            return getSharedPreferences(tag, Context.MODE_PRIVATE);
        return null;
    }

    private void importDefaultConfig(SharedPreferences defaultPrefs) {
        InputStream in = null;
        try {
            // Doc het file XML de tinh CRC
            in = getResources().openRawResource(R.raw.default_config);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) > 0)
                bos.write(buf, 0, len);
            byte[] xml = bos.toByteArray();

            CRC32 crc = new CRC32();
            crc.update(xml, 0, xml.length);
            long hash = crc.getValue();

            if (defaultPrefs.getLong(PREF_DEFAULTS_HASH, -1L) == hash) {
                Log.i(TAG, "Default config unchanged");
                return;
            }

            Map<SharedPreferences, SharedPreferences.Editor> editors =
                    new HashMap<SharedPreferences, SharedPreferences.Editor>();
            SharedPreferences current = null;
            int count = 0;
            int skippedRules = 0;

            XmlPullParser parser = Xml.newPullParser();
            parser.setInput(new ByteArrayInputStream(xml), "UTF-8");

            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    SharedPreferences section = sectionPrefs(tag);

                    if (section != null) {
                        current = section;
                        if (!editors.containsKey(current)) {
                            SharedPreferences.Editor editor = current.edit();
                            // Muc luat (wifi, other...) lay theo XML, xoa du lieu cu
                            if (current != defaultPrefs)
                                editor.clear();
                            editors.put(current, editor);
                        }

                    } else if ("setting".equals(tag) && current != null) {
                        String key = parser.getAttributeValue(null, "key");
                        String value = parser.getAttributeValue(null, "value");
                        String type = parser.getAttributeValue(null, "type");

                        // Bo qua dong thieu thuoc tinh, va cac khoa trang thai cua app
                        boolean valid = (key != null && value != null && type != null);
                        if (valid && current == defaultPrefs && isSkippedKey(key))
                            valid = false;

                        if (valid) {
                            SharedPreferences.Editor editor = editors.get(current);
                            try {
                                if ("boolean".equals(type))
                                    editor.putBoolean(key, Boolean.parseBoolean(value));
                                else if ("integer".equals(type))
                                    editor.putInt(key, Integer.parseInt(value));
                                else if ("set".equals(type)) {
                                    HashSet<String> set = new HashSet<String>();
                                    if (!TextUtils.isEmpty(value))
                                        for (String item : value.split(","))
                                            set.add(item);
                                    editor.putStringSet(key, set);
                                } else
                                    editor.putString(key, value);
                                count++;
                            } catch (NumberFormatException ex) {
                                Log.w(TAG, "Bad value for " + key + ": " + ex);
                            }
                        }

                    } else if ("rule".equals(tag) || "port".equals(tag)) {
                        // Luat <filter>/<forward> chua duoc nap
                        skippedRules++;
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    if (!"setting".equals(parser.getName()))
                        current = null;
                }
                event = parser.next();
            }

            // Chi ghi khi doc XML thanh cong toi cuoi
            for (SharedPreferences.Editor editor : editors.values())
                editor.apply();

            Rule.clearCache(this);
            defaultPrefs.edit().putLong(PREF_DEFAULTS_HASH, hash).apply();
            Log.i(TAG, "Default config imported settings=" + count + " skipped=" + skippedRules);

            String msg = "Da nap " + count + " cai dat tu default_config.xml";
            if (skippedRules > 0)
                msg += " (bo qua " + skippedRules + " luat filter/forward)";
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();

        } catch (Throwable ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            Toast.makeText(this, "default_config.xml loi: " + ex, Toast.LENGTH_LONG).show();
        } finally {
            if (in != null)
                try {
                    in.close();
                } catch (IOException ignored) {
                }
        }
    }

    // 3 o tick trong hop thoai cai dat nhat ky cua NetGuard:
    //  - log_app       : ghi nhat ky cac dia chi bi chan
    //  - filter        : cho phep loc de ghi nhat ky dia chi duoc phep
    //  - notify_access : thong bao truy cap cho dia chi moi
    // Muon doi thanh false thi sua o day.
    private void applyFixedSettings(SharedPreferences prefs) {
        SharedPreferences.Editor editor = prefs.edit();
        if (Util.canFilter(this)) {
            editor.putBoolean("log_app", true);
            editor.putBoolean("filter", true);
        }
        editor.putBoolean("notify_access", true);
        editor.apply();
    }

    private static boolean isSkippedKey(String key) {
        return "enabled".equals(key) ||
                "initialized".equals(key) ||
                "imported".equals(key) ||
                "version".equals(key) ||
                PREF_DEFAULTS_HASH.equals(key);
    }
}
