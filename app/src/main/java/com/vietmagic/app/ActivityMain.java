package com.vietmagic.app;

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
import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.preference.PreferenceManager;

// Stripped down UI: only a "VPN on" and a "VPN off" button.
// Filtering/logging/notifications are always enabled for all applications (see ConfigPresets).
public class ActivityMain extends AppCompatActivity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String TAG = "VietMagic.Main";

    private boolean running = false;
    private Button btnOn;
    private Button btnOff;
    private LinearLayout layoutLogin;
    private LinearLayout layoutMain;
    private EditText editKey;
    private TextView txtLoginError;
    private Button btnLogin;
    private CheckBox chkSaveKey;
    private boolean loggedIn = false;
    private boolean waitingForVpn = false;

    private static final int REQUEST_VPN = 1;
    private static final int REQUEST_INVITE = 2;
    public static final int REQUEST_ROAMING = 3;
    private static final int REQUEST_NOTIFICATIONS = 4;

    private static final int MIN_SDK = Build.VERSION_CODES.LOLLIPOP_MR1;

    // An thanh trang thai (gio, pin, wifi...). Doi thanh false neu muon hien lai.
    private static final boolean HIDE_STATUS_BAR = true;

    // Still used by ServiceSinkhole / other classes
    public static final String ACTION_RULES_CHANGED = "com.vietmagic.app.ACTION_RULES_CHANGED";
    public static final String ACTION_QUEUE_CHANGED = "com.vietmagic.app.ACTION_QUEUE_CHANGED";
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

        int vmBg = ContextCompat.getColor(this, R.color.vm_bg);
        if (HIDE_STATUS_BAR) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN);
            WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                    .hide(WindowInsetsCompat.Type.statusBars());
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(vmBg);
        getWindow().setNavigationBarColor(vmBg);
        getWindow().setBackgroundDrawable(new ColorDrawable(vmBg));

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

        // Key login: without a valid license the VPN is stopped and the buttons stay hidden
        LicenseManager.License license = LicenseManager.getSaved(this);
        if (license == null && enabled) {
            prefs.edit().putBoolean("enabled", false).apply();
            enabled = false;
            ServiceSinkhole.stop("license", this, false);
        }

        if (!getIntent().hasExtra(EXTRA_APPROVE)) {
            // Khong tu bat VPN khi mo app: chi bat khi nguoi dung bam nut
            if (enabled) {
                prefs.edit().putBoolean("enabled", false).apply();
                enabled = false;
            }
            ServiceSinkhole.stop("UI", this, false);
        }

        btnOn = findViewById(R.id.btnVpnOn);
        btnOff = findViewById(R.id.btnVpnOff);
        layoutLogin = findViewById(R.id.layoutLogin);
        layoutMain = findViewById(R.id.layoutMain);
        editKey = findViewById(R.id.editKey);
        txtLoginError = findViewById(R.id.txtLoginError);
        btnLogin = findViewById(R.id.btnLogin);
        chkSaveKey = findViewById(R.id.chkSaveKey);
        Button btnPaste = findViewById(R.id.btnPaste);
        Button btnGetKey = findViewById(R.id.btnGetKey);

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

        if (btnLogin != null)
            btnLogin.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    login();
                }
            });

        if (btnPaste != null)
            btnPaste.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    pasteKey();
                }
            });

        if (btnGetKey != null)
            btnGetKey.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    openGetKey();
                }
            });

        // Prefill the last key (only when "Luu key" was checked)
        if (chkSaveKey != null) {
            boolean remember = LicenseManager.isRemember(this);
            chkSaveKey.setChecked(remember);
            if (remember && editKey != null) {
                String lastKey = LicenseManager.getLastKey(this);
                if (!TextUtils.isEmpty(lastKey))
                    editKey.setText(lastKey);
            }
        }

        updateButtons(enabled);
        // Always ask for the key when the app is opened
        loggedIn = false;
        updateLogin(null, false);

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

        // Ask for the key again after leaving the app
        if (!loggedIn)
            updateLogin(null, false);
    }

    @Override
    protected void onStop() {
        super.onStop();

        if (Build.VERSION.SDK_INT < MIN_SDK || Util.hasXposed(this))
            return;

        // Require the key again on the next open, except while the system VPN dialog is showing
        if (!waitingForVpn)
            loggedIn = false;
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

    private void updateLogin(LicenseManager.License license, boolean showInfo) {
        if (layoutLogin != null)
            layoutLogin.setVisibility(license == null ? View.VISIBLE : View.GONE);
        if (layoutMain != null)
            layoutMain.setVisibility(license == null ? View.GONE : View.VISIBLE);
        if (license != null && showInfo)
            showLicenseInfo(license);
    }

    private void login() {
        if (editKey == null || btnLogin == null)
            return;
        String raw = editKey.getText().toString().trim();
        if (TextUtils.isEmpty(raw)) {
            showLoginError(getString(R.string.login_empty));
            return;
        }

        btnLogin.setEnabled(false);
        btnLogin.setText(R.string.login_checking);
        if (txtLoginError != null)
            txtLoginError.setVisibility(View.GONE);

        LicenseManager.activate(this, raw, new LicenseManager.Callback() {
            @Override
            public void onResult(LicenseManager.License license, String error) {
                btnLogin.setEnabled(true);
                btnLogin.setText(R.string.login_button);

                if (license == null) {
                    showLoginError(error == null ? getString(R.string.login_invalid) : error);
                    return;
                }

                // Remember the key for the next login if "Luu key" is checked
                if (chkSaveKey != null)
                    LicenseManager.setRemember(ActivityMain.this, license.key, chkSaveKey.isChecked());

                if (editKey != null) {
                    editKey.setText("");
                    InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                    if (imm != null)
                        imm.hideSoftInputFromWindow(editKey.getWindowToken(), 0);
                }

                showLicenseInfo(license);
            }
        });
    }

    private void pasteKey() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null)
                return;
            CharSequence text = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (!TextUtils.isEmpty(text) && editKey != null) {
                editKey.setText(text.toString().trim());
                editKey.setSelection(editKey.getText().length());
            }
        } catch (Throwable ex) {
            Log.w(TAG, "Paste failed: " + ex);
        }
    }

    private void openGetKey() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.get_key_url))));
        } catch (Throwable ex) {
            Toast.makeText(this, R.string.login_network, Toast.LENGTH_LONG).show();
        }
    }

    private void showLoginError(String message) {
        if (txtLoginError != null) {
            txtLoginError.setText(message);
            txtLoginError.setVisibility(View.VISIBLE);
        } else
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    private void showLicenseInfo(final LicenseManager.License license) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.login_success)
                .setMessage(getString(R.string.license_info,
                        license.key, LicenseManager.formatExpiry(license.expiry)))
                .setCancelable(false)
                .setPositiveButton(android.R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        // Hide the login screen and show the VPN buttons
                        loggedIn = true;
                        updateLogin(license, false);
                    }
                })
                .show();
    }

    private void turnOff() {
        Log.i(TAG, "Turn off");
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(this);
        prefs.edit().putBoolean("enabled", false).apply();
        ServiceSinkhole.stop("switch off", this, false);
    }

    private void turnOn() {
        Log.i(TAG, "Turn on");
        if (!LicenseManager.isLicensed(this)) {
            Toast.makeText(this, R.string.login_required, Toast.LENGTH_LONG).show();
            updateLogin(null, false);
            return;
        }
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
                waitingForVpn = true;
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
            waitingForVpn = false;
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
