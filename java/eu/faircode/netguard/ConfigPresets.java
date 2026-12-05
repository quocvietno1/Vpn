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
*/

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

import javax.xml.parsers.SAXParserFactory;

/**
 * Forces the "always on" filtering options and preloads the block configuration
 * bundled in assets/config.xml (same format as NetGuard's Settings -> Export XML).
 * <p>
 * Optional: assets/hosts.txt (hosts file format) is copied to files/hosts.txt and
 * "use_hosts" is enabled, which blocks those domains for ALL applications.
 */
public class ConfigPresets {
    private static final String TAG = "NetGuard.Preset";

    private static final String ASSET_CONFIG = "config.xml";
    private static final String ASSET_HOSTS = "hosts.txt";
    private static final String PREF_HASH = "preset_hash";

    private static boolean importing = false;

    private ConfigPresets() {
    }

    // Apply forced options (log/filter/notify for all applications) and import
    // the bundled configuration when it is new or changed.
    public static void ensure(Context context) {
        final Context app = context.getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);

        forceOptions(app, prefs);

        byte[] config = readAsset(app, ASSET_CONFIG);
        byte[] hosts = readAsset(app, ASSET_HOSTS);
        if (config == null && hosts == null)
            return;

        final String hash = hash(config, hosts);
        if (hash.equals(prefs.getString(PREF_HASH, null)))
            return;

        synchronized (ConfigPresets.class) {
            if (importing)
                return;
            importing = true;
        }

        final byte[] fconfig = config;
        final byte[] fhosts = hosts;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (fhosts != null)
                        installHosts(app, fhosts);
                    if (fconfig != null)
                        importConfig(app, fconfig, false);

                    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app);
                    forceOptions(app, prefs);
                    prefs.edit().putString(PREF_HASH, hash).apply();

                    DatabaseHelper.clearCache();
                    Rule.clearCache(app);
                    if (prefs.getBoolean("enabled", false))
                        ServiceSinkhole.reload("preset", app, false);
                } catch (Throwable ex) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                } finally {
                    synchronized (ConfigPresets.class) {
                        importing = false;
                    }
                }
            }
        }, "NetGuard.preset").start();
    }

    // Re-apply the per-application block rules (for applications installed later)
    public static void reapplyRules(Context context) {
        final Context app = context.getApplicationContext();
        final byte[] config = readAsset(app, ASSET_CONFIG);
        if (config == null)
            return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    importConfig(app, config, true);
                } catch (Throwable ex) {
                    Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
                }
            }
        }, "NetGuard.preset.rules").start();
    }

    private static void forceOptions(Context context, SharedPreferences prefs) {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean("manage_system", true); // include system applications
        editor.putBoolean("filter_udp", true);    // filter UDP (e.g. QUIC / 443) too
        if (Util.canFilter(context)) {
            editor.putBoolean("filter", true);        // "Allow filtering to log allowed addresses"
            editor.putBoolean("log_app", true);       // "Only allow logging of blocked addresses"
            editor.putBoolean("notify_access", true); // "Allow access notifications for newly logged addresses"
        }
        editor.apply();
    }

    private static void installHosts(Context context, byte[] hosts) throws IOException {
        File file = new File(context.getFilesDir(), "hosts.txt");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(file);
            out.write(hosts);
        } finally {
            if (out != null)
                out.close();
        }
        PreferenceManager.getDefaultSharedPreferences(context)
                .edit().putBoolean("use_hosts", true).apply();
    }

    private static void importConfig(Context context, byte[] config, boolean rulesOnly) throws Exception {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);

        XMLReader reader = SAXParserFactory.newInstance().newSAXParser().getXMLReader();
        ImportHandler handler = new ImportHandler(context, rulesOnly);
        reader.setContentHandler(handler);
        reader.parse(new InputSource(new java.io.ByteArrayInputStream(config)));

        if (rulesOnly) {
            ServiceSinkhole.reload("preset rules", context, false);
            return;
        }

        merge(handler.application, prefs);
        merge(handler.wifi, context.getSharedPreferences("wifi", Context.MODE_PRIVATE));
        merge(handler.mobile, context.getSharedPreferences("other", Context.MODE_PRIVATE));
        merge(handler.screen_wifi, context.getSharedPreferences("screen_wifi", Context.MODE_PRIVATE));
        merge(handler.screen_other, context.getSharedPreferences("screen_other", Context.MODE_PRIVATE));
        merge(handler.roaming, context.getSharedPreferences("roaming", Context.MODE_PRIVATE));
        merge(handler.lockdown, context.getSharedPreferences("lockdown", Context.MODE_PRIVATE));
        merge(handler.apply, context.getSharedPreferences("apply", Context.MODE_PRIVATE));
        merge(handler.notify, context.getSharedPreferences("notify", Context.MODE_PRIVATE));

        ReceiverAutostart.upgrade(true, context);
    }

    // Unlike Settings -> Import, existing keys are kept (only the listed keys are overwritten)
    @SuppressWarnings("unchecked")
    private static void merge(Map<String, Object> settings, SharedPreferences prefs) {
        if (settings.size() == 0)
            return;
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : settings.keySet()) {
            Object value = settings.get(key);
            if (value instanceof Boolean)
                editor.putBoolean(key, (Boolean) value);
            else if (value instanceof Integer)
                editor.putInt(key, (Integer) value);
            else if (value instanceof String)
                editor.putString(key, (String) value);
            else if (value instanceof Set)
                editor.putStringSet(key, (Set<String>) value);
            else
                Log.e(TAG, "Unknown type=" + value.getClass());
        }
        editor.apply();
    }

    private static byte[] readAsset(Context context, String name) {
        InputStream in = null;
        try {
            in = context.getAssets().open(name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int len;
            while ((len = in.read(buf)) > 0)
                out.write(buf, 0, len);
            return out.toByteArray();
        } catch (IOException ex) {
            return null; // asset not bundled
        } finally {
            if (in != null)
                try {
                    in.close();
                } catch (IOException ignored) {
                }
        }
    }

    private static String hash(byte[] config, byte[] hosts) {
        CRC32 crc = new CRC32();
        if (config != null)
            crc.update(config);
        crc.update(0);
        if (hosts != null)
            crc.update(hosts);
        return Long.toHexString(crc.getValue()) + "." +
                (config == null ? 0 : config.length) + "." +
                (hosts == null ? 0 : hosts.length);
    }

    private static class ImportHandler extends DefaultHandler {
        private final Context context;
        private final boolean rulesOnly;

        public Map<String, Object> application = new HashMap<>();
        public Map<String, Object> wifi = new HashMap<>();
        public Map<String, Object> mobile = new HashMap<>();
        public Map<String, Object> screen_wifi = new HashMap<>();
        public Map<String, Object> screen_other = new HashMap<>();
        public Map<String, Object> roaming = new HashMap<>();
        public Map<String, Object> lockdown = new HashMap<>();
        public Map<String, Object> apply = new HashMap<>();
        public Map<String, Object> notify = new HashMap<>();
        private Map<String, Object> current = null;

        ImportHandler(Context context, boolean rulesOnly) {
            this.context = context;
            this.rulesOnly = rulesOnly;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            if (qName.equals("netguard"))
                return;

            else if (qName.equals("application"))
                current = application;
            else if (qName.equals("wifi"))
                current = wifi;
            else if (qName.equals("mobile"))
                current = mobile;
            else if (qName.equals("screen_wifi"))
                current = screen_wifi;
            else if (qName.equals("screen_other"))
                current = screen_other;
            else if (qName.equals("roaming"))
                current = roaming;
            else if (qName.equals("lockdown"))
                current = lockdown;
            else if (qName.equals("apply"))
                current = apply;
            else if (qName.equals("notify"))
                current = notify;

            else if (qName.equals("filter")) {
                current = null;
                if (!rulesOnly) {
                    Log.i(TAG, "Clearing filters");
                    DatabaseHelper.getInstance(context).clearAccess();
                }

            } else if (qName.equals("forward")) {
                current = null;
                if (!rulesOnly) {
                    Log.i(TAG, "Clearing forwards");
                    DatabaseHelper.getInstance(context).deleteForward();
                }

            } else if (qName.equals("setting")) {
                if (rulesOnly)
                    return;

                String key = attributes.getValue("key");
                String type = attributes.getValue("type");
                String value = attributes.getValue("value");

                if (current == null) {
                    Log.e(TAG, "No current key=" + key);
                    return;
                }
                if ("enabled".equals(key))
                    return; // never change the VPN on/off state from a config file
                if (current == application) {
                    if ("log".equals(key) || "theme".equals(key) || "show_stats".equals(key) ||
                            "hosts_last_import".equals(key) || "hosts_last_download".equals(key))
                        return;
                }

                if ("boolean".equals(type))
                    current.put(key, Boolean.parseBoolean(value));
                else if ("integer".equals(type))
                    current.put(key, Integer.parseInt(value));
                else if ("string".equals(type))
                    current.put(key, value);
                else if ("set".equals(type)) {
                    Set<String> set = new HashSet<>();
                    if (!TextUtils.isEmpty(value))
                        for (String s : value.split("\n"))
                            set.add(s);
                    current.put(key, set);
                } else
                    Log.e(TAG, "Unknown type key=" + key);

            } else if (qName.equals("rule")) {
                String pkg = attributes.getValue("pkg");
                String version = attributes.getValue("version");
                String protocol = attributes.getValue("protocol");

                Packet packet = new Packet();
                packet.version = (version == null ? 4 : Integer.parseInt(version));
                packet.protocol = (protocol == null ? 6 /* TCP */ : Integer.parseInt(protocol));
                packet.daddr = attributes.getValue("daddr");
                packet.dport = Integer.parseInt(attributes.getValue("dport"));
                String time = attributes.getValue("time");
                packet.time = (time == null ? 0 : Long.parseLong(time));

                String sblock = attributes.getValue("block");
                int block = (sblock == null ? 1 : Integer.parseInt(sblock));

                try {
                    packet.uid = getUid(pkg);
                    DatabaseHelper.getInstance(context).updateAccess(packet, null, block);
                } catch (PackageManager.NameNotFoundException ex) {
                    Log.w(TAG, "Package not found pkg=" + pkg);
                }

            } else if (qName.equals("port")) {
                if (rulesOnly)
                    return;

                String pkg = attributes.getValue("pkg");
                int protocol = Integer.parseInt(attributes.getValue("protocol"));
                int dport = Integer.parseInt(attributes.getValue("dport"));
                String raddr = attributes.getValue("raddr");
                int rport = Integer.parseInt(attributes.getValue("rport"));

                try {
                    int uid = getUid(pkg);
                    DatabaseHelper.getInstance(context).addForward(protocol, dport, raddr, rport, uid);
                } catch (PackageManager.NameNotFoundException ex) {
                    Log.w(TAG, "Package not found pkg=" + pkg);
                }

            } else
                Log.e(TAG, "Unknown element qname=" + qName);
        }

        private int getUid(String pkg) throws PackageManager.NameNotFoundException {
            if ("root".equals(pkg))
                return 0;
            else if ("android.media".equals(pkg))
                return 1013;
            else if ("android.multicast".equals(pkg))
                return 1020;
            else if ("android.gps".equals(pkg))
                return 1021;
            else if ("android.dns".equals(pkg))
                return 1051;
            else if ("nobody".equals(pkg))
                return 9999;
            else
                return context.getPackageManager().getApplicationInfo(pkg, 0).uid;
        }
    }
        }
