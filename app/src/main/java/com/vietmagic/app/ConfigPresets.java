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
*/

import android.content.Context;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/**
 * Forces the "always on" filtering options for all applications and loads the
 * block list bundled in assets/config.xml (see BlockConfig).
 */
public class ConfigPresets {
    private ConfigPresets() {
    }

    public static void ensure(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);

        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean("manage_system", true);     // include system applications
        editor.putBoolean("filter_udp", true);        // filter UDP (e.g. QUIC / 443) too
        editor.putBoolean("whitelist_wifi", false);   // default: allow
        editor.putBoolean("whitelist_other", false);  // default: allow
        editor.putBoolean("lockdown", false);
        editor.putBoolean("use_hosts", false);        // no extra hosts-file blocking
        editor.putBoolean("malware", false);          // no extra malware blocking
        if (Util.canFilter(app)) {
            editor.putBoolean("filter", true);        // "Allow filtering to log allowed addresses"
            editor.putBoolean("log_app", true);       // "Only allow logging of blocked addresses"
            editor.putBoolean("notify_access", true); // "Allow access notifications for newly logged addresses"
        }
        // VietMagic: no log, no access notifications, no traffic/speed notification
        editor.putBoolean("log", false);
        editor.putBoolean("log_app", false);
        editor.putBoolean("notify_access", false);
        editor.putBoolean("show_stats", false);
        editor.putBoolean("show_top", false);
        editor.putBoolean("dark_theme", true);   // dark theme
        editor.apply();

        BlockConfig.load(app);
    }
}
