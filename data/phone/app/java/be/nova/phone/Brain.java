package be.nova.phone;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The conversation, without Android, so that it can be tested on a PC. step() comes every 80 ms with the sound of the microphone.
 * The abstract methods must return at once; what takes time comes back as go(), said() or played() with the same id. Every method may be called from any thread.
 */
abstract class Brain {
    enum S { IDLE, LISTEN, THINK, PLAY, RING }

    static final class Event {
        final long n; final String kind, text, heard; final byte[] wav;
        Event(long n, String kind, String text, String heard, byte[] wav) { this.n = n; this.kind = kind; this.text = text; this.heard = heard; this.wav = wav; }
    }

    static final int PRE = 25;                            // steps kept from before the wake word: 2 s
    static final int REST = 4000, REPLY = 8000, CALL = 60000, RING = 40000, THINK = 120000, AGAIN = 2500;

    private final ArrayDeque<Event> todo = new ArrayDeque<>();
    private final List<short[]> rec = new ArrayList<>();
    private final Endpoint ear = new Endpoint();
    private S s = S.IDLE;
    private boolean call, woke, may, full, was;           // woke: this sentence began with the wake word; may: the PC let us answer; full: the sentence is over
    private Event cur;
    private long now, since, wokeAt = -AGAIN, last;
    private int id;

    Brain(long last) { this.last = last; }

    abstract void wake(int id);                           // ask the PC who answers -> go()
    abstract void say(byte[] pcm, boolean woke, int id);  // -> said()
    abstract void play(Event e, int id);                  // -> played()
    abstract void silence();                              // stop playing
    abstract void halt();                                 // tell the PC to stop
    abstract void cue();                                  // a soft sign: I am listening
    abstract void ring();
    abstract void unring();
    abstract void missed(Event e);                        // show it, it could not be said
    abstract void save(long n);
    abstract void changed();

    synchronized S state() { return s == S.LISTEN && !may ? S.IDLE : s; }   // nothing on the screen before the PC agrees
    synchronized boolean asks() { return cur != null && cur.kind.equals("ask"); }
    synchronized boolean inCall() { return call; }
    synchronized long last() { return last; }

    /** sound: 1280 samples or null; wake: the wake word is in it; busy: a normal phone call is going on. */
    synchronized void step(short[] sound, boolean wake, boolean busy, long t) {
        now = t;
        if (busy) { giveWay(); return; }
        boolean edge = wake && !was; was = wake;
        if (sound != null && s != S.PLAY && s != S.RING) hear(sound, edge);
        long d = now - since;
        if (s == S.RING && d > RING) { unring(); missed(cur); idle(); }
        else if (s == S.THINK && d > THINK) next();       // the answer can still come and is then said as usual
        else if (s == S.PLAY && d > 180000) { silence(); played(id); }
        else if (s == S.LISTEN && d > 100000) idle();     // no sound from the microphone
        if (!todo.isEmpty() && s != S.PLAY && s != S.RING && !(s == S.LISTEN && (woke || ear.started))) handle(todo.poll());
    }

    private void hear(short[] f, boolean edge) {
        if (s == S.LISTEN) {
            if (full) return;
            rec.add(f);
            int r = ear.step(f);
            if (!woke && !ear.started && rec.size() > PRE) rec.remove(0);
            if (r == Endpoint.GO) return;
            if (r == Endpoint.NOTHING && !woke) { idle(); return; }
            full = true; send();                          // after only the wake word too: the PC hears better what a soft voice said
            return;
        }
        ear.learn(f); rec.add(f);
        if (rec.size() > PRE) rec.remove(0);
        if (!edge || call || now - wokeAt < AGAIN) return;
        wokeAt = now; woke = true; may = full = false;
        ear.start(REST, rec, 3); enter(S.LISTEN); wake(++id);
    }

    synchronized void go(int i, boolean ok) {
        if (i != id || s != S.LISTEN) return;
        if (!ok) { idle(); return; }
        may = true; ear.ignore(6); cue(); changed(); send();
    }

    /** As 16-bit sound, little end first. */
    static byte[] bytes(List<short[]> rec) {
        byte[] b = new byte[rec.size() * rec.get(0).length * 2]; int k = 0;
        for (short[] f : rec) for (short x : f) { b[k++] = (byte) x; b[k++] = (byte) (x >> 8); }
        return b;
    }

    private void send() {
        if (!full || !may) return;
        byte[] b = bytes(rec);
        rec.clear(); enter(S.THINK); say(b, woke, ++id);
    }

    synchronized void said(int i, boolean ok) { if (i == id && s == S.THINK && !ok) next(); }

    /** From the PC, in order. An event that was seen before is skipped. */
    synchronized void event(Event e) {
        if (e.n <= last) return;
        last = e.n; save(last); todo.add(e);              // saved first: after a crash nothing is said twice
    }

    private void handle(Event e) {
        if (e.kind.equals("none")) { if (s == S.THINK) next(); return; }
        if (e.kind.equals("call") && !call) { cur = e; enter(S.RING); ring(); return; }
        if (e.kind.equals("say") || e.kind.equals("ask") || e.kind.equals("bye") || e.kind.equals("call")) talk(e);
    }

    private void talk(Event e) { cur = e; enter(S.PLAY); play(e, ++id); }

    synchronized void played(int i) {
        if (i != id || s != S.PLAY) return;
        if (cur.kind.equals("bye")) idle();
        else if (call || cur.kind.equals("ask")) listen();
        else idle();
    }

    private void next() { if (call) listen(); else idle(); }

    private void listen() { id++; rec.clear(); woke = full = false; may = true; ear.start(call ? CALL : REPLY, rec, 3); enter(S.LISTEN); }

    private void idle() { call = false; rec.clear(); enter(S.IDLE); }

    private void enter(S x) { s = x; since = now; changed(); }

    synchronized void answer() { if (s == S.RING) { unring(); call = true; talk(cur); } }

    synchronized void decline() { if (s == S.RING) { unring(); idle(); } }

    /** The user calls Nova. */
    synchronized void dial() {
        if (s == S.RING) { answer(); return; }
        if (call) return;
        call = true;
        if (s == S.PLAY) changed(); else listen();
    }

    /** Hang up, or stop the answer. */
    synchronized void stop() {
        if (s == S.RING) { decline(); return; }
        boolean tell = s == S.THINK || s == S.PLAY;
        id++; silence(); todo.removeIf(e -> !e.kind.equals("call")); idle();
        if (tell) halt();
    }

    private void giveWay() {
        was = false;
        if (s == S.RING) { unring(); missed(cur); }
        if (s == S.PLAY) { silence(); missed(cur); }
        if (s != S.IDLE || call) { id++; idle(); }
        for (Event e; (e = todo.poll()) != null; ) if (!e.text.isEmpty()) missed(e);
    }
}
