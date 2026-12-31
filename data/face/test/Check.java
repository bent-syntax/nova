package be.nova.face;

import be.nova.face.Face.S;
import java.util.Arrays;
import java.util.Scanner;
import java.util.concurrent.LinkedBlockingQueue;

/** The checks that need no phone. ..\face.py --test starts this and then plays the laptop. */
final class Check {
    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }

    static void face() {
        for (S from : S.values()) for (S to : S.values()) {   // every change is fluid: no number jumps between two pictures
            Face f = new Face(7); f.show(from); for (int i = 0; i < 200; i++) f.step(1 / 60f);
            f.show(to); float[] was = f.now.clone();
            for (int i = 0; i < 240; i++) {
                f.step(1 / 60f);
                for (int k = 0; k < Face.COUNT; k++) {
                    ok(Float.isFinite(f.now[k]), to + " number " + k);
                    float most = k >= Face.GREY || k == Face.SIZE ? .2f : k == Face.MOUTH_OPEN ? 26 : 30;
                    ok(Math.abs(f.now[k] - was[k]) <= most, from + " to " + to + " number " + k + " jumps " + (f.now[k] - was[k]));
                }
                was = f.now.clone();
            }
        }
        Face f = new Face(1); int closed = 0; boolean shut = false; for (int i = 0; i < 60 * 60; i++) { f.step(1 / 60f); if (f.lid < .4 && !shut) { closed++; shut = true; } if (f.lid > .9) shut = false; } ok(closed > 10 && closed < 40, "blinks a minute " + closed);
        f.show(S.SLEEPING); f.step(3); for (int i = 0; i < 300; i++) f.step(.03f); ok(f.now[Face.LIGHT] < .2 && f.now[Face.H] < 20, "asleep is dark");
        f.show(S.TALKING); for (int i = 0; i < 60; i++) { f.level(1); f.step(1 / 60f); } float loud = f.now[Face.MOUTH_OPEN]; for (int i = 0; i < 20; i++) { f.level(0); f.step(1 / 60f); } ok(loud > 50 && f.now[Face.MOUTH_OPEN] < 5, "the mouth follows the voice");
        Face g = new Face(3); for (int i = 0; i < 60; i++) g.step(1 / 60f); float most = 0, was = g.now[Face.DX];   // the eyes follow a face that jumps from left to right 10 times a second told, with noise on it
        for (int i = 0; i < 240; i++) { if (i % 6 == 0) g.look((i < 120 ? -.8f : .8f) + (i % 12 == 0 ? .01f : -.01f), 0, .2f, 0); g.step(1 / 60f); most = Math.max(most, Math.abs(g.now[Face.DX] - was)); was = g.now[Face.DX]; if (i == 119) { ok(g.now[Face.DX] < -120, "looks left " + g.now[Face.DX]); } if (i > 90 && i < 119) ok(Math.abs(g.now[Face.DX] + 145) < 25, "still"); }
        ok(g.now[Face.DX] > 120 && most < 20, "looks right, without a jump " + most); float still = g.now[Face.DX]; for (int i = 0; i < 60; i++) { if (i % 6 == 0) g.look(.8f + (i % 12 == 0 ? .012f : -.012f), .02f, .21f, 0); g.step(1 / 60f); ok(Math.abs(g.now[Face.DX] - still) < 2.5, "no jitter " + (g.now[Face.DX] - still)); }
        g.lost(); most = 0; was = g.now[Face.DX]; for (int i = 0; i < 80; i++) { g.step(1 / 60f); most = Math.max(most, Math.abs(g.now[Face.DX] - was)); was = g.now[Face.DX]; } ok(Math.abs(g.now[Face.DX]) < 25 && most < 12, "back to the middle, calmly " + g.now[Face.DX] + " " + most);
        for (S s : new S[]{S.IDLE, S.LISTENING, S.TALKING, S.ASKING, S.GAMING}) for (int c = 0; c < 8; c++) {   // to every corner, far and close: both eyes stay on the screen of the phone (1276 x 560), and the look is clear
            Face e = new Face(5); e.show(s); float x = c % 2 == 0 ? -1 : 1, y = c / 2 % 2 == 0 ? -1 : 1; for (int i = 0; i < 90; i++) { e.look(x, y, c < 4 ? .05f : .7f, 0); e.step(1 / 60f); }
            float[] v = e.now; for (int k = 0; k < 2; k++) { int at = k * Face.EYE; float ex = ((k == 0 ? 335 : 665) + v[at + Face.DX] - 500) * v[Face.SIZE] + v[Face.FACE_X], ey = (206 + v[at + Face.DY] - 280) * v[Face.SIZE] + v[Face.FACE_Y], w = v[at + Face.W] * v[Face.SIZE], h = v[at + Face.H] / 2 * v[Face.SIZE];
                ok(Math.abs(ex) + w < 630 && Math.abs(ey) + h < 285, s + " corner " + c + " eye " + ex + " " + ey + " " + w + " " + h);
                float brow = (k == 0 ? 69 : 77) + v[at + Face.BROW] + 10 + Math.abs(v[at + Face.BROW_SLANT]) / 2, top = (k == 0 ? 205 : 208) + v[at + Face.DY] - v[at + Face.H] / 2;
                ok(brow < top - 3 && Face.browTop(v, at) > -280, s + " corner " + c + " eyebrow above the eye and on the screen " + brow + " " + top + " " + Face.browTop(v, at)); }
            ok(v[Face.DX] * x > 90, s + " looks far enough " + v[Face.DX]);
        }
        for (float lean : new float[]{-25, 25}) for (float x : new float[]{-1, 0, 1}) { Face e = new Face(5); for (int i = 0; i < 90; i++) { e.look(x, 0, .2f, lean); e.step(1 / 60f); } float[] v = e.now; ok(v[Face.TILT] * lean > 0 && Math.abs(v[Face.TILT]) > 8 && (x != 0 || Math.abs(v[Face.TILT]) > 20), "leans along " + lean + " " + x + " " + v[Face.TILT]);
            for (int k = 0; k < 2; k++) { int at = k * Face.EYE; double turn = Math.toRadians(v[Face.TILT]); for (int c = 0; c < 4; c++) { double px = ((k == 0 ? 335 : 665) + v[at + Face.DX] - 500 + (c % 2 * 2 - 1) * v[at + Face.W]) * v[Face.SIZE], py = (206 + v[at + Face.DY] - 280 + (c / 2 * 2 - 1) * v[at + Face.H] / 2) * v[Face.SIZE], sx = px * Math.cos(turn) - py * Math.sin(turn) + v[Face.FACE_X], sy = px * Math.sin(turn) + py * Math.cos(turn) + v[Face.FACE_Y]; ok(Math.abs(sx) < 640 && Math.abs(sy) < 285, "leaning eye on the screen " + lean + " " + x + " " + sx + " " + sy); } } }
        Face h = new Face(8); h.show(S.SCROLLING); h.side = true; for (int i = 0; i < 120; i++) h.step(1 / 60f); float down = h.now[Face.DY], right = (665 + h.now[Face.DX] + h.now[Face.W] - 500) * h.now[Face.SIZE] + h.now[Face.FACE_X]; ok(right < 130 && down > 25, "beside the phone, eyes on it " + right + " " + down);
        h.swipe(); float least = down; for (int i = 0; i < 40; i++) { h.step(1 / 60f); least = Math.min(least, h.now[Face.DY]); } ok(least < down - 8, "a swipe flicks the eyes " + least); h.laugh(2); for (int i = 0; i < 60; i++) h.step(1 / 60f); ok(h.now[Face.H] < 90 && h.now[Face.MOUTH_OPEN] > 5, "laughs"); for (int i = 0; i < 150; i++) h.step(1 / 60f); ok(h.now[Face.H] > 120, "and scrolls on");
        Face n = new Face(6); for (int i = 0; i < 90; i++) { n.look(.2f, 0, .2f, 0); n.step(1 / 60f); } ok(n.now[Face.DX] > 50, "one step aside is seen " + n.now[Face.DX]);
        g.look(-1, 1, .6f, 0); g.show(S.SLEEPING); for (int i = 0; i < 40; i++) g.step(1 / 60f); ok(Math.abs(g.now[Face.DX]) < 12, "asleep it does not look"); g.show(S.IDLE); for (int i = 0; i < 120; i++) g.step(1 / 60f); ok(!g.follows(), "silence means gone");
        for (S s : new S[]{S.LISTENING, S.THINKING, S.BUSY, S.TALKING, S.ASKING, S.UNCLEAR}) {   // in gaming mode: tough, and still another face than without
            Face a = new Face(4), b = new Face(4); a.gaming = true; a.show(s); b.show(s);
            for (int i = 0; i < 240; i++) {
                a.step(1 / 60f); b.step(1 / 60f); if (i < 90) continue; float[] v = a.now;
                for (int k = 0; k < 2; k++) { int at = k * Face.EYE; ok((k == 0 ? 69 : 77) + v[at + Face.BROW] + 10 + Math.abs(v[at + Face.BROW_SLANT]) / 2 < (k == 0 ? 205 : 208) + v[at + Face.DY] - v[at + Face.H] / 2 - 3, "gaming " + s + " eyebrow " + k); }
                ok(v[Face.SLANT] > 30 && v[Face.H] < b.now[Face.H] * .8, "gaming " + s + " looks tough");
            }
        }
        ok(new java.util.HashSet<>(Arrays.asList(Arrays.stream(S.values()).map(s -> s.id).toArray())).size() == 19, "19 states");
    }

    static void mood() {
        Mood m = new Mood(); ok(m.shown(1) == S.IDLE, "start");
        m.show(S.BUSY, "x", 0, null, 1); ok(m.shown(99) == S.BUSY && m.text(S.BUSY).equals("x"), "lasts");
        m.show(S.NOTIFY, "print", 0, null, 100); ok(m.shown(101) == S.NOTIFY && m.text(S.NOTIFY).equals("print") && m.shown(108) == S.BUSY && m.text(S.BUSY).equals("x"), "back to work after a notification");
        m.show(S.DONE, "", 0, null, 110); ok(m.shown(111) == S.DONE && m.shown(115) == S.IDLE, "done, then calm");
        m.show(S.DONE, "", 0, S.GAMING, 110); ok(m.shown(115) == S.GAMING, "done, then back to the game"); m.show(S.IDLE, "", 0, null, 115);
        m.battery = 10; ok(m.shown(116) == S.BATTERY, "battery"); m.charging = true; ok(m.shown(116) == S.IDLE, "charging"); m.hour = 23; ok(m.shown(116) == S.SLEEPY, "late");
        ok(m.shown(500) != S.OFFLINE, "never had a laptop"); m.expected = m.linked = true; m.shown(500); m.linked = false; ok(m.shown(514) == S.SLEEPY && m.shown(516) == S.OFFLINE, "laptop gone");
        m.show(S.SLEEPING, "", 0, null, 517); ok(m.shown(999) == S.SLEEPING, "stays dark"); m.linked = true;
        m.test(S.MUSIC, "", 1000); ok(m.shown(1059) == S.MUSIC && m.shown(1061) == S.SLEEPING, "a test ends"); m.test(S.MUSIC, "", 1000); m.show(S.ASKING, "?", 0, null, 1001); ok(m.shown(1002) == S.ASKING, "the laptop goes first");
    }

    public static void main(String[] a) throws Exception {
        face(); mood();
        ok(Link.allowed(java.net.InetAddress.getByName("100.64.0.1")) && Link.allowed(java.net.InetAddress.getByName("100.127.255.1")) && Link.allowed(java.net.InetAddress.getByName("127.0.0.1")), "Tailscale and USB");
        for (String s : new String[]{"192.168.1.5", "100.63.1.1", "100.128.0.1", "10.0.0.1", "8.8.8.8"}) ok(!Link.allowed(java.net.InetAddress.getByName(s)), s);
        System.out.println("face ok");
        LinkedBlockingQueue<String> q = new LinkedBlockingQueue<>(); String[] token = {""};
        Link l = new Link(new Link.Owner() {
            public String token() { return token[0]; } public void paired(String t) { token[0] = t; } public void message(String s) { q.add(s); } public void stays(boolean h) { q.add("stays " + h); } public void sound(byte[] b) { q.add("sound " + b.length); } public void films(boolean h) { q.add("films " + h); }
        });
        System.out.println(l.start(0)); Scanner in = new Scanner(System.in);
        while (in.hasNextLine()) switch (in.nextLine()) {
            case "pair": System.out.println(l.pair()); break;
            case "wait": String s = q.poll(9, java.util.concurrent.TimeUnit.SECONDS); System.out.println(s == null ? "nothing" : s.chars().allMatch(c -> c < 128) ? s : "not ascii"); break;
            case "sense": byte[] p = new byte[100010], m = new byte[2569]; Arrays.fill(p, (byte) 5); Arrays.fill(m, (byte) 7); p[0] = 1; m[0] = 2; for (int i = 1; i < 9; i++) p[i] = m[i] = 0; p[9] = 3; l.send(p, 1); l.send(m, 60); System.out.println(l.send("{\"senses\":{\"camera\":false,\"mic\":true}}")); break;
            case "film": byte[] h = new byte[70010]; Arrays.fill(h, (byte) 8); h[0] = 3; for (int i = 1; i < 9; i++) h[i] = 0; h[9] = 2; System.out.println(l.send(h, 8)); break;
            case "say": System.out.println(l.send("{\"answer\":\"yes\",\"id\":\"7\"}")); break;
        }
        System.exit(0);
    }
}
