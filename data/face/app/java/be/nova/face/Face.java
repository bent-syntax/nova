package be.nova.face;

import java.util.Random;

/**
 * The face as numbers: every state gives a target for each number, and springs carry the numbers there. So any state flows into any other one.
 * No Android in here. Sizes are those of the approved example: a field of 1000 x 560.
 */
final class Face {
    /** id: the name the laptop uses; label: in the test menu; seconds: how long it lasts by itself, 0 = until the next one. */
    enum S {
        IDLE("idle", "Rust", 0), WAKING("waking", "Wakker worden", 3), LISTENING("listening", "Luisteren", 0), THINKING("thinking", "Nadenken", 0),
        BUSY("busy", "Bezig", 0), TALKING("talking", "Praten", 0), DONE("done", "Klaar", 4), UNCLEAR("unclear", "Niet begrepen", 5),
        ASKING("asking", "Toestemming vragen", 0), ERROR("error", "Fout", 8), HAPPY("happy", "Blij", 4), NOTIFY("notify", "Melding", 7),
        MUSIC("music", "Muziek", 0), GAMING("gaming", "Gaming mode", 0), SLEEPY("sleepy", "Slaperig", 0), SLEEPING("sleeping", "Slapen", 0),
        BATTERY("battery", "Batterij bijna leeg", 0), SCROLLING("scrolling", "Op de gsm", 0), OFFLINE("offline", "Geen verbinding", 0);

        final String id, label; final float seconds;
        S(String id, String label, float seconds) { this.id = id; this.label = label; this.seconds = seconds; }
        static S of(String id) { for (S s : values()) if (s.id.equals(id)) return s; return null; }
    }

    // One eye. DX, DY: moved from its place; W: half the width; H: height; R: rounding at the top; A: how high the hollow arch at the bottom goes;
    // BEND: the middle hangs lower (closed eye); SLANT: the inner top corner hangs lower; ROT: degrees; SOFT: rounded outline;
    // BROW: the eyebrow lower; BROW_SLANT: its inner end lower
    static final int DX = 0, DY = 1, W = 2, H = 3, R = 4, A = 5, BEND = 6, SLANT = 7, ROT = 8, SOFT = 9, BROW = 10, BROW_SLANT = 11, EYE = 12;
    static final int RIGHT = EYE;   // the numbers of the right eye come after those of the left one
    static final int MOUTH_X = 24, MOUTH_Y = 25, MOUTH_W = 26, MOUTH_D = 27, MOUTH_OPEN = 28, MOUTH_SKEW = 29,
        FACE_X = 30, FACE_Y = 31, SIZE = 32, TILT = 33, GREY = 34, LIGHT = 35, BLINKS = 36, BORDER = 37, CLOCK = 38, CHECK = 39, QUESTION = 40, BELL = 41, WIFI = 42, COUNT = 43;

    final float[] now = new float[COUNT];
    private final float[] to = new float[COUNT], speed = new float[COUNT];
    private final Random random;
    private S state = S.IDLE;
    private double t, since;                       // seconds: running time, and since this state began
    private double blinkAt = 1.5, lookAt = 2.5;
    private float lookX, lookY;
    private float aimX, aimY, aimNear, aimTilt, gazeX, gazeY, gazeNear, gazeTilt; private double seenAt = -9;   // where the face of the user is, and the calm way of the eyes to it
    private float voice = -1; private double voiceAt = -9;
    /** Open 1 .. closed 0. Not through the springs: a blink takes 0.18 s. */
    float lid = 1;
    /** The caption or the question takes room below the face. */
    boolean caption;
    float bpm = 100;
    /** Gaming mode is on: every other state gets the tough look too. */
    boolean gaming;
    /** The little phone is in view on the right: the face makes room for it. */
    boolean side;
    private double swipedAt = -9, laughUntil = -9;
    void swipe() { swipedAt = t; }
    void laugh(double seconds) { laughUntil = t + seconds; }

    Face(long seed) { random = new Random(seed); target(); System.arraycopy(to, 0, now, 0, COUNT); }

    S state() { return state; }
    double age() { return t - since; }

    void show(S s) {
        state = s; since = t;
        if (s == S.WAKING) { target(); for (int i = 0; i < COUNT; i++) if (i % EYE == H && i < 2 * EYE) { now[i] = Math.min(now[i], 10); speed[i] = 0; } blinkAt = t + 2.2; }
    }

    /** How loud the voice is now, 0..1. Without it the mouth makes its own movement. */
    void level(float v) { voice = Math.max(0, Math.min(1, v)); voiceAt = t; }

    /** Where the user's face is: x -1 left .. 1 right and y -1 up .. 1 down on this screen, near 0 far .. 1 close, tilt how far the head leans, in degrees, clockwise on this screen. A small change is only measuring noise and moves nothing. */
    void look(float x, float y, float near, float tilt) {
        x = Math.max(-1, Math.min(1, x)); y = Math.max(-1, Math.min(1, y)); near = Math.max(0, Math.min(1, near));
        if (!follows() || Math.abs(x - aimX) > .025f || Math.abs(y - aimY) > .04f) { aimX = x; aimY = y; }
        if (!follows() || Math.abs(near - aimNear) > .02f) aimNear = near;
        tilt = Math.max(-28, Math.min(28, Math.abs(tilt) < 4 ? 0 : tilt)); if (!follows() || Math.abs(tilt - aimTilt) > 1.5f) aimTilt = tilt;   // nobody holds the head quite straight
        seenAt = t;
    }
    /** The face is gone: back to the middle, and a moment later the ordinary glances. */
    void lost() { if (follows()) { seenAt = -9; lookX = lookY = 0; lookAt = t + 1.5; } }
    boolean follows() { return t - seenAt < 1.5; }

    void step(float dt) {
        dt = Math.min(dt, .1f);
        while (dt > 0) {   // small steps: stiff springs stay stable when a frame is late
            float d = Math.min(dt, 1 / 120f); dt -= d; t += d;
            boolean on = follows(); if (!on && seenAt > 0) { seenAt = -9; lookX = lookY = 0; lookAt = t + 1.5; }
            float k = 1 - (float) Math.exp(-d / (on ? .16 : .45)); gazeX += ((on ? aimX : 0) - gazeX) * k; gazeY += ((on ? aimY : 0) - gazeY) * k; gazeNear += ((on ? aimNear : .2f) - gazeNear) * k; gazeTilt += ((on ? aimTilt : 0) - gazeTilt) * k;
            target();
            for (int i = 0; i < COUNT; i++) {
                float w = i == LIGHT || i == GREY || i == CLOCK ? 5 : i == MOUTH_OPEN ? 34 : state == S.WAKING && i % EYE == H && i < 2 * EYE ? 4 : 13, z = i >= GREY || i == MOUTH_OPEN ? 1 : .78f;   // z < 1: a little past the target and back, lively
                speed[i] += (w * w * (to[i] - now[i]) - 2 * z * w * speed[i]) * d; now[i] += speed[i] * d;
            }
        }
        blink();
    }

    private void blink() {
        double length = state == S.SLEEPY || state == S.BATTERY ? .5 : .18;
        if (t > blinkAt + length) blinkAt = t + (random.nextFloat() < .18 ? .12 : (length > .2 ? 3 : 2) + random.nextFloat() * 3.5);   // sometimes twice
        double p = (t - blinkAt) / length, open = p > 0 && p < 1 ? Math.abs(1 - 2 * p) : 1;
        lid = (float) (1 - (1 - open) * Math.max(0, Math.min(1, now[BLINKS])));
    }

    private static float sin(double x) { return (float) Math.sin(x); }
    private void eyes(int k, float v) { to[k] = v; to[RIGHT + k] = v; }
    private void smiling() { eyes(H, 78); eyes(R, 78); eyes(A, 44); eyes(SOFT, 16); eyes(W, 62); eyes(DY, 10); to[BLINKS] = 0; }

    private void target() {
        double a = t - since;
        java.util.Arrays.fill(to, 0);
        eyes(W, 58); eyes(H, 190); eyes(R, 58); eyes(A, 26);
        to[MOUTH_W] = 95; to[MOUTH_D] = 42; to[SIZE] = 1; to[LIGHT] = 1; to[BLINKS] = 1;
        float look = 1, breath = sin(t / .9) * 4;
        switch (state) {
            case IDLE: to[CLOCK] = 1; break;
            case WAKING: look = 0; to[MOUTH_D] = 30; eyes(BROW, -8); eyes(H, a < .5 ? 10 : a < 1.3 ? 80 : a < 1.7 ? 50 : 190); eyes(A, a < .5 ? 2 : a < 1.7 ? 12 : 26); break;
            case LISTENING: eyes(W, 68); eyes(H, 226); eyes(R, 68); eyes(BROW, -20); to[MOUTH_W] = 70; to[MOUTH_D] = 28; look = .25f; to[BORDER] = .8f + .2f * sin(t * 4); break;
            case THINKING: look = 0; eyes(DX, 34 + 8 * sin(t * .9)); eyes(DY, -42 + 4 * sin(t * 1.7)); eyes(H, 170); to[BROW] = -26; to[RIGHT + BROW] = -10; to[MOUTH_X] = 26; to[MOUTH_W] = 48; to[MOUTH_D] = 10; break;
            case BUSY: {   // a line from left to right, and quickly back
                look = 0; double p = t % 1.5 / 1.5; float x = (float) (p < .78 ? p / .78 : 1 - (p - .78) / .22);
                eyes(DX, -46 + 92 * x); eyes(DY, 14); eyes(H, 146); eyes(BROW, 8); to[MOUTH_W] = 55; to[MOUTH_D] = 14; break;
            }
            case TALKING: {
                look = .5f; boolean live = t - voiceAt < .4;
                to[MOUTH_OPEN] = live ? voice * 62 : Math.abs(sin(t / .095) * sin(t / .23)) * 55; eyes(BROW, -4 - to[MOUTH_OPEN] * .12f); break;
            }
            case DONE: smiling(); look = 0; eyes(BROW, -14); to[MOUTH_D] = 56; to[CHECK] = 1; break;
            case UNCLEAR: look = 0; to[TILT] = -3; eyes(DX, -8); to[RIGHT + ROT] = 13; to[RIGHT + H] = 150; to[RIGHT + W] = 52; to[RIGHT + R] = 52; to[RIGHT + BROW] = -26; to[RIGHT + BROW_SLANT] = -10; to[BROW] = 10;
                to[MOUTH_W] = 60; to[MOUTH_D] = 8; to[MOUTH_SKEW] = 14; to[QUESTION] = 1; break;
            case ASKING: eyes(W, 62); eyes(H, 206); eyes(R, 62); eyes(BROW, -18); to[MOUTH_W] = 62; to[MOUTH_D] = 24; look = .2f; break;
            case ERROR: look = 0; eyes(W, 66); eyes(H, 212 + 5 * sin(t * 9)); eyes(R, 66); eyes(A, 12); eyes(BROW, -30); to[MOUTH_W] = 10; to[MOUTH_D] = 2; to[MOUTH_OPEN] = 24; to[FACE_X] = a < .5 ? 12 * sin(a * 45) : 0; break;
            case HAPPY: smiling(); look = 0; eyes(BROW, -22); to[MOUTH_W] = 104; to[MOUTH_D] = 52; to[MOUTH_OPEN] = 34; to[FACE_Y] = -Math.abs(sin(t * 5)) * 20; to[TILT] = 3 * sin(t * 2.5); break;
            case NOTIFY: look = 0; to[BELL] = 1; to[BROW] = -20; to[MOUTH_D] = 54; to[TILT] = 3;
                if (a % 2.6 > .35 && a % 2.6 < 1.25) { to[RIGHT + H] = 40; to[RIGHT + A] = 14; to[RIGHT + BEND] = -18; to[RIGHT + SOFT] = 14; to[RIGHT + DY] = 22; to[RIGHT + BROW] = 12; to[BLINKS] = 0; } break;
            case MUSIC: {
                look = 0; double beat = t * bpm / 60; float hit = (float) Math.pow(1 - beat % 1, 2);   // down on the beat, up in between
                eyes(DY, -10 + 30 * hit); eyes(H, 184 - 34 * hit); eyes(W, 58 + 6 * hit); eyes(BROW, 14 * hit - 8); to[FACE_X] = 16 * sin(beat * Math.PI); to[TILT] = 4 * sin(beat * Math.PI); to[MOUTH_D] = 50; to[MOUTH_Y] = 10 * hit; break;
            }
            case GAMING: look = .5f; eyes(W, 66); eyes(H, 104); eyes(R, 20); eyes(A, 14); eyes(SLANT, 44); eyes(DY, 14); eyes(BROW, 46); eyes(BROW_SLANT, 30); to[MOUTH_W] = 74; to[MOUTH_D] = 20; to[MOUTH_SKEW] = -16; break;
            case SLEEPY: look = .3f; eyes(H, 82); eyes(R, 18); eyes(A, 12); eyes(DY, 40 + 8 * sin(t * .7)); eyes(BROW, 34); eyes(BROW_SLANT, -8); to[MOUTH_W] = 60; to[MOUTH_D] = 18; to[LIGHT] = .7f; to[CLOCK] = .7f; breath *= 1.6f; break;
            case SLEEPING: look = 0; eyes(H, 10); eyes(A, 0); eyes(R, 6); eyes(BEND, 22); eyes(SOFT, 10); eyes(DY, 44); eyes(BROW, 44); to[MOUTH_W] = 42; to[MOUTH_D] = 12; to[LIGHT] = .16f; to[BLINKS] = 0; breath = sin(t * .9) * 9; break;
            case BATTERY: look = .3f; eyes(H, 96); eyes(R, 20); eyes(A, 14); eyes(SLANT, -36); eyes(DY, 34); eyes(BROW, 24); eyes(BROW_SLANT, -24); to[MOUTH_W] = 58; to[MOUTH_D] = -14; to[MOUTH_Y] = 22; to[LIGHT] = .75f; breath *= 1.5f; break;
            case SCROLLING:   // eyes on the little phone; a swipe flicks them up, and now and then something is funny
                look = 0; float flick = (float) Math.exp(-Math.pow((t - swipedAt - .12) / .11, 2)); eyes(DX, 56 + 3 * sin(t * .8)); eyes(DY, 40 - 34 * flick + 3 * sin(t * 1.3)); eyes(H, 138); eyes(R, 50); eyes(A, 18); eyes(BROW, 34 - 20 * flick); to[MOUTH_X] = 20; to[MOUTH_W] = 56; to[MOUTH_D] = 16 + 6 * sin(t * .5); to[TILT] = 5;
                if (t < laughUntil) { smiling(); eyes(DX, 46); eyes(DY, 26); eyes(BROW, 6); to[MOUTH_W] = 92; to[MOUTH_D] = 50; to[MOUTH_OPEN] = 22 + 14 * sin(t * 17); to[FACE_Y] = -Math.abs(sin(t * 8)) * 12; } break;
            case OFFLINE: eyes(H, 156); eyes(BROW, 6); eyes(BROW_SLANT, -10); to[MOUTH_W] = 56; to[MOUTH_D] = 3; to[GREY] = 1; to[WIFI] = 1; break;
        }
        if (gaming) tough();
        if (follows()) { lookX = lookY = 0; lookAt = t + 1.5; }
        else if (t > lookAt) { boolean ahead = random.nextFloat() < .45; lookX = ahead ? 0 : (random.nextFloat() - .5f) * 60; lookY = ahead ? 0 : (random.nextFloat() - .5f) * 30; lookAt = t + .9 + random.nextFloat() * 2.6; }
        eyes2(DX, lookX * look); eyes2(DY, lookY * look); eyes2(BROW, lookY * look * .5f); to[MOUTH_X] += lookX * look * .6f; to[MOUTH_Y] += lookY * look * .6f;
        float with = look > 0 ? Math.max(look, .85f) * (this.side ? .4f : 1) : 0, side = far(gazeX) * with, dx = side * SIDEWAYS, dy = far(gazeY) * UPDOWN * with, close = (gazeNear - .2f) * with;   // states with an expression of their own in the eyes keep it
        eyes2(DX, dx); eyes2(DY, dy); eyes2(BROW, dy < 0 ? dy * .7f : dy); to[MOUTH_X] += dx * .6f; to[MOUTH_Y] += dy * .5f; to[FACE_X] += dx * .7f; to[FACE_Y] += dy * .3f; to[TILT] += side * 2.5f + gazeTilt * with * (1 - .45f * Math.abs(side));   // in a corner there is less room to lean
        to[W] *= 1 + side * .2f; to[RIGHT + W] *= 1 - side * .2f;   // the head turns: the eye on the far side gets narrower
        to[DX] += close * 60; to[RIGHT + DX] -= close * 60; to[SIZE] *= 1 + Math.max(-.12f, Math.min(.12f, close * .5f));   // close by: the eyes turn to each other a little
        to[FACE_Y] += breath;
        if (this.side) { to[SIZE] *= .78f; to[FACE_X] -= 190; to[CLOCK] = 0; }
        if (state == S.ASKING) { to[SIZE] = .66f; to[FACE_Y] -= 104; }
        else if (caption) { to[SIZE] *= .88f; to[FACE_Y] -= 34; to[CLOCK] = 0; }
        to[FACE_Y] += Math.max(0, -274 - Math.min(browTop(to, 0), browTop(to, RIGHT)));   // looking up: the whole face makes room for the eyebrows
    }
    /** The state stays readable, with the narrowed eyes and low eyebrows of GAMING. */
    private void tough() {
        switch (state) {
            case DONE: case HAPPY: case NOTIFY: to[MOUTH_SKEW] = -14; eyes(BROW_SLANT, 18); break;   // a cocky grin
            case LISTENING: case THINKING: case BUSY: case TALKING: case ASKING: case UNCLEAR: case IDLE:
                to[MOUTH_SKEW] -= 12; to[CLOCK] = 0;
                for (int e = 0; e < 2 * EYE; e += EYE) {
                    to[e + H] *= .6f; to[e + R] = 20; to[e + A] = Math.min(to[e + A], 14); to[e + SLANT] = 42; to[e + BROW_SLANT] = 28;
                    float room = (e == 0 ? 205 : 208) + to[e + DY] - to[e + H] / 2 - (e == 0 ? 69 : 77) - 34;   // an eyebrow stays above its eye
                    to[e + BROW] = Math.min(to[e + BROW] + 44, room);
                }
                break;
            default:
        }
    }
    /** The highest point of an eyebrow on the screen; the middle is 0, the edge -280. */
    static float browTop(float[] v, int e) {
        double turn = Math.toRadians(v[TILT]), x = (e == 0 ? -150 : 150) + v[e + DX], y = (e == 0 ? 69 : 77) - 280 - 16 + v[e + BROW] - Math.abs(v[e + BROW_SLANT]) / 2;
        return (float) ((x * Math.sin(turn) + y * Math.cos(turn)) * v[SIZE] + v[FACE_Y]);
    }
    static final float SIDEWAYS = 150, UPDOWN = 58;   // how far the eyes go when they follow somebody; the whole face goes along for a part of it
    /** A small step beside the middle already counts for a lot: nobody stands at the very edge of the picture. */
    private static float far(float v) { return (float) (Math.tanh(2.2 * v) / Math.tanh(2.2)); }
    private void eyes2(int k, float v) { to[k] += v; to[RIGHT + k] += v; }
}
