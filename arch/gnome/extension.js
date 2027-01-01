// What GNOME lets no other program do: the list of windows, moving them, and a picture of the screens. The answers are the same as those of KWIN_JOB in linux.ratel.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Shell from 'gi://Shell';
import Meta from 'gi://Meta';
import St from 'gi://St';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';

const FACE = `<node><interface name="be.nova.Desk">
<method name="Do"><arg type="s" direction="in"/><arg type="s" direction="out"/></method>
<method name="Shot"><arg type="s" direction="in"/></method>
<method name="Copied"><arg type="s" direction="out"/></method></interface></node>`;
const TYPES = [Meta.WindowType.NORMAL, Meta.WindowType.DIALOG, Meta.WindowType.MODAL_DIALOG];

export default class Nova extends Extension {
    enable() {
        this.bus = Gio.DBusExportedObject.wrapJSObject(FACE, this);
        this.bus.export(Gio.DBus.session, '/be/nova/Desk');
        this.name = Gio.bus_own_name(Gio.BusType.SESSION, 'be.nova.Desk', Gio.BusNameOwnerFlags.NONE, null, null, null);
    }
    disable() {
        Gio.bus_unown_name(this.name);
        this.bus.unexport();
        this.bus = null;
    }
    Do(text) {
        const job = JSON.parse(text), d = global.display;
        const all = global.get_window_actors().map(a => a.meta_window).filter(w => TYPES.includes(w.get_window_type()));
        const w = all.find(x => x.get_id() === job.id), now = global.get_current_time();
        if (job.what === 'copy') St.Clipboard.get_default().set_text(St.ClipboardType.CLIPBOARD, job.text);
        if (w) {
            if (['focus', 'maximize', 'restore'].includes(job.what)) Main.overview.hide();      // else it stays in front of the window
            const full = on => w.maximize.length ? (on ? w.maximize(3) : w.unmaximize(3)) : (on ? w.maximize() : w.unmaximize());
            if (job.what === 'focus') w.activate(now);
            else if (job.what === 'close') w.delete(now);
            else if (job.what === 'minimize') w.minimize();
            else if (job.what === 'maximize') { w.activate(now); full(true); }
            else if (job.what === 'restore') { w.unminimize(); full(false); w.activate(now); }
            else if (job.what === 'place') { full(false); w.move_resize_frame(true, job.x, job.y, job.w || w.get_frame_rect().width, job.h || w.get_frame_rect().height); }
        }
        const screens = [];
        const names = global.backend.get_monitor_manager().get_logical_monitors?.().map(m => m.get_monitors()[0].get_connector()) ?? [];
        for (let i = 0; i < d.get_n_monitors(); i++) {
            const r = d.get_monitor_geometry(i);
            screens.push({name: names[i] ?? `screen-${i}`, x: r.x, y: r.y, w: r.width, h: r.height, main: i === d.get_primary_monitor()});
        }
        return JSON.stringify({screens, windows: all.map(x => {
            const r = x.get_frame_rect();
            return {id: x.get_id(), title: x.get_title() ?? '', class: x.get_wm_class() ?? '', pid: x.get_pid(), x: r.x, y: r.y, w: r.width, h: r.height, front: x.has_focus()};
        })});
    }
    CopiedAsync(_, call) {
        St.Clipboard.get_default().get_text(St.ClipboardType.CLIPBOARD, (c, text) => call.return_value(new GLib.Variant('(s)', [text ?? ''])));
    }
    // The whole desktop as PNG in this file, which only the user can read.
    async ShotAsync([file], call) {
        try {
            const out = Gio.File.new_for_path(file).replace(null, false, Gio.FileCreateFlags.PRIVATE, null);
            await new Promise((yes, no) => {
                const s = new Shell.Screenshot();
                s.screenshot(false, out, (o, r) => { try { yes(s.screenshot_finish(r)); } catch (e) { no(e); } });
            });
            out.close(null);
            call.return_value(null);
        } catch (e) {
            call.return_dbus_error('be.nova.Error', `${e}`);
        }
    }
}
