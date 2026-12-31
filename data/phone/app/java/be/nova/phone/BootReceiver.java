package be.nova.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a restart of the phone or an update of the app. Android does not let an app open the microphone from the background, so the user has to tap. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (Reminders.OK.equals(i.getAction())) { Reminders.ok(c); return; }
        if (Reminders.SHOW.equals(i.getAction())) { Reminders.note(c, true); return; }
        NovaService.channels(c); Reminders.note(c, true);
        if (NovaService.me == null && Net.prefs(c).getBoolean("on", false)) NovaService.askTap(c);
    }
}
