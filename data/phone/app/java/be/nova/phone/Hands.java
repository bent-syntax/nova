package be.nova.phone;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Carries out what Nova asks on this phone. Only a request over the paired line gets here (NovaService), and never on a locked phone.
 * In:  {"steps": [{"do": .., "on": .., "text": .., "name": ..}], "ok": "what he said yes to", "ask": regex, "ask_apps": regex, "private": regex}. The rules come from the PC, so that they stand in one place.
 * Out: {"text": log and screen, "at": the step that did not happen, "ask": what needs his yes, "app": .., "error": .., "jpeg": base64}
 */
public final class Hands extends AccessibilityService {
    static volatile Hands me;                              // null = not allowed in the settings
    private static final int LINES = 120;
    private static final long MOST = 40000;                // all steps together; the PC waits a little longer

    static volatile boolean busy, photo;                   // doing steps; taking a picture of the screen, without the bar on it
    /** These refuse to work, or warn, while any accessibility service is on, so it goes off as soon as one opens. */
    private static final Pattern BANKS = Pattern.compile("bank|kbc|belfius|\\bing\\b|argenta|bnpparibas|fortis|crelan|keytrade|payconiq|bancontact|itsme|paypal|revolut|transferwise");

    private volatile long moved;                           // when something last changed on the screen
    private final List<AccessibilityNodeInfo> seen = new ArrayList<>(); // the numbers of the last look
    private long end;
    private Pattern ask, askApps, hidden;

    private static final class Ask extends Exception { final String app; Ask(String what, String app) { super(what); this.app = app; } }

    @Override protected void onServiceConnected() { me = this; NovaService.controlled(this); }

    /** The app may switch this service on by itself (WRITE_SECURE_SETTINGS, given once with adb). */
    static boolean may(Context c) { return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED; }
    static Intent settings(Context c) { return new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); }
    static void enable(Context c) {
        if (me != null || !may(c)) return;
        String id = new ComponentName(c, Hands.class).flattenToString(), all = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (all == null || !Arrays.asList(all.split(":")).contains(id)) all = all == null || all.isEmpty() ? id : all + ":" + id;   // the services of other apps stay
        Settings.Secure.putString(c.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, all);
        Settings.Secure.putInt(c.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
    }
    @Override public boolean onUnbind(Intent i) { me = null; return super.onUnbind(i); }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        moved = SystemClock.elapsedRealtime();
        String app = "" + e.getPackageName();
        if (me == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || !BANKS.matcher(app).find()) return;
        Log.i(NovaService.TAG, "off for " + app); me = null; disableSelf(); NovaService.askControl(this, name(app));
    }
    @Override public void onInterrupt() {}

    static JSONObject act(String json) {
        JSONObject o = new JSONObject(); Hands h = me;
        try {
            if (h == null) return o.put("error", "control is off, by itself when a bank app opened: the user must tap the notification of Nova, or \"Nova mag mijn telefoon bedienen\" in the Nova app");
            synchronized (h) { busy = true; NovaService.redraw(); try { h.steps(new JSONObject(json), o); } finally { busy = false; NovaService.redraw(); } }
        } catch (JSONException | RuntimeException e) { Log.w(NovaService.TAG, "act: " + e); return new JSONObject(Map.of("error", "the app failed: " + e)); }
        return o;
    }

    private void steps(JSONObject act, JSONObject o) throws JSONException {
        ask = Pattern.compile(act.getString("ask")); askApps = Pattern.compile(act.getString("ask_apps")); hidden = Pattern.compile(act.getString("private"));
        JSONArray l = act.getJSONArray("steps"); String ok = act.optString("ok"); StringBuilder log = new StringBuilder();
        end = SystemClock.elapsedRealtime() + MOST; int i = 0;
        try {
            for (; i < l.length(); i++) {
                JSONObject s = l.getJSONObject(i); String k = s.getString("do");
                open();
                if (SystemClock.elapsedRealtime() > end) throw new Exception("this takes too long");
                if (k.equals("screenshot")) o.put("jpeg", Base64.encodeToString(picture(), Base64.NO_WRAP));
                else { step(k, s, i == 0 ? ok : ""); if (!k.equals("look")) settle(); }
                log.append(k).append(' ').append(first(s.optString("on"), s.optString("name"), s.optString("text"))).append(": ok\n");
            }
        } catch (Ask e) { o.put("ask", e.getMessage()).put("app", e.app).put("at", i); }
        catch (Exception e) { Log.w(NovaService.TAG, "step: " + e); o.put("error", e.getMessage() == null ? e.toString() : e.getMessage()).put("at", i); }
        String now;
        try { now = me == null || o.has("jpeg") || locked() ? "" : screen(); } catch (RuntimeException e) { now = "the screen cannot be read: " + e; }
        o.put("text", log + (o.has("ask") ? "" : now));
    }

    private boolean locked() { KeyguardManager k = getSystemService(KeyguardManager.class); return k.isKeyguardLocked() || k.isDeviceLocked(); }

    private void open() throws Exception { if (me == null) throw new Exception("control just went off, because a bank app opened: the user goes on alone"); if (locked()) throw new Exception("the phone is locked: ask the user to unlock it"); }

    private static String first(String... all) { for (String s : all) if (!s.isEmpty()) return cut(s, 60); return ""; }
    private static String cut(String s, int n) { s = s.replaceAll("\\s+", " ").trim(); return s.length() > n ? s.substring(0, n) + "…" : s; }
    private static String low(CharSequence s) { return s == null ? "" : s.toString().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim(); }

    // ---- steps ----

    private void step(String k, JSONObject s, String ok) throws Exception {
        String on = s.optString("on"), text = s.optString("text");
        switch (k) {
            case "look": return;
            case "open": app(first(s.optString("name"), on, text)); return;
            case "url": link(text); return;
            case "tap": case "hold": tap(find(on, false), k.equals("hold"), ok); return;
            case "type": type(on, text); return;
            case "enter": {
                AccessibilityNodeInfo n = field(); allowed(n, "Enter", ok);
                if (!n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) throw new Exception("this field has no enter: tap its button");
                return;
            }
            case "scroll": scroll(text.isEmpty() ? on : text); return;
            case "wait": find(first(text, on), false); return;
            case "back": global(GLOBAL_ACTION_BACK); return;
            case "home": global(GLOBAL_ACTION_HOME); return;
            case "recents": global(GLOBAL_ACTION_RECENTS); return;
            case "notifications": global(GLOBAL_ACTION_NOTIFICATIONS); return;
            case "quick_settings": global(GLOBAL_ACTION_QUICK_SETTINGS); return;
            default: throw new Exception("unknown step " + k);
        }
    }

    private void global(int a) throws Exception { if (!performGlobalAction(a)) throw new Exception("Android refused this"); }

    private void app(String name) throws Exception {
        PackageManager pm = getPackageManager(); String want = low(name), best = null; int rank = 0; List<String> all = new ArrayList<>();
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
            String label = low(r.loadLabel(pm)); all.add(label);
            int v = label.equals(want) ? 3 : label.startsWith(want) ? 2 : label.contains(want) || label.length() > 3 && want.contains(label) ? 1 : 0;
            if (v > rank) { rank = v; best = r.activityInfo.packageName; }
        }
        Intent i = best == null || want.isEmpty() ? null : pm.getLaunchIntentForPackage(best);
        if (i == null) throw new Exception("no such app. There is: " + cut(String.join(", ", all), 1500));
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)); SystemClock.sleep(700);
    }

    /** Only links that show something; the user still presses the button himself, or Nova does with the usual rules. */
    private void link(String s) throws Exception {
        Uri u = Uri.parse(s.trim());
        if (u.getScheme() == null || !u.getScheme().toLowerCase(Locale.ROOT).matches("https?|geo|google\\.navigation|tel|smsto|mailto|spotify")) throw new Exception("this kind of link is not allowed");
        startActivity(new Intent(u.getScheme().equalsIgnoreCase("tel") ? Intent.ACTION_DIAL : u.getScheme().equalsIgnoreCase("smsto") || u.getScheme().equalsIgnoreCase("mailto") ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); SystemClock.sleep(700);
    }

    /** Asks for a yes when this costs money, cannot be undone, or gives another app rights. */
    private void allowed(AccessibilityNodeInfo n, String what, String ok) throws Exception {
        String app = "" + n.getPackageName();
        if (hidden.matcher(app).find()) throw new Exception("this app is private: the user must do this himself");
        if ((ask.matcher(what).find() || askApps.matcher(app).find()) && !ok.equals(what)) throw new Ask(what, name(app));
    }

    private void tap(AccessibilityNodeInfo n, boolean hold, String ok) throws Exception {
        AccessibilityNodeInfo hit = n; while (hit != null && !(hold ? hit.isLongClickable() : hit.isClickable())) hit = hit.getParent();
        String what = label(n);
        if (hit != null) { StringBuilder b = new StringBuilder(); words(hit, b); if (b.length() < 80) what = cut(b.toString(), 100); } // "€ 12" inside the button "Kopen"
        allowed(n, what.trim(), ok);
        if (hit != null && hit.performAction(hold ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK)) return;
        Rect r = new Rect(); n.getBoundsInScreen(r); Path p = new Path(); p.moveTo(Math.max(0, r.exactCenterX()), Math.max(0, r.exactCenterY()));
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, hold ? 700 : 60)).build(), new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) { done.complete(true); }
            @Override public void onCancelled(GestureDescription g) { done.complete(false); }
        }, null);
        if (!done.get(3, TimeUnit.SECONDS)) throw new Exception("the tap did not arrive");
    }

    private AccessibilityNodeInfo field() throws Exception {
        AccessibilityNodeInfo n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (n == null) throw new Exception("no text field is chosen: tap one first");
        return n;
    }

    private void type(String on, String text) throws Exception {
        AccessibilityNodeInfo n;
        if (!on.isEmpty()) {
            n = find(on, true);
            if (!n.isEditable()) { tap(n, false, ""); settle(); n = field(); }         // a search bar that only opens the real field
        } else {
            n = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (n == null) { screen(); for (AccessibilityNodeInfo x : seen) if (x.isEditable()) { n = x; break; } }
            if (n == null) throw new Exception("there is no text field here");
        }
        if (n.isPassword()) throw new Exception("that is a password: the user must type it himself");
        allowed(n, "", "");
        n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle b = new Bundle(); b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) throw new Exception("this field takes no text");
    }

    private void scroll(String way) throws Exception {
        AccessibilityNodeInfo best = null; int most = 0;
        for (AccessibilityNodeInfo r : roots()) for (AccessibilityNodeInfo n : scrollers(r, new ArrayList<>())) {
            Rect b = new Rect(); n.getBoundsInScreen(b); int size = b.width() * b.height(); if (size > most) { most = size; best = n; }
        }
        if (best == null) throw new Exception("nothing to scroll here");
        if (!best.performAction(low(way).matches("up|left|omhoog|links") ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) throw new Exception("this is the end, it does not scroll further");
    }
    private static List<AccessibilityNodeInfo> scrollers(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> l) {
        if (n.isScrollable() && n.isVisibleToUser()) l.add(n);
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) scrollers(c, l); }
        return l;
    }

    /** By the number of the last look, or by its text ("Send|Verzenden" = one of the two). Waits until it is there. */
    private AccessibilityNodeInfo find(String on, boolean edit) throws Exception {
        if (on.isEmpty()) throw new Exception("say on what");
        if (on.matches("\\d{1,3}")) {
            int i = Integer.parseInt(on) - 1;
            if (i < 0 || i >= seen.size() || !seen.get(i).refresh()) throw new Exception("number " + on + " is not there any more: look again");
            return seen.get(i);
        }
        long stop = Math.min(end, SystemClock.elapsedRealtime() + 6000);
        while (true) {
            screen(); AccessibilityNodeInfo best = null; int rank = 0; List<String> also = new ArrayList<>();
            for (String want : on.split("\\|")) for (AccessibilityNodeInfo n : seen) {
                String w = low(want), l = low(label(n)); if (w.isEmpty()) continue;
                int v = l.equals(w) ? 6 : l.startsWith(w) ? 4 : l.contains(w) ? 2 : 0; if (v > 0 && edit == n.isEditable()) v++;
                if (v > rank) { rank = v; best = n; also.clear(); }
                if (v > 0 && v == rank && !also.contains(l)) also.add(l);
            }
            if (rank >= 6 || rank > 0 && also.size() == 1) return best;
            if (rank > 0) throw new Exception("\"" + on + "\" fits more than one, use a number: " + cut(String.join(" / ", also), 400));
            if (SystemClock.elapsedRealtime() > stop) throw new Exception("\"" + on + "\" is not on the screen");
            SystemClock.sleep(250); open();
        }
    }

    /** Until the screen is quiet. */
    private void settle() {
        long begin = SystemClock.elapsedRealtime(); SystemClock.sleep(350);
        while (SystemClock.elapsedRealtime() - moved < 350 && SystemClock.elapsedRealtime() - begin < 2500) SystemClock.sleep(50);
    }

    // ---- the screen ----

    /** Between two screens there is nothing to read for a moment. */
    private List<AccessibilityNodeInfo> roots() {
        List<AccessibilityNodeInfo> l = rootsNow(); long stop = SystemClock.elapsedRealtime() + 3000;
        while (l.isEmpty() && SystemClock.elapsedRealtime() < stop) { SystemClock.sleep(150); l = rootsNow(); }
        return l;
    }
    private List<AccessibilityNodeInfo> rootsNow() {
        List<AccessibilityNodeInfo> l = new ArrayList<>(); int tall = getResources().getDisplayMetrics().heightPixels;
        for (AccessibilityWindowInfo w : getWindows()) {
            Rect b = new Rect(); w.getBoundsInScreen(b);     // of the system only what covers the screen, such as the notifications
            if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION && !(w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM && b.height() > tall / 3)) continue;
            AccessibilityNodeInfo r = w.getRoot(); if (r != null) l.add(r);
        }
        return l;
    }

    private String name(String app) {
        try { PackageManager pm = getPackageManager(); return pm.getApplicationLabel(pm.getApplicationInfo(app, 0)).toString(); } catch (PackageManager.NameNotFoundException e) { return app; }
    }

    /** What is on the screen, with numbers. */
    private String screen() {
        seen.clear(); StringBuilder b = new StringBuilder();
        for (AccessibilityNodeInfo r : roots()) {
            String app = "" + r.getPackageName(); b.append("[").append(name(app)).append("]\n");
            if (hidden.matcher(app).find()) b.append("private: not shown\n"); else list(r, b);
        }
        return seen.isEmpty() && b.length() == 0 ? "nothing can be read here" : b.toString();
    }

    private static String label(AccessibilityNodeInfo n) {
        if (n.isPassword()) return "password";
        CharSequence t = n.getText(), d = n.getContentDescription(), h = n.getHintText();
        if (t != null && t.length() > 0 && !n.isShowingHintText()) return n.isEditable() && h != null && h.length() > 0 ? cut(h + ": " + t, 200) : cut("" + t, 200);
        return d != null && d.length() > 0 ? cut("" + d, 200) : h != null && h.length() > 0 ? cut("" + h, 200) : t != null ? cut("" + t, 200) : "";
    }

    private static void words(AccessibilityNodeInfo n, StringBuilder b) {
        if (b.length() > 200) return;
        b.append(label(n)).append(' ');
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) words(c, b); }
    }

    /** true: something with a name was written. */
    private boolean list(AccessibilityNodeInfo n, StringBuilder b) {
        if (!n.isVisibleToUser()) return false;
        String l = label(n); boolean mine = !l.isEmpty() || n.isEditable(), any = mine;
        if (mine) line(n, l, b);
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) any |= list(c, b); }
        if (!any && n.isClickable()) { String id = n.getViewIdResourceName(); line(n, "(no name" + (id == null ? "" : ", " + id.substring(id.indexOf('/') + 1)) + ")", b); any = true; }
        return any;
    }
    private void line(AccessibilityNodeInfo n, String l, StringBuilder b) {
        if (seen.size() >= LINES) return;
        seen.add(n);
        b.append(seen.size()).append(n.isEditable() ? " field " : n.isCheckable() ? n.isChecked() ? " on " : " off " : n.isClickable() ? " button " : " ").append(l).append('\n');
    }

    private byte[] picture() throws Exception {
        for (AccessibilityNodeInfo r : roots()) if (hidden.matcher("" + r.getPackageName()).find()) throw new Exception("this app is private: no picture");
        CompletableFuture<Bitmap> got = new CompletableFuture<>(); photo = true; NovaService.redraw(); SystemClock.sleep(300);
        takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult s) { Bitmap h = Bitmap.wrapHardwareBuffer(s.getHardwareBuffer(), s.getColorSpace()); got.complete(h == null ? null : h.copy(Bitmap.Config.ARGB_8888, false)); s.getHardwareBuffer().close(); }
            @Override public void onFailure(int code) { got.complete(null); }
        });
        Bitmap p; try { p = got.get(5, TimeUnit.SECONDS); } finally { photo = false; NovaService.redraw(); }
        if (p == null) throw new Exception("no picture of the screen");
        float k = Math.min(1, 1400f / Math.max(p.getWidth(), p.getHeight()));
        ByteArrayOutputStream o = new ByteArrayOutputStream(); Bitmap.createScaledBitmap(p, Math.round(p.getWidth() * k), Math.round(p.getHeight() * k), true).compress(Bitmap.CompressFormat.JPEG, 80, o);
        return o.toByteArray();
    }
}
