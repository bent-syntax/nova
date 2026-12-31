package be.nova.face;

import android.content.Context;
import android.view.View;

/** Nova's face from the face app (pack.sh takes Face and FaceView from there), for the call screen. */
public final class CallFace {
    public static View make(Context c) { return new FaceView(c); }

    /** state: a name of Face.S, such as "listening". */
    public static void show(View v, String state) {
        Face f = ((FaceView) v).face; Face.S s = Face.S.of(state);
        if (f.state() != s) f.show(s);
    }
}
