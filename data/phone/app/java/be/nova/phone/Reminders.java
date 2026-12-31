package be.nova.phone;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Log;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/** Reminders of Nova: they stay until the user taps OK. Kept in the settings, so they are there again after a restart. */
final class Reminders {
    static final String OK = "remind_ok", SHOW = "remind_show";
    private static final int NOTE = 5;

    private static JSONObject read(Context c, String name) {
        try { return new JSONObject(Net.prefs(c).getString(name, "{}")); } catch (JSONException e) { return new JSONObject(); }
    }

    static synchronized boolean any(Context c) { return read(c, "remind").length() > 0; }

    /** All open ones under each other. */
    static synchronized String text(Context c) {
        JSONObject o = read(c, "remind"); StringBuilder b = new StringBuilder();
        for (Iterator<String> i = o.keys(); i.hasNext(); ) { if (b.length() > 0) b.append("\n\n"); b.append(o.optString(i.next())); }
        return b.toString();
    }

    /** From the PC. It sends one again after a restart when it did not hear about the OK: then only tell it. */
    static synchronized void add(NovaService s, String id, String text) {
        if (id.isEmpty() || text.isEmpty()) return;
        if (Net.prefs(s).getStringSet("reminded", Set.of()).contains(id)) { tell(s, id); return; }
        JSONObject o = read(s, "remind"); boolean fresh = !o.has(id);
        try { o.put(id, text); } catch (JSONException e) { return; }
        Net.prefs(s).edit().putString("remind", o.toString()).commit();
        note(s, !fresh);
    }

    static synchronized void ok(Context c) {
        JSONObject o = read(c, "remind"); Set<String> done = new LinkedHashSet<>(Net.prefs(c).getStringSet("reminded", Set.of()));
        for (Iterator<String> i = o.keys(); i.hasNext(); ) { String id = i.next(); done.add(id); tell(c, id); }
        while (done.size() > 100) done.remove(done.iterator().next());
        SharedPreferences.Editor e = Net.prefs(c).edit(); e.remove("remind").putStringSet("reminded", done).commit();
        c.getSystemService(NotificationManager.class).cancel(NOTE);
    }

    private static void tell(Context c, String id) {
        String at = Net.prefs(c).getString("address", Net.DEFAULT);
        new Thread(() -> { try { Net.post(c, at, "/ok?id=" + id, new byte[0], 8000); } catch (Exception e) { Log.w(NovaService.TAG, "ok: " + e); } }).start();
    }

    /** The notification also opens the full screen when the phone is locked. Swiped away: it comes back. */
    static void note(Context c, boolean silent) {
        if (!any(c)) return;
        String t = text(c);
        PendingIntent open = PendingIntent.getActivity(c, 6, screen(c), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, "remind").setSmallIcon(R.drawable.note).setColor(0xFFC084FC).setContentTitle("Nova").setContentText(t).setStyle(new Notification.BigTextStyle().bigText(t))
            .setCategory(Notification.CATEGORY_ALARM).setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(true).setOnlyAlertOnce(silent).setContentIntent(open).setFullScreenIntent(open, true).setDeleteIntent(to(c, SHOW))
            .addAction(new Notification.Action.Builder(null, "OK", to(c, OK)).build()).build();
        c.getSystemService(NotificationManager.class).notify(NOTE, n);
    }

    private static PendingIntent to(Context c, String what) { return PendingIntent.getBroadcast(c, 0, new Intent(c, BootReceiver.class).setAction(what), PendingIntent.FLAG_IMMUTABLE); }

    private static Intent screen(Context c) { return new Intent(c, RemindActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); }

    /** Puts it on the screen while the phone is in use. Android only allows that with "over other apps". */
    static void front(Context c) {
        if (RemindActivity.seen || !any(c) || !Settings.canDrawOverlays(c)) return;
        try { c.startActivity(screen(c)); } catch (RuntimeException e) { Log.w(NovaService.TAG, "reminder: " + e); }
    }
}
