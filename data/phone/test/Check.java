package be.nova.phone;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** The parts without Android, on the PC. Run with test/check.sh. */
public class Check {
    static int done;
    static void ok(boolean b, String what) { if (!b) throw new AssertionError(what); done++; }

    static final Random R = new Random(1);
    static short[] sound(double level) { short[] f = new short[1280]; for (int i = 0; i < f.length; i++) f[i] = (short) (R.nextGaussian() * level); return f; }

    /** Steps until the sentence ends: pairs of level and number of steps. */
    static String run(Endpoint e, double... plan) {
        int n = 0;
        for (int i = 0; i < plan.length; i += 2) for (int k = 0; k < plan[i + 1]; k++) { n++; int r = e.step(sound(plan[i])); if (r != Endpoint.GO) return (r == Endpoint.DONE ? "done " : "nothing ") + n; }
        return "going " + n;
    }

    static void endpoint() {
        for (double room : new double[]{5, 40, 300}) {
            Endpoint e = new Endpoint(); for (int i = 0; i < 50; i++) e.learn(sound(room));
            List<short[]> before = new ArrayList<>(); before.add(sound(room)); before.add(sound(room * 12 + 200));
            e.start(4000, before, 3); ok(run(e, room, 100).equals("nothing 53"), "only the wake word, room " + room);
            e.start(4000, before, 3); ok(run(e, room, 20, room * 12 + 200, 20, room, 10, room * 12 + 200, 5, room, 50).equals("done 70"), "a pause of 0.8 s does not end it, 1.2 s does, room " + room);
            e.start(4000, before, 3); ok(run(e, room * 4 + 120, 20, room, 50).equals("done 35"), "softer than the wake word, room " + room);
            e.start(4000, before, 3); double[] long1 = new double[200]; for (int i = 0; i < 200; i += 4) { long1[i] = room * 12 + 200; long1[i + 1] = 9; long1[i + 2] = room; long1[i + 3] = 1; }
            e.start(4000, before, 3); ok(run(e, long1).equals("done 354"), "at most 28 s of speech");
        }
        Endpoint e = new Endpoint(); for (int i = 0; i < 50; i++) e.learn(sound(20));
        e.start(4000, Collections.emptyList(), 3); int n = Integer.parseInt(run(e, 200, 400).substring(5)); ok(n > 100 && n < 250, "a fan that starts is not speech for long: " + n);
    }

    /** Writes down what Brain asks for. */
    static class Fake extends Brain {
        List<String> log = new ArrayList<>(); int id; long t = 100000; byte[] pcm; long saved;
        Fake() { super(10); }
        void wake(int i) { id = i; log.add("wake"); }
        void say(byte[] b, boolean w, int i) { id = i; pcm = b; log.add("say" + (w ? 1 : 0)); }
        void play(Event e, int i) { id = i; log.add("play " + e.text); }
        void silence() { log.add("silence"); } void halt() { log.add("halt"); } void cue() { log.add("cue"); }
        void ring() { log.add("ring"); } void unring() { log.add("unring"); } void missed(Event e) { log.add("missed " + e.text); }
        void save(long n) { saved = n; } void changed() {}
        void run(double level, int steps) { for (int i = 0; i < steps; i++) step(sound(level), false, false, t += 80); }
        void word() { step(sound(500), true, false, t += 80); }
        void busy() { step(null, false, true, t += 80); }
        void ev(long n, String kind, String text) { event(new Event(n, kind, text, "", new byte[0])); }
        void is(String what, String... l) { ok(log.equals(Arrays.asList(l)), what + ": " + log); log.clear(); }
        void in(S s, boolean call) { ok(state() == s && inCall() == call, "expected " + s + " " + call + ", is " + state() + " " + inCall()); }
    }

    static Fake quiet() { Fake b = new Fake(); b.run(10, 40); return b; }

    static void brain() {
        Fake b = quiet(); b.word(); b.is("wake", "wake"); b.in(Brain.S.IDLE, false);
        b.run(500, 10); b.go(b.id, false); b.is("the PC answers: nothing"); b.run(10, 60); b.is("still nothing"); b.in(Brain.S.IDLE, false);

        b = quiet(); b.word(); b.go(b.id, true); b.is("go", "wake", "cue"); b.in(Brain.S.LISTEN, false);
        b.run(500, 20); b.run(10, 20); b.is("sentence", "say1"); b.in(Brain.S.THINK, false);
        ok(b.pcm.length == (25 + 20 + 15) * 2560, "2 s before the wake word are sent too: " + b.pcm.length / 2560);
        b.ev(20, "say", "hoi"); b.ev(20, "say", "hoi"); b.ev(5, "say", "oud"); b.run(10, 2); b.is("once", "play hoi"); ok(b.saved == 20, "remembered");
        b.word(); b.run(10, 5); b.is("deaf while it talks"); b.played(b.id - 1); b.in(Brain.S.PLAY, false); b.played(b.id); b.in(Brain.S.IDLE, false); b.is("end");

        b = quiet(); b.word(); b.run(500, 5); b.run(10, 16); b.is("over before the PC says go", "wake"); b.go(b.id, true); b.is("then at once", "cue", "say1"); b.ev(20, "none", ""); b.run(10, 1); b.in(Brain.S.IDLE, false); b.is("none");
        b = quiet(); b.word(); b.run(10, 16); b.go(b.id, true); b.run(300, 2); b.run(10, 25); b.is("its own beep is not speech", "wake", "cue"); b.run(500, 9); b.run(10, 16); b.is("the sentence after the beep", "say1");
        b = quiet(); b.word(); int old = b.id; b.dial(); b.go(old, false); b.in(Brain.S.LISTEN, true); b.is("a late no does not end a call", "wake");
        b = quiet(); b.word(); b.go(b.id, true); b.run(10, 60); b.is("only the wake word", "wake", "cue", "say1");
        b.said(b.id, false); b.in(Brain.S.IDLE, false);
        b = quiet(); b.word(); b.go(b.id, false); b.run(10, 3); b.word(); b.is("a second hit on the same word", "wake"); b.run(10, 40); b.word(); b.is("later again", "wake");

        b = quiet(); b.ev(20, "ask", "Zal ik?"); b.run(10, 1); b.is("ask", "play Zal ik?"); b.played(b.id); b.in(Brain.S.LISTEN, false); b.run(10, 5); b.run(500, 5); b.run(10, 20); b.is("reply", "say0");
        b = quiet(); b.ev(20, "ask", "Zal ik?"); b.run(10, 1); b.played(b.id); b.run(10, 120); b.in(Brain.S.IDLE, false); b.is("no reply", "play Zal ik?");

        b = quiet(); b.ev(20, "call", "print klaar"); b.run(10, 1); b.in(Brain.S.RING, false); b.is("ring", "ring"); b.word(); b.run(10, 510); b.is("missed", "unring", "missed print klaar"); b.in(Brain.S.IDLE, false);
        b = quiet(); b.ev(20, "call", "x"); b.run(10, 1); b.decline(); b.in(Brain.S.IDLE, false); b.is("declined", "ring", "unring");
        b = quiet(); b.ev(20, "call", "x"); b.run(10, 1); b.answer(); b.is("answer", "ring", "unring", "play x"); b.in(Brain.S.PLAY, true); b.played(b.id); b.in(Brain.S.LISTEN, true);
        b.word(); b.run(500, 10); b.run(10, 20); b.is("no wake word needed", "say0"); b.ev(21, "say", "y"); b.run(10, 1); b.played(b.id); b.in(Brain.S.LISTEN, true);
        b.run(10, 5); b.run(500, 5); b.ev(22, "say", "laat"); b.run(500, 5); b.is("does not talk through the user", "play y"); b.run(10, 20); b.is("after the sentence", "say0", "play laat"); b.played(b.id);
        b.run(10, 700); b.in(Brain.S.LISTEN, true); b.run(10, 60); b.in(Brain.S.IDLE, false); b.is("60 s without speech");
        b.dial(); b.run(10, 500); b.run(500, 50); b.run(10, 16); b.is("a full sentence after 40 s of silence", "say0"); ok(b.pcm.length >= 65 * 2560, "not cut off: " + b.pcm.length / 2560); b.stop(); b.log.clear();
        b.dial(); b.in(Brain.S.LISTEN, true); b.ev(23, "bye", "Tot straks."); b.run(10, 1); b.played(b.id); b.in(Brain.S.IDLE, false); b.is("bye", "play Tot straks.");
        b.dial(); b.run(500, 9); b.run(10, 16); b.said(b.id, false); b.in(Brain.S.LISTEN, true); b.stop(); b.in(Brain.S.IDLE, false); b.is("hang up", "say0", "silence");
        b.dial(); b.run(500, 9); b.run(10, 16); b.stop(); b.is("stop while thinking", "say0", "silence", "halt");

        b = quiet(); b.ev(20, "call", "x"); b.run(10, 1); b.busy(); b.is("a normal call wins", "ring", "unring", "missed x"); b.ev(21, "call", "z"); b.busy(); b.is("no ringing during one", "missed z"); b.in(Brain.S.IDLE, false);
        b = quiet(); b.dial(); b.busy(); b.in(Brain.S.IDLE, false); b.ev(20, "vreemd", "x"); b.run(10, 2); b.in(Brain.S.IDLE, false); b.is("unknown kind");
    }

    static void wake(Path root, Path bin) throws Exception {
        try (Wake w = new Wake(Files.readAllBytes(root.resolve("assets/melspectrogram.onnx")), Files.readAllBytes(root.resolve("assets/embedding_model.onnx")), Files.readAllBytes(bin))) {
            byte[] raw = Files.readAllBytes(root.resolve("test/wake_test.raw"));
            List<Float> want = new ArrayList<>();
            for (String l : Files.readAllLines(root.resolve("test/wake_expected.csv"))) try { want.add(Float.parseFloat(l.substring(l.lastIndexOf(',') + 1).trim())); } catch (NumberFormatException e) { /* header */ }
            double worst = 0; int hits = 0, wrong = 0; long t = System.nanoTime(); boolean was = false;
            int n = Math.min(want.size(), raw.length / 2560);
            for (int s = 0; s < n; s++) {
                short[] f = new short[1280]; for (int i = 0; i < 1280; i++) f[i] = (short) (raw[(s * 1280 + i) * 2] & 255 | raw[(s * 1280 + i) * 2 + 1] << 8);
                float p = w.step(f); boolean hit = p >= w.head.threshold;
                if (s < 27) continue;                      // before that the start values of openWakeWord (random) still count
                worst = Math.max(worst, Math.abs(p - want.get(s))); if (hit != want.get(s) >= w.head.threshold) wrong++;
                if (hit && !was) hits++; was = hit;
            }
            System.out.printf("wake: %d steps, %d hits, largest difference %.5f, %.2f ms per 80 ms%n", n, hits, worst, (System.nanoTime() - t) / 1e6 / n);
            ok(n > 27 && worst < .02 && wrong == 0, "wake_expected.csv");
        }
    }

    public static void main(String[] a) throws Exception {
        endpoint(); brain();
        Path root = Path.of(a[0]), bin = a.length > 1 ? Path.of(a[1]) : root.resolve("assets/wake.bin");
        if (Files.exists(bin) && Files.exists(root.resolve("test/wake_expected.csv"))) wake(root, bin); else System.out.println("wake: no wake.bin or test files yet, skipped");
        System.out.println("ok, " + done + " checks");
    }
}
