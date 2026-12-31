package be.nova.face;

import be.nova.face.Face.S;

/** Which state is on the screen: a test, what the laptop says, or what the phone knows by itself. No Android in here. Times in seconds. */
final class Mood {
    static final double LOST = 15, TEST = 60;   // without the laptop this long = no connection; a test ends by itself
    private S lasting = S.IDLE, passing, testing;
    private String text = "", passingText = "", testText = "";
    private double until, testUntil, linkedAt;
    boolean expected;      // a laptop that stays connected has been here before: only then a missing one is worth showing
    boolean linked;        // it is here now
    int battery = 100; boolean charging; int hour = 12;

    /** From the laptop. seconds: 0 = as long as usual for this state. then: what comes after a state that goes away by itself. */
    void show(S s, String said, double seconds, S then, double now) {
        testing = null; if (seconds <= 0) seconds = s.seconds;
        if (seconds > 0) { passing = s; passingText = said; until = now + seconds; if (s != S.NOTIFY) { lasting = then == null || then.seconds > 0 ? S.IDLE : then; text = ""; } }   // after a notification it goes on with what it did
        else { passing = null; lasting = s; text = said; }
    }
    void test(S s, String said, double now) { testing = s; testText = said; testUntil = now + TEST; }
    S testing() { return testing; }
    /** What is written with shown(). */
    String text(S shown) { return shown == testing ? testText : shown == passing ? passingText : shown == lasting ? text : shown == S.BATTERY ? "Batterij " + battery + "%" : ""; }

    S shown(double now) {
        if (linked) linkedAt = now;
        if (testing != null) { if (now < testUntil) return testing; testing = null; }
        if (passing != null) { if (now < until) return passing; passing = null; }
        if (lasting == S.SLEEPING) return lasting;   // no bright grey face at night because the laptop is off
        if (expected && now - linkedAt > LOST) return S.OFFLINE;
        if (lasting != S.IDLE) return lasting;
        if (battery <= 15 && !charging) return S.BATTERY;
        return hour >= 23 || hour < 6 ? S.SLEEPY : S.IDLE;
    }
}
