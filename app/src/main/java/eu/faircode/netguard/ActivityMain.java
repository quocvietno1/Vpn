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

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

// Stripped down UI: only a "VPN on" and a "VPN off" button.
// Filtering/logging/notifications are always enabled for all applications (see ConfigPresets).
public class ActivityMain extends AppCompatActivity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "NetGuard.Main";

    private boolean running = false;
    private Button btnOn;
    private Button btnOff;

    private static final int REQUEST_VPN = 1;
    private static final int REQUEST_INVITE = 2;
    public static final int REQUEST_ROAMING = 3;
    private static final int REQUEST_NOTIFICATIONS = 4;

    private static final int MIN_SDK = Build.VERSION_CODES.LOLLIPOP_MR1;

    // Still used by ServiceSinkhole / other classes
    public static final String ACTION_RULES_CHANGED = "eu.faircode.netguard.ACTION_RULES_CHANGED";
    public static final String ACTION_QUEUE_CHANGED = "eu.faircode.netguard.ACTION_QUEUE_CHANGED";
    public static final String EXTRA_REFRESH = "Refresh";
    public static final String EXTRA_SEARCH = "Search";
    public static final String EXTRA_RELATED = "Related";
    public static final String EXTRA_APPROVE = "Approve";
    public static final String EXTRA_CONNECTED = "Connected";
    public static final String EXTRA_METERED = "Metered";
    public static final String EXTRA_SIZE = "Size";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Log.i(TAG, "Create version=" + Util.getSelfVersionName(this) + "/" + Util.getSelfVersionCode(this));
        Util.logExtras(getIntent());

        // Check minimum Android version
        if (Build.VERSION.SDK_INT < MIN_SDK) {
            Log.i(TAG, "SDK=" + Build.VERSION.SDK_INT);
            super.onCreate(savedInstanceState);
            setContentView(R.layout.android);
            return;
        }

        // Check for Xposed
        if (Util.hasXposed(this)) {
            Log.i(TAG, "Xposed running");
            super.onCreate(savedInstanceState);
            setContentView(R.layout.xposed);
            return;
        }

        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        if (getSupportActionBar() != null)
            getSupportActionBar().hide();

        running = true;

        final SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        boolean enabled = prefs.getBoolean("enabled", false);
        boolean initialized = prefs.getBoolean("initialized", false);

        // Upgrade / first start defaults (no EULA dialog)
        ReceiverAutostart.upgrade(initialized, this);
        prefs.edit().putBoolean("initialized", true).apply();

        // Force filtering for all applications + load bundled block config
        ConfigPresets.ensure(this);

        if (!getIntent().hasExtra(EXTRA_APPROVE)) {
            if (enabled)
                ServiceSinkhole.start("UI", this);
            else
                ServiceSinkhole.stop("UI", this, false);
        }

        btnOn = findViewById(R.id.btnVpnOn);
        btnOff = findViewById(R.id.btnVpnOff);

        btnOn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                turnOn();
            }
        });

        btnOff.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                turnOff();
            }
        });

        updateButtons(enabled);

        prefs.registerOnSharedPreferenceChangeListener(this);

        // Needed for the VPN foreground notification and access notifications
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);

        checkApprove(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        Log.i(TAG, "New intent");
        Util.logExtras(intent);
        super.onNewIntent(intent);

        if (Build.VERSION.SDK_INT < MIN_SDK || Util.hasXposed(this))
            return;

        setIntent(intent);
        checkApprove(intent);
    }

    @Override
    protected void onResume() {
        Log.i(TAG, "Resume");
        super.onResume();

        if (Build.VERSION.SDK_INT < MIN_SDK || Util.hasXposed(this))
            return;

        // Keep the buttons in sync (tile, widget or notification may have changed the state)
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        updateButtons(prefs.getBoolean("enabled", false));
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "Destroy");

        if (Build.VERSION.SDK_INT < MIN_SDK || Util.hasXposed(this)) {
            super.onDestroy();
            return;
        }

        running = false;
        PreferenceManager.getDefaultSharedPreferences(this).unregisterOnSharedPreferenceChangeListener(this);

        super.onDestroy();
    }

    private void checkApprove(Intent intent) {
        // VPN needs (re)approval, for example after a reboot
        if (intent != null && intent.hasExtra(EXTRA_APPROVE)) {
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            if (prefs.getBoolean("enabled", false))
                turnOn();
        }
    }

    private void updateButtons(boolean enabled) {
        if (btnOn != null)
            btnOn.setEnabled(!enabled);
        if (btnOff != null)
            btnOff.setEnabled(enabled);
    }

    private void turnOff() {
        Log.i(TAG, "Turn off");
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        prefs.edit().putBoolean("enabled", false).apply();
        ServiceSinkhole.stop("switch off", this, false);
    }

    private void turnOn() {
        Log.i(TAG, "Turn on");
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        prefs.edit().putBoolean("enabled", true).apply();

        try {
            String alwaysOn = Settings.Secure.getString(getContentResolver(), "always_on_vpn_app");
            Log.i(TAG, "Always-on=" + alwaysOn);
            if (!TextUtils.isEmpty(alwaysOn))
                if (getPackageName().equals(alwaysOn)) {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                            prefs.getBoolean("filter", false)) {
                        int lockdown = Settings.Secure.getInt(getContentResolver(), "always_on_vpn_lockdown", 0);
                        Log.i(TAG, "Lockdown=" + lockdown);
                        if (lockdown != 0) {
                            prefs.edit().putBoolean("enabled", false).apply();
                            Toast.makeText(this, R.string.msg_always_on_lockdown, Toast.LENGTH_LONG).show();
                            return;
                        }
                    }
                } else {
                    prefs.edit().putBoolean("enabled", false).apply();
                    Toast.makeText(this, R.string.msg_always_on, Toast.LENGTH_LONG).show();
                    return;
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
                Log.i(TAG, "Start intent=" + prepare);
                // System VPN permission dialog (com.android.vpndialogs.ConfirmDialog)
                startActivityForResult(prepare, REQUEST_VPN);
            }
        } catch (Throwable ex) {
            // Prepare failed
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            prefs.edit().putBoolean("enabled", false).apply();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, final Intent data) {
        Log.i(TAG, "onActivityResult request=" + requestCode + " result=" + resultCode + " ok=" + (resultCode == RESULT_OK));
        Util.logExtras(data);

        if (requestCode == REQUEST_VPN) {
            // Handle VPN approval
            SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
            prefs.edit().putBoolean("enabled", resultCode == RESULT_OK).apply();
            if (resultCode == RESULT_OK)
                ServiceSinkhole.start("prepared", this);
            else if (resultCode == RESULT_CANCELED)
                Toast.makeText(this, R.string.msg_vpn_cancelled, Toast.LENGTH_LONG).show();

        } else if (requestCode == REQUEST_INVITE) {
            // Do nothing

        } else {
            Log.w(TAG, "Unknown activity result request=" + requestCode);
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_ROAMING) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED)
                ServiceSinkhole.reload("permission granted", this, false);
        } else if (requestCode == REQUEST_NOTIFICATIONS) {
            if (grantResults.length > 0 && grantResults[0] != PackageManager.PERMISSION_GRANTED &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(this,
                            Manifest.permission.POST_NOTIFICATIONS))
                try {
                    Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                    Uri uri = Uri.fromParts("package", getPackageName(), null);
                    intent.setData(uri);
                    startActivity(intent);
                } catch (Throwable ex) {
                    Log.e(TAG, ex + "\n" + Log.getStackTraceString(ex));
                }
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String name) {
        Log.i(TAG, "Preference " + name + "=" + prefs.getAll().get(name));
        if ("enabled".equals(name))
            updateButtons(prefs.getBoolean(name, false));
    }
}
other", Context.MODE_PRIVATE);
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
