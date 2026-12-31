"""The stabiliser and the calibration on the pretend brick of pretend.py: python test_calibrate.py. Moves nothing."""
import json
import os
import tempfile

import stand
from pretend import World

folder = tempfile.mkdtemp()
stand.SAFE_LEAN, stand.HEAD = None, (-10.0, 50.0)         # not what is known about the real stand
stand.TRAINED.update(stand.UNTRAINED)
stand.HOME = os.path.join(folder, "position.json")
stand.SAVED, stand.LOG = os.path.join(folder, "directions.json"), os.path.join(folder, "stand.log")


def world(**more):
    w = World(**more)
    stand.time = w
    return w


def keeper(w):
    w.zero()
    return stand.Keeper(w)


def stuck(run):
    try:
        run()
    except stand.Stuck as e:
        return str(e)
    raise AssertionError("not noticed")


# it holds and moves the arm, light and heavy, with its weight in front of the axle or not
for load in (0.2, 0.35, 0.8):             # the real arm is about 0.3
    for ahead in (0, 10, 25):
        w = world(load=load, ahead=ahead)
        k = keeper(w)
        for goal in (0, 5, 0, -5, -20, -40, 0):
            w.track.clear()
            before = k.goal["C"]
            k.go({"C": goal * 4.0})
            low, high = sorted((-before / 4, -goal))
            if load < 0.6:
                assert low - 2 < min(w.track) and max(w.track) < high + 2, (load, ahead, goal, min(w.track), max(w.track))
            assert abs(w.lean() + goal) < 1
print("stabiliser: ok")

# somebody pushes the arm: it comes back
w = world()
k = keeper(w)
k.go({"C": -40.0})
w.m["C"].angle -= 30
for _ in range(20):
    k.tick()
assert abs(w.lean() - 10) < 1.5, w.lean()

# too heavy, a brick that does not hold, a stuck motor: noticed in time
w = world(load=2.5, ahead=30)
k = keeper(w)
print("too heavy:", stuck(lambda: k.go({"C": -80.0})), f"after {w.now:.1f} s")
assert w.now < 6
w = world(load=0.8, ahead=25, holds=False)
k = keeper(w)
print("no hold:", stuck(lambda: k.go({"C": -80.0})), f"after {w.now:.1f} s")
assert w.now < 10
w = world()
k = keeper(w)
w.m["B"].blocked = True
print("blocked:", stuck(lambda: k.go({"B": 15.0})), f"after {w.now:.1f} s")
assert w.log[-1] == ("stop", 1) and w.now < 6

# friction holds a motor before a small step ends (this ended a real run at -30 motor degrees): it goes on, and a real jam is still noticed
for jam in (None, "A", "C"):
    w = world(load=0.3, friction=0.1)
    w.stick = 2.5
    k = keeper(w)
    k.motion = stand.Body(30.0)
    k.motion.hear('{"state": "listening"}', 0.0)

    def listen(seconds):
        while w.now < seconds:
            k.tick()
            k.motion.tick(k.time, k.pose()[0], k.pose()[2])
    listen(8 if jam else 30)
    if jam:
        w.m[jam].blocked = True
        k.motion.hear('{"state": "sleeping"}', w.now)
        print("jam:", stuck(lambda: listen(30)), f"after {w.now - 8:.1f} s")
        assert w.now < 14

# the connection is lost during a move: the brick keeps holding
w = world()
k = keeper(w)
k.go({"C": -60.0})
k.goal["C"] = -100.0
for _ in range(3):
    k.tick()
w.lost = True
try:
    k.tick()
    assert False
except OSError:
    w.sleep(5)
    assert 14 < w.lean() < 27, w.lean()


def run(w, typed, keys):
    if os.path.exists(stand.HOME):
        os.remove(stand.HOME)                   # set by hand, unless a test says otherwise
    typed, keys = list(typed), list(keys)

    def key(question, allowed, k):
        for _ in range(20):
            k.tick()                            # he thinks for two seconds
        assert keys[0] in allowed, (question, keys)
        return keys.pop(0)
    return stand.calibrate(w, lambda question: typed.pop(0), key)


w = world()
assert run(w, ("", "ready"), "\ra\rrb\rd")
with open(stand.SAVED) as f:
    assert json.load(f) == {"B": -1, "C": -1, "A": -1}
assert all(abs(m.angle) <= 3 for m in w.m.values()) and -6.5 < min(w.track) < -4 and max(w.track) < 1.5
os.remove(stand.SAVED)
for typed in (("", ""), ("", "no")):            # not confirmed: nothing moves
    w = world()
    assert not run(w, typed, "") and w.log == [("stop", 0)]
w = world(kinds=(7, 8, 7))                      # wrong ports: nothing moves
assert not run(w, (), "") and not w.log
w = world()                                     # quit: back at the start, nothing saved
assert not run(w, ("", "ready"), "\rq") and abs(w.m["B"].angle) <= 3 and not os.path.exists(stand.SAVED)


# the keys
def steer(w, plan):
    """plan: (seconds, key) one after the other; between them no key. Gives the pose after each: turn, lean, head."""
    plan, seen, until = list(plan), [], [0.0]

    def pressed():
        turn, lean, head = (stand.SIGN[p] * w.m[p].angle / stand.RATIO[p] for p in "BCA")
        assert abs(turn) < 183 and (-2 if w.load < 1 else -6) < lean < (42 if w.load < 1 else 46) and -12 < head < 52, (turn, lean, head)
        if w.now < until[0]:
            return ""
        seen.append((turn, lean, head))
        if not plan:
            until[0] = 1e9
            return "q"
        seconds, k = plan.pop(0)
        until[0] = w.now + seconds
        return k
    typed = ["", "ready"]
    if os.path.exists(stand.HOME):
        os.remove(stand.HOME)
    assert stand.manual(w, lambda question: typed.pop(0), lambda question, allowed, k: "\r", pressed)
    most = 5 if w.load < 1 else 32              # an arm that is far too heavy still swings a little
    assert all(abs(m.angle) <= most for m in w.m.values())
    return seen[1:]


def near(pose, *want):
    assert all(abs(a - b) < 1.5 for a, b in zip(pose, want)), (pose, want)


w = world()                                     # no directions: it calibrates first, in the same connection, and goes on
typed, keys, last = ["", "ready"], list("\rc\rb\rd"), ["right", "q"]
assert stand.manual(w, lambda question: typed.pop(0), lambda question, allowed, k: (k.tick(), keys.pop(0))[1], lambda: last.pop(0) if last else "")
assert not keys and stand.SIGN == {"B": 1, "C": -1, "A": -1} and os.path.exists(stand.SAVED)
os.remove(stand.SAVED)
w = world()
assert not stand.manual(w, lambda question: "no") and not any(x[0] == "move" for x in w.log)
with open(stand.SAVED, "w") as f:
    json.dump({"B": -1, "C": -1, "A": 1}, f)
stand.SIGN.update(B=-1, C=-1, A=1)

near(steer(world(), [(3, "right")])[-1], 5, 0, 0)
seen = steer(world(), [(2, "up"), (2, "up"), (2, "page down"), (2, "left"), (0.1, "home"), (4, "x")])
near(seen[1], 0, 4, 4)                          # lean forward: the head goes along and the screen stays level
near(seen[2], 0, 4, 1)
near(seen[3], -5, 4, 1)
near(seen[5], 0, 0, 0)
near(steer(world(), [(0.5, "up")] * 60 + [(3, "x")])[-1], 0, 40, 40)                    # held down: stops at the limits
near(steer(world(), [(0.3, "page down")] * 40 + [(3, "x")])[-1], 0, 0, -10)
near(steer(world(), [(0.3, "page up")] * 60 + [(3, "x")])[-1], 0, 0, 50)
near(steer(world(), [(0.2, "right")] * 90 + [(3, "x")])[-1], 150, 0, 0)
seen = steer(world(), [(0.1, "right"), (0.1, "right"), (0.4, "right"), (0.5, " "), (3, "x")])
assert abs(seen[4][0] - seen[3][0]) < 3 and seen[4][0] < 13, seen       # space: stays there
seen = steer(world(load=1.5, ahead=10), [(1, "up")] * 25)
# a heavy arm: leaning stops before the motor is at its end. The arm swings then; with tilt 0 the head shows how far it was asked to lean
assert 5 < seen[-1][2] < 35, seen[-1]

# the brick stayed on: it knows where it is, and goes to the start position by itself. Also when the arm was moved by hand meanwhile
def again(w, *typed):
    typed = list(typed)
    return stand.start_position(w, lambda question: typed.pop(0))


w = world()
os.remove(stand.HOME)
k = again(w, "", "ready")
k.go({"C": -60.0, "B": 90.0})
w.stop(hold=False)
w.sleep(1)                                      # the arm falls on the table: not from there
assert w.lean() > 60 and not stand.known_position(w)
w.m["C"].angle, w.m["C"].speed, w.m["A"].angle = -70.0, 0.0, -20.0
w.ask(b"\xa3\0" + stand.number(stand.ALL) + stand.number(1))
k = again(w, "")
assert all(abs(m.angle) <= 3 for m in w.m.values()), [m.angle for m in w.m.values()]
k.go({"C": -60.0})
w.log.clear()
assert again(w, "no") is None and not [x for x in w.log if x[0] == "move"]
w.sleep(5000)                                   # its clock starts again after 72 minutes: still the same
assert stand.known_position(w)
w.on = 60.0 - w.now                             # switched off and on: the counters mean nothing now
assert not stand.known_position(w)
print("keys: ok, a heavy arm stops at", round(seen[-1][1]), "degrees")
print("ok")
