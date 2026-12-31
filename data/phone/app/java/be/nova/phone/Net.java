package be.nova.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.InetAddresses;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Requests to the PC. The address is always one of Tailscale and the way there always the Tailscale tunnel: nothing else encrypts them. */
final class Net {
    static final String DEFAULT = "100.64.0.1:18770";
    private static final int BIGGEST = 32 << 20;

    static final class NoVpn extends IOException {}
    static final class Status extends IOException {
        final int code;
        Status(int code) { super("HTTP " + code); this.code = code; }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("nova", Context.MODE_PRIVATE); }

    private static boolean emulator() { return Build.HARDWARE.equals("ranchu"); }

    /** "ip:port" when this address is allowed, else null. */
    static String address(String s) {
        Matcher m = Pattern.compile("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?::(\\d{1,5}))?").matcher(s.trim());
        if (!m.matches()) return null;
        int[] n = new int[4];
        for (int i = 0; i < 4; i++) if ((n[i] = Integer.parseInt(m.group(i + 1))) > 255) return null;
        int port = m.group(5) == null ? 18770 : Integer.parseInt(m.group(5));
        String ip = n[0] + "." + n[1] + "." + n[2] + "." + n[3];
        boolean ok = n[0] == 100 && n[1] >= 64 && n[1] < 128 || ip.equals("10.0.2.2") && emulator();
        return ok && port > 0 && port < 65536 ? ip + ":" + port : null;
    }

    /** The Tailscale tunnel: a VPN that has an address in 100.64.0.0/10 itself and a route to the PC. Without that route Android would send the request, with the token, over the normal network. */
    private static Network tunnel(Context c, String address) throws NoVpn {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (address.startsWith("10.0.2.2:")) { Network n = cm.getActiveNetwork(); if (n == null) throw new NoVpn(); return n; }
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            LinkProperties link = cm.getLinkProperties(n);
            if (cap == null || link == null || !cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
            for (LinkAddress a : link.getLinkAddresses()) {
                byte[] b = a.getAddress().getAddress();
                if (b.length == 4 && b[0] == 100 && (b[1] & 0xC0) == 64 && reaches(link, address)) return n;
            }
        }
        throw new NoVpn();
    }

    private static boolean reaches(LinkProperties link, String address) {
        InetAddress pc = InetAddresses.parseNumericAddress(address.substring(0, address.indexOf(':')));
        for (RouteInfo r : link.getRoutes()) if (r.getType() == RouteInfo.RTN_UNICAST && r.matches(pc)) return true;
        return false;
    }

    static HttpURLConnection open(Context c, String address, String path, int timeout) throws IOException {
        if (address(address) == null) throw new IOException("address not allowed");
        HttpURLConnection h = (HttpURLConnection) tunnel(c, address).openConnection(new URL("http://" + address + path), Proxy.NO_PROXY);
        h.setInstanceFollowRedirects(false); h.setUseCaches(false); h.setConnectTimeout(4000); h.setReadTimeout(timeout);
        h.setRequestProperty("Connection", "close"); // an old connection that the PC already closed would break a POST
        String token = path.equals("/pair") ? "" : prefs(c).getString("token", "");
        if (!token.isEmpty()) h.setRequestProperty("X-Token", token);
        return h;
    }

    static JSONObject post(Context c, String address, String path, byte[] body, int timeout) throws IOException {
        HttpURLConnection h = open(c, address, path, timeout);
        try {
            h.setRequestMethod("POST"); h.setDoOutput(true); h.setFixedLengthStreamingMode(body.length);
            h.getOutputStream().write(body);
            return read(h);
        } finally { h.disconnect(); }
    }

    static JSONObject read(HttpURLConnection h) throws IOException {
        if (h.getResponseCode() != 200) throw new Status(h.getResponseCode());
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[16384];
        try (InputStream in = h.getInputStream()) {
            for (int n; (n = in.read(b)) > 0; ) { o.write(b, 0, n); if (o.size() > BIGGEST) throw new IOException("too big"); }
        }
        try { return new JSONObject(o.toString("UTF-8")); } catch (JSONException e) { throw new IOException("bad answer"); }
    }
}
