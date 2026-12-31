"""Nova moves the stand: status and face, on the pretend brick with a pretend user in front of the camera. python test_nova.py"""
import json
import os
import random
import tempfile

import stand
from pretend import World

folder = tempfile.mkdtemp()
stand.SAFE_LEAN, stand.HEAD = None, (-10.0, 50.0)         # not what is known about the real stand
stand.TRAINED.update(stand.UNTRAINED | json.loads(os.environ.get("TRAINED", "{}")))        # other learned values: TRAINED={"look":3.5}
stand.HOME = os.path.join(folder, "position.json")
stand.SAVED, stand.LOG = os.path.join(folder, "directions.json"), os.path.join(folder, "stand.log")
stand.SIGN.update(B=-1, C=-1, A=-1)
with open(stand.SAVED, "w") as f:
    json.dump(stand.SIGN, f)


class Room(World):
    """A user in a direction (turn, tilt), seen by a camera that turns with the stand and tells it late."""

    def __init__(self, plan, user=None, late=0.2, freeze=0.0, walk=20, blur=1e9, **more):
        self.free = False               # full tracking was on: it may still be on its way back
        super().__init__(**more)
        self.hidden = False             # his face is not recognised, though he is there
        self.walk, self.blur = walk, blur       # degrees per second: how fast he walks, and what the camera can take
        self.late = late                # seconds until a picture is a message
        self.freeze = freeze            # seconds of each 4 that the same picture keeps coming, as on the real phone
        self.plan, self.user, self.sent, self.next, self.poses = list(plan), user, [], 0.0, []
        self.ended, self.to, self.seen_last = 0.0, user, 0.0

    def pose(self):
        turn, lean, head = (stand.SIGN[p] * self.m[p].angle / stand.RATIO[p] for p in "BCA")
        return turn, lean, lean - head

    def sleep(self, seconds):
        super().sleep(seconds)
        if self.user:                                                   # he walks
            self.user = tuple(a + stand.clamp(b - a, -self.walk * seconds, self.walk * seconds) for a, b in zip(self.user, self.to))
        turn, lean, tilt = self.pose()
        assert (abs(turn) < 154 or stand.FULL or self.free) and (-3 if self.load < 1 else -6) < lean < 42 and -13 < lean - tilt < 53, (turn, lean, tilt)
        self.poses.append((self.now, turn, lean, tilt))

    def hear(self):
        if self.user and self.now > self.next:                          # about 7 pictures per second
            self.next = self.now + 0.14
            taken = self.now - self.now % 4 if self.now % 4 < self.freeze else self.now
            _, turn, _, tilt = min(self.poses[-2500:], key=lambda p: abs(p[0] - (taken - self.late)))
            aside = (self.user[0] - turn + 180) % 360 - 180
            was, self.aside = getattr(self, "aside", aside), aside
            if abs(aside - was) > self.blur * 0.14 or self.hidden:
                return ""
            if taken == self.now:                                       # else exactly the same picture again
                self.picture = aside / 33 + random.gauss(0, 0.02), (self.user[1] - tilt) / 24 + random.gauss(0, 0.02)
            x, y = getattr(self, "picture", (9, 9))
            if abs(x) < 1 and abs(y) < 1:
                self.seen_last = self.now
                return json.dumps({"look": [round(x, 3), round(y, 3), 0.2, 0]})
        if self.plan and self.now - self.ended > self.plan[0][0]:
            self.ended = self.now
            what = self.plan.pop(0)[1]
            if callable(what):
                what(self)
                return ""
            return json.dumps(what)
        return ""

    def key(self):
        if not self.plan and self.now - self.ended > 6:
            self.plan = [(1e9, {})]
            return "q"
        return ""


def play(plan, safe=30.0, typed=("", "ready"), answer=print, **more):
    w = Room(plan, **more)
    stand.time, stand.SAFE_LEAN = w, safe
    if os.path.exists(stand.HOME):
        os.remove(stand.HOME)
    typed = list(typed)
    assert stand.nova(w, lambda question: typed.pop(0), lambda question, allowed, k: (k.tick(), "\r")[1], w.key, w.hear, answer)
    turn, lean, tilt = w.pose()
    turn = turn - stand.circle(turn)            # after full tracking it does not turn all the way back
    assert abs(w.look()[0]["B"]) < 6
    most = 2 if w.load < 1 else 8               # an arm that is far too heavy still swings a little
    assert abs(turn) < most and abs(lean) < most and abs(tilt) < most, (turn, lean, tilt)
    return w


def last(w, before, seconds=2.0):
    """The poses in the seconds before the time."""
    return [p for p in w.poses if before - seconds < p[0] < before]


def move(*to):
    def go(w):
        if to[0] is None:
            w.user = None
        else:
            w.to = to
    return go


random.seed(2)
marks = []
mark = lambda w: marks.append(w.now)

# every state of the face, without a user in view: all limits hold (Room.sleep checks them)
for state in stand.MOVES:
    play([(1, {"state": state, "text": "x"}), (4, {"state": "idle"})])
lines = open("../face.ratel", encoding="utf-8").read().split("let FACE_STATES = strings.fields(\"")[1].split('"')[0].split()
assert set(lines) == set(stand.MOVES), set(lines) ^ set(stand.MOVES)

# the user sits to the side and higher, then walks: the stand points at him, whatever the status
for state in ("idle", "listening", "thinking", "busy", "talking"):
    marks.clear()
    w = play([(1, {"state": state}), (9, mark), (0, move(-15, 5)), (6, mark), (0, move(-35, 0)), (8, mark)], user=(20, -8))
    for t, (turn, tilt) in zip(marks, ((20, -8), (-15, 5), (-35, 0))):
        off = [max(abs(p[1] - turn), abs(p[3] - tilt)) for p in last(w, t)]
        assert max(off) < 21 and sum(off) / len(off) < 17, (state, turn, tilt, max(off), sum(off) / len(off))
    print(f"{state:10} beside the user: at most {max(off):.0f}, average {sum(off) / len(off):.0f} degrees")

# he sits still, beside and above where it looks. The picture is late and sometimes stands still: it goes to him and stays, it does not chase its own movement
for late, freeze in ((0.1, 0), (0.25, 1.0), (0.6, 0.5), (1.0, 0)):
    for user in ((19, -12), (-25, -5)):
        marks.clear()
        w = play([(1, {"state": "idle"}), (12, {"state": "talking"}), (12, mark)], user=user, late=late, freeze=freeze)
        there = [p for p in w.poses if 6 < p[0] < marks[0]]
        off = max(abs(p[1] - user[0]) for p in there), max(abs(p[3] - user[1]) for p in there)
        assert max(off) < 20 and w.seen_last > marks[0] - 1, (late, freeze, user, off)
        print(f"still user, picture {late} s late, stands still {freeze} s: at most {off[0]:.0f} and {off[1]:.0f} degrees beside him")

# a low battery: it does not start, and it goes back when that happens on the way
w = Room([])
w.volt, stand.time = 6.1, w
assert stand.start_position(w, lambda question: 1 / 0) is None and not w.log
w = play([(5, lambda w: setattr(w, "volt", 6.1)), (90, lambda w: 1 / 0)], user=(19, -12))
assert 20 < w.now < 60, w.now

# "Stand stoppen" in the menu of the icon: back to the start position (play checks that), also while she is paused
for plan in ([(6, {"quit": True}), (90, lambda w: 1 / 0)], [(6, lambda w: setattr(w, "key", lambda: setattr(w, "key", lambda: "") or " ")), (4, {"quit": True}), (90, lambda w: 1 / 0)]):
    w = play(plan, user=(19, -12))
    assert 6 < w.now < 60, w.now

# a motor that stops where the head came before is no end of the head
w = World()
stand.time = w
w.zero()
k, body = stand.Keeper(w), stand.Body(30.0)
w.m["A"].angle, body.highest, before = -39.0, 29.0, stand.HEAD
try:
    stand.head_end(w, k, body, stand.Stuck("A"))
    raise AssertionError("taken for the end of the head")
except stand.Stuck:
    assert stand.HEAD == before

# the head cannot get further than 31 degrees, and the user is higher: it stops, remembers that and goes on
real = stand.HEAD
marks.clear()
w = play([(0, lambda w: setattr(w, "end", 93.5)), (12, {"state": "listening"}), (6, mark), (0, move(-20, -10)), (8, mark)], user=(10, -22))
assert w.log.count(("stop", 1)) == 2 and 27 < stand.HEAD[1] < 30, (w.log.count(("stop", 1)), stand.HEAD)
turn, lean, tilt = last(w, marks[0], 1)[-1][1:]
assert abs(turn - 10) < 6 and tilt + 22 < 19 and lean > 10 and w.seen_last > marks[1], (turn, lean, tilt)      # comes close, looks a bit too low, and still sees him
turn, lean, tilt = last(w, marks[1], 1)[-1][1:]
assert abs(turn + 20) < 6 and abs(tilt + 10) < 14 and lean > 10, (turn, lean, tilt)
with open(stand.SAVED) as f:
    assert json.load(f)["head"] == list(stand.HEAD)
stand.HEAD = real
stand.save()

# he walks out of the picture, slowly or fast, near or to behind it: it goes on that way until it finds him, and never turns back first
for way in (1, -1):
    for walk, to in ((30, 62), (90, 100), (120, 145)):
        marks.clear()
        w = play([(5, mark), (0, move(way * to, 0)), (16, mark)], user=(0, 0), walk=walk)
        turns = [way * p[1] for p in w.poses if marks[0] + 0.5 < p[0] < marks[1]]
        assert min(turns) > -9 and max(turns) < to + 45 and abs(turns[-1] - to) < 12, (way, walk, to, min(turns), max(turns), turns[-1])
        found = next(p[0] for p in w.poses if p[0] > marks[0] + 0.5 and abs(p[1] - way * to) < 12) - marks[0]
        print(f"walked {walk} degrees per second to {way * to}: there after {found:.1f} s")

# too fast to see where he went: it looks on both sides, then further on each side until it finds him
for way in (1, -1):
    marks.clear()
    w = play([(5, mark), (0, move(way * 100, 0)), (40, mark)], user=(0, 0), walk=200, blur=45)
    assert abs((last(w, marks[1], 1)[-1][1] - way * 100 + 180) % 360 - 180) < 12 and w.seen_last > marks[1] - 1, last(w, marks[1], 1)[-1]

# he asks her to move: she does it, stays so, and then looks at him again
body = lambda *orders: {"body": [dict(zip(("move", "amount", "seconds"), o)) for o in orders]}
heard = []
for orders, want in (([("turn", 60, 5)], lambda p: abs(p[1] - 70) < 6), ([("turn", -90, 5)], lambda p: abs(p[1] + 80) < 6), ([("look", 25, 5)], lambda p: p[3] < -20),
                     ([("lean", 20, 5)], lambda p: p[2] > 24), ([("home", 0, 5)], lambda p: abs(p[1]) < 3 and abs(p[3]) < 3)):
    marks.clear()
    w = play([(6, body(*orders)), (0, mark), (4.5, mark), (9, mark)], user=(10, -4), answer=heard.append)
    pose, after = last(w, marks[1], 0.5)[-1], last(w, marks[2], 0.5)[-1]
    assert heard.pop().startswith("ok, takes 5 seconds") and want(pose), (orders, pose)
    assert abs(after[1] - 10) < 9 and w.seen_last > marks[2] - 1, (orders, after)
marks.clear()
w = play([(6, body(("around",), ("nod",))), (0, mark), (14, mark)], user=(10, -4), answer=heard.append)
assert heard.pop().startswith("no") and max(abs(p[1]) for p in w.poses) < 30              # not without full tracking
marks.clear()
w = play([(6, body(("full_tracking",), ("around",), ("nod",))), (0, mark), (14, mark), (0, lambda w: setattr(w, "free", True)), (1, body(("normal_tracking",))), (6, mark)], user=(10, -4), answer=heard.append)
assert max(p[1] for p in w.poses) > 355 and abs(last(w, marks[1], 0.5)[-1][1] - 370) < 9, last(w, marks[1], 0.5)[-1]
assert abs(last(w, marks[2], 0.5)[-1][1] - 370) < 9 and not stand.FULL and stand.MID == 360        # it counts from the nearest circle: no turning back
marks.clear()
w = play([(6, body(("still",))), (3, mark), (0, move(-20, -4)), (6, mark), (0, body(("follow",))), (5, mark)], user=(10, -4), answer=heard.append)
turns = [p[1] for p in w.poses if marks[0] < p[0] < marks[1]]
assert max(turns) - min(turns) < 2 and abs(last(w, marks[2], 0.5)[-1][1] + 20) < 9, (min(turns), max(turns), last(w, marks[2], 0.5)[-1])
heard.clear()
w = play([(3, body(("fly",))), (1, body(("turn", 9999))), (1, {"state": "sleeping"}), (1, body(("nod",)))], answer=heard.append)
assert len(heard) == 3 and all(h.startswith("no") for h in heard), heard
b = stand.Body(30)
b.tick(0.0, 0, 0)
assert b.ask([{"move": "around"}]).startswith("no")

# nothing happens: back to the start position, and the motors let go. It wakes when he walks, when he talks and when he asks something
stand.REST = 10
off = lambda w: [m.port for m in w.m.values() if m.state == "idle"]
seen_off = []
for wake in (move(-25, -4), {"state": "listening"}, body(("turn", 40, 5))):
    marks.clear()
    w = play([(28, lambda w: seen_off.append(off(w))), (0, mark), (0, wake), (3, lambda w: seen_off.append(off(w))), (4, mark)], user=(10, -4))
    pose = last(w, marks[0], 0.5)[-1]
    assert max(abs(v) for v in pose[1:]) < 2.5 and seen_off == [["A", "B", "C"], []], (wake, pose, seen_off)
    assert abs(last(w, marks[1], 0.5)[-1][1] - (-25 if callable(wake) else 10)) < 9 or isinstance(wake, dict) and "body" in wake, last(w, marks[1], 0.5)[-1]
    seen_off.clear()
# an arm that does not stay up by itself is caught at once, and held from then on
for load, ahead in ((0.35, 25), (0.7, 15), (0.7, 25), (1.0, 25)):
    marks.clear()
    w = play([(1, lambda w: (setattr(w, "load", load), setattr(w, "ahead", ahead))), (19, mark), (12, mark), (0, lambda w: seen_off.append(off(w)))])
    lean = [p[2] for p in w.poses if marks[0] - 3 < p[0] < marks[1]]
    print(f"arm of {load} Nm, {ahead} degrees in front, let go: sank {max(lean):.1f} degrees, afterwards {last(w, marks[1], 1)[-1][2]:.1f}")
    assert max(lean) < 8 and abs(last(w, marks[1], 1)[-1][2]) < 1.5 and seen_off.pop() == ["A", "B"]
# he sits still but talks with her: no rest
w = play([(1, {"state": "talking"}), (25, lambda w: seen_off.append(off(w)))], user=(10, -4))
assert seen_off.pop() == []
stand.REST = 120

# his face is not clear for a moment while he is there: it stays with him, in the middle or a bit aside
for x in (0, 14):
    marks.clear()
    def hide(w):
        w.hidden = True
        w.user = w.to = (10 + x, -4)
    w = play([(8, hide), (0, mark), (3.5, lambda w: setattr(w, "hidden", False)), (6, mark)], user=(10, -4))
    turns = [p[1] for p in w.poses if marks[0] < p[0] < marks[1]]
    assert -2 < min(turns) and max(turns) < 34 and w.seen_last > marks[1] - 1, (x, min(turns), max(turns))

# it was gone from the middle, and knows him only when it stands still: it finds him on both sides, near and far, and stays within its limits
for to in (-60, 75, -140):
    for full in (False, True):
        marks.clear()
        ask = [(5, body(("full_tracking",)))] if full else [(5, {"state": "idle"})]
        w = play(ask + [(2, lambda w: (setattr(w, "user", (to, 0)), setattr(w, "to", (to, 0)))), (0, mark), (45, mark)], user=(25, 0), blur=12, answer=heard.append)
        pose = last(w, marks[1], 1)[-1]
        assert abs((pose[1] - to + 180) % 360 - 180) < 12 and w.seen_last > marks[1] - 1, (to, full, pose)
        found = next(p[0] for p in w.poses if p[0] > marks[0] and abs((p[1] - to + 180) % 360 - 180) < 12) - marks[0]
        print(f"jumped from 25 to {to}, full tracking {full}: there after {found:.0f} s")

# he is gone: after searching on both sides it looks where he was
marks.clear()
w = play([(6, move(None)), (60, mark)], user=(25, 0))
assert abs(last(w, marks[0], 1)[-1][1] - 25) < 10, last(w, marks[0], 1)[-1]
assert max(p[1] for p in w.poses) > 140 and min(p[1] for p in w.poses) < -140

# listening comes closer than idle, thinking goes back, also when the head has little room and he is higher than the phone
for room, up, much in (((-10.0, 50.0), 0, 15), ((-10.0, 29.0), -22, 7)):
    stand.HEAD = room
    lean = {}
    for state in ("idle", "listening", "thinking"):
        marks.clear()
        w = play([(1, {"state": state}), (9, mark)], user=(0, up))
        lean[state] = sum(p[2] for p in last(w, marks[0])) / len(last(w, marks[0]))
        assert w.seen_last > marks[0] - 1, (state, "lost him")
    print("lean", {k: round(v) for k, v in lean.items()})
    assert lean["listening"] > lean["idle"] + much and lean["thinking"] < lean["idle"] + 1, lean
stand.HEAD = real

# idle: she stands really still, the motors make no sound
marks.clear()
w = play([(8, mark), (20, mark)], user=(10, -4))
for i in (1, 2, 3):
    still = [p[i] for p in w.poses if marks[0] < p[0] < marks[1]]
    assert max(still) - min(still) < 0.5, (i, min(still), max(still))

# asleep: still, in the start position
marks.clear()
w = play([(5, {"state": "sleeping"}), (6, mark)], user=(20, 0))
assert all(abs(p[1]) < 1.5 and abs(p[2]) < 1.5 for p in last(w, marks[0], 1))

# a state that ends by itself
b = stand.Body(30)
b.tick(0.0, 0, 0)
b.hear('{"state": "error", "then": "gaming"}', 0.0)
b.tick(7.9, 0, 0)
assert b.act == "error"
b.tick(8.1, 0, 0)
assert b.act == "gaming"
b.hear('{"state": "notify"}', 8.1)
assert b.act == "notify"
b.tick(16.0, 0, 0)
assert b.act == "gaming"
b.hear('{"state": "idle"}', 16.0)
for bad in ('{"look": [9, 9]}', '{"look": null}', '{"level": 0.4}', '{"state": "nonsense"}'):
    b.hear(bad, 8.2)
assert b.act == "idle" and b.aim == [0.0, 0.0]

# not weighed yet: it measures first, and a heavy arm leans less
w = play([(1, {"state": "listening"})], safe=None, load=0.4)
assert stand.SAFE_LEAN == 30
w = play([(1, {"state": "listening"}), (5, mark)], safe=None, load=1.5)
assert 4 < stand.SAFE_LEAN < 30 and max(p[2] for p in w.poses) < 33, stand.SAFE_LEAN
with open(stand.SAVED) as f:
    assert json.load(f)["lean"] == stand.SAFE_LEAN
print("ok")
