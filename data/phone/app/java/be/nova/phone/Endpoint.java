package be.nova.phone;

import java.util.List;

/** Tells when a sentence is over. One step per 80 ms of sound; the level that counts as speech follows the room and the speaker. */
final class Endpoint {
    static final int GO = 0, DONE = 1, NOTHING = 2;
    // Knobs, in 80 ms steps or as a factor on the sound level. Raise OVER_NOISE when a sentence never ends, lower it when a soft voice is missed.
    static final int QUIET = 15, MAX = 350, VOICED = 2;
    static final double OVER_NOISE = 2.5, UNDER_PEAK = 0.1, LOWEST = 30;

    private double noise = -1, peak;
    private int voiced, quiet, n, len, wait, skip;           // len: steps since the speech began
    boolean started;

    static double level(short[] f) {
        double sum = 0, sq = 0;
        for (short x : f) { sum += x; sq += (double) x * x; }
        return Math.sqrt(Math.max(0, sq / f.length - sum / f.length * (sum / f.length))); // without a constant offset
    }

    /** Learns the level of the room: quickly down, slowly up. */
    double learn(short[] f) {
        double v = level(f);
        noise = noise < 0 ? Math.max(5, v) : Math.max(5, v < noise ? noise + (v - noise) * .3 : noise * 1.01);
        return v;
    }

    /** A new sentence. waitMs: how long nothing may be said; before: the sound just before it, to know how loud the speaker is; skipSteps: not counted yet. */
    void start(int waitMs, List<short[]> before, int skipSteps) {
        wait = waitMs / 80; skip = skipSteps; voiced = quiet = n = len = 0; started = false; peak = 0;
        for (short[] f : before) peak = Math.max(peak, level(f));
    }

    /** The phone makes a sound itself: that is not the start of a sentence. */
    void ignore(int steps) { if (!started) { skip = n + steps; voiced = 0; } }

    int step(short[] f) {
        double v = learn(f);
        n++;
        if (n <= skip) return GO;
        boolean speech = v > Math.max(LOWEST, Math.max(noise * OVER_NOISE, peak * UNDER_PEAK));
        peak = Math.max(v, peak * .99);
        if (speech) { voiced++; quiet = 0; } else { quiet++; if (!started) voiced = 0; }
        started |= voiced >= VOICED;
        if (started) return quiet >= QUIET || ++len >= MAX ? DONE : GO;
        return n - skip >= wait ? NOTHING : GO;
    }
}
