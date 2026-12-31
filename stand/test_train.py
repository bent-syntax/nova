"""The training with a pretend brick and a pretend camera. python test_train.py"""
import json
import math
import os
import random
import tempfile

import stand
import train
from pretend import World

folder = tempfile.mkdtemp()
stand.HOME, stand.SAVED, stand.LOG = (os.path.join(folder, n) for n in ("position.json", "directions.json", "stand.log"))
stand.SIGN.update(B=-1, C=-1, A=-1)
stand.SAFE_LEAN, stand.HEAD = 30.0, (-10.0, 29.0)
stand.TRAINED.update(turn=3.0, look=3.0, lean=12.0, nod=1.0, shake=1.0, dance=1.0)


class Eye:
    """Sees the movement of the stand, and shaking when a speed that she tries is over its limit. small: how much of a movement it sees."""

    def __init__(self, w, limit, small=1.0):
        self.w, self.limit, self.small, self.kept, self.seen = w, limit, small, [], []
        old, sleep = None, w.sleep

        def look(seconds):
            nonlocal old
            for _ in range(max(1, round(seconds / 0.03))):
                sleep(seconds / max(1, round(seconds / 0.03)))
                now = [w.m[p].angle / stand.RATIO[p] for p in "ABC"]
                if old and w.now > old[0] + 0.015:
                    v = max(abs(a - b) for a, b in zip(now, old[1])) / (w.now - old[0])
                    shakes = v > 1 and any(stand.TRAINED[m] > s for m, s in self.limit.items())
                    self.seen.append((w.now, 0.1 + 0.6 * self.small * min(1, v / 10) + random.random() * (0.02 + 4 * shakes)))
                    old = w.now, now
                old = old or (w.now, now)
        w.sleep = look

    def moved(self, start, end):
        return [v for t, v in self.seen if start <= t < end]

    def keep(self, name, start, end):
        self.kept.append(name)


def learn(limit, small=1.0, pressed=lambda: ""):
    w = World(load=0.3)
    stand.time = w
    json.dump({"B": -1, "C": -1, "A": -1}, open(stand.SAVED, "w"))
    if os.path.exists(stand.HOME):
        os.remove(stand.HOME)
    typed = ["", "ready"]
    eye = Eye(w, limit, small)
    got = train.train(w, eye, lambda q: typed.pop(0), lambda q, a, k: (k.tick(), "\r")[1], pressed)
    turn, lean = -w.m["B"].angle / 3, w.lean()
    assert abs(turn) < 2 and abs(lean) < 2, (turn, lean)
    assert json.load(open(stand.SAVED)).get("trained", stand.UNTRAINED) == got
    return dict(got), eye


random.seed(1)
calm, eye = learn({"turn": 3, "look": 3, "lean": 12})
print("shakes soon:", calm)
assert (calm["turn"], calm["look"], calm["lean"]) == (3, 3, 12) and calm["nod"] == calm["dance"] == 1.0 and len(eye.kept) >= 12
fast, _ = learn({})
print("never shakes:", fast)
assert fast["turn"] == 3 and fast["look"] == 3.5 and fast["lean"] >= 12     # lean: the pretend head really moves in small jerks then, as the real one does
faint, _ = learn({}, small=0.05)
assert faint["nod"] == 1.8                      # hardly visible: larger
try:
    learn({}, pressed=iter([""] * 100 + ["x"] * 9).__next__)
    raise AssertionError("a key does not stop it")
except KeyboardInterrupt:
    pass
assert all(math.isfinite(v) for v in faint.values())
print("ok")
