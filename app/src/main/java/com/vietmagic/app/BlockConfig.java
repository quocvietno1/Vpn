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
import android.text.TextUtils;
import android.util.Log;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import java.io.InputStream;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.xml.parsers.SAXParserFactory;

/**
 * Global block list read from assets/config.xml.
 * Only what is listed there is blocked (for ALL applications); everything else is allowed.
 * <p>
 * Supported elements (any nesting, root element name is ignored):
 * <domain port="443" protocol="tcp">example.com</domain>   domain (port/protocol optional, "*.example.com" = subdomains)
 * <port protocol="udp">443</port>                           port (protocol optional)
 * <ip port="8080">1.2.3.4</ip>                              IP address (port/protocol optional)
 * <rule pkg="p" daddr="x" dport="443" protocol="6" block="1"/>  VietMagic export format
 * An optional pkg="com.example.app" attribute limits an entry to that application;
 * without pkg (or with pkg="*") the entry applies to all applications.
 */
public class BlockConfig {
    private static final String TAG = "VietMagic.Block";
    private static final String FILE = "config.xml";

    private static class Entry {
        int protocol; // 0 = any
        int port;     // 0 = any
        String addr;  // lower case domain (maybe "*.x") or numeric IP
        boolean wildcard;
        String pkg;   // null = all applications
    }

    private static volatile boolean enabled = false;
    private static volatile List<Entry> listPorts = Collections.emptyList();
    private static volatile List<Entry> listIps = Collections.emptyList();
    private static volatile List<Entry> listDomains = Collections.emptyList();

    private BlockConfig() {
    }

    // Always true after load(): the block list is the ONLY thing that is blocked.
    // If config.xml is missing or invalid the list is empty, so everything is allowed
    // (fail-open) instead of falling back to the default VietMagic per-application rules.
    public static boolean isEnabled() {
        return enabled;
    }

    public static void load(Context context) {
        InputStream in = null;
        try {
            in = new java.io.FileInputStream(new java.io.File(context.getFilesDir(), FILE));
            Handler handler = new Handler();
            XMLReader reader = SAXParserFactory.newInstance().newSAXParser().getXMLReader();
            reader.setContentHandler(handler);
            reader.parse(new InputSource(in));

            listPorts = handler.ports;
            listIps = handler.ips;
            listDomains = handler.domains;
            Log.i(TAG, "Loaded ports=" + handler.ports.size() +
                    " ips=" + handler.ips.size() + " domains=" + handler.domains.size());
        } catch (java.io.FileNotFoundException ex) {
            Log.w(TAG, "No " + FILE + " downloaded yet: nothing is blocked");
            listPorts = Collections.emptyList();
            listIps = Collections.emptyList();
            listDomains = Collections.emptyList();
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
            listPorts = Collections.emptyList();
            listIps = Collections.emptyList();
            listDomains = Collections.emptyList();
        } finally {
            enabled = true;
            if (in != null)
                try {
                    in.close();
                } catch (java.io.IOException ignored) {
                }
        }
    }

    // DNS level: domains without port/protocol are answered with an error (blocked on every port)
    public static boolean isDomainBlockedDns(String name) {
        if (!enabled || name == null)
            return false;
        name = name.toLowerCase(Locale.ROOT);
        if (name.endsWith("."))
            name = name.substring(0, name.length() - 1);
        for (Entry e : listDomains)
            if (e.pkg == null && e.protocol == 0 && e.port == 0 && matchName(e, name))
                return true;
        return false;
    }

    // Packet level: ports, IP addresses and domains restricted to a port/protocol or application
    public static boolean isBlocked(Context context, Packet packet) {
        if (!enabled)
            return false;

        int protocol = packet.protocol;
        int port = packet.dport;
        String[] pkgs = null;

        for (Entry e : listPorts) {
            if (!matchProtocol(e, protocol) || e.port != port)
                continue;
            if (e.pkg != null) {
                if (pkgs == null)
                    pkgs = getPackages(context, packet.uid);
                if (!hasPackage(pkgs, e.pkg))
                    continue;
            }
            return true;
        }

        String daddr = (packet.daddr == null ? "" : packet.daddr.toLowerCase(Locale.ROOT));
        for (Entry e : listIps) {
            if (!matchProtocol(e, protocol) || !(e.port == 0 || e.port == port) || !sameIp(e.addr, daddr))
                continue;
            if (e.pkg != null) {
                if (pkgs == null)
                    pkgs = getPackages(context, packet.uid);
                if (!hasPackage(pkgs, e.pkg))
                    continue;
            }
            return true;
        }

        List<String> names = null;
        for (Entry e : listDomains) {
            if (e.pkg == null && e.protocol == 0 && e.port == 0)
                continue; // handled by DNS blocking
            if (!matchProtocol(e, protocol) || !(e.port == 0 || e.port == port))
                continue;
            if (e.pkg != null) {
                if (pkgs == null)
                    pkgs = getPackages(context, packet.uid);
                if (!hasPackage(pkgs, e.pkg))
                    continue;
            }
            if (names == null)
                names = DatabaseHelper.getInstance(context).getQNames(packet.daddr);
            for (String name : names)
                if (matchName(e, name.toLowerCase(Locale.ROOT)))
                    return true;
        }

        return false;
    }

    private static String[] getPackages(Context context, int uid) {
        try {
            String[] pkgs = context.getPackageManager().getPackagesForUid(uid);
            return (pkgs == null ? new String[0] : pkgs);
        } catch (Throwable ex) {
            Log.w(TAG, ex.toString());
            return new String[0];
        }
    }

    private static boolean hasPackage(String[] pkgs, String pkg) {
        for (String p : pkgs)
            if (pkg.equals(p))
                return true;
        return false;
    }

    private static boolean matchProtocol(Entry e, int protocol) {
        return (e.protocol == 0 || e.protocol == protocol);
    }

    private static boolean matchName(Entry e, String name) {
        if (e.wildcard)
            return name.endsWith(e.addr.substring(1)); // "*.x.com" -> ".x.com"
        return name.equals(e.addr);
    }

    private static boolean sameIp(String a, String b) {
        if (a.equals(b))
            return true;
        if (a.indexOf(':') >= 0 && b.indexOf(':') >= 0)
            try {
                return InetAddress.getByName(a).equals(InetAddress.getByName(b));
            } catch (Throwable ignored) {
            }
        return false;
    }

    private static int parseProtocol(String value) {
        if (TextUtils.isEmpty(value))
            return 0;
        value = value.trim().toLowerCase(Locale.ROOT);
        if ("tcp".equals(value))
            return 6;
        if ("udp".equals(value))
            return 17;
        if ("any".equals(value) || "*".equals(value))
            return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static int parsePort(String value) {
        if (TextUtils.isEmpty(value))
            return 0;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static class Handler extends DefaultHandler {
        List<Entry> ports = new ArrayList<>();
        List<Entry> ips = new ArrayList<>();
        List<Entry> domains = new ArrayList<>();

        private final StringBuilder text = new StringBuilder();
        private String protocol;
        private String port;
        private String value;
        private String pkg;

        @Override
        public void startElement(String uri, String localName, String qName, Attributes attributes) {
            text.setLength(0);
            pkg = attributes.getValue("pkg");
            protocol = attributes.getValue("protocol");
            port = attributes.getValue("port");
            String v = attributes.getValue("name");
            if (v == null)
                v = attributes.getValue("addr");
            if (v == null)
                v = attributes.getValue("value");
            value = v;

            if (qName.equals("rule")) {
                // VietMagic export format
                String block = attributes.getValue("block");
                if ("0".equals(block))
                    return;
                String daddr = attributes.getValue("daddr");
                if (TextUtils.isEmpty(daddr))
                    return;
                add(Util.isNumericAddress(daddr) ? ips : domains,
                        parseProtocol(attributes.getValue("protocol")),
                        parsePort(attributes.getValue("dport")),
                        daddr, pkg);
            }
        }

        @Override
        public void characters(char[] ch, int start, int length) {
            text.append(ch, start, length);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            String content = (value != null ? value : text.toString()).trim();
            if (content.length() == 0)
                return;

            if (qName.equals("domain"))
                add(domains, parseProtocol(protocol), parsePort(port), content, pkg);
            else if (qName.equals("ip"))
                add(ips, parseProtocol(protocol), parsePort(port), content, pkg);
            else if (qName.equals("port")) {
                int p = parsePort(content);
                if (p > 0)
                    add(ports, parseProtocol(protocol), p, "", pkg);
            }
        }

        private void add(List<Entry> list, int protocol, int port, String addr, String pkg) {
            Entry e = new Entry();
            e.protocol = protocol;
            e.port = port;
            e.addr = addr.trim().toLowerCase(Locale.ROOT);
            e.wildcard = e.addr.startsWith("*.");
            if (e.addr.startsWith("."))
                e.addr = "*" + e.addr;
            e.wildcard = e.addr.startsWith("*.");
            if (!TextUtils.isEmpty(pkg) && !"*".equals(pkg.trim()) && !"all".equalsIgnoreCase(pkg.trim()))
                e.pkg = pkg.trim();
            list.add(e);
        }
    }
}
