"""The motorised stand under Nova's face: a LEGO EV3 that moves with the status of the face.

    python stand.py dry                    all statuses, 5 seconds each: prints the motor targets, needs no brick
    python stand.py dry working 10         one status, 10 seconds
    python stand.py dry idle 3 error 5     one after the other, with the change between them
    python stand.py connect                reads the battery and beeps; no motor moves
    python stand.py calibrate              MOVES: each motor 5 degrees, asks which way it went and saves that
    python stand.py hold                   MOVES when the arm sags: only keeps the start position, and shows how heavy the arm is
    python stand.py manual                 MOVES with keys: turn, lean, tilt and stop. Calibrates first when that was not done
    python stand.py nova                   MOVES by itself: with the status of Nova's face, and toward the face of the user
    python stand.py weigh                  MOVES: leans forward slowly and measures how far the motor can carry the arm
    python train.py                        MOVES: she tries her moves at several speeds, the laptop camera looks how well they go, and she keeps the best
    python stand.py forget                 after you made more room for the head: lets Nova find out again how far it gets
    python stand.py test                   checks limits, speeds and changes

Ctrl+C stops all motors.

Positive directions: turn = clockwise seen from above, lean = forward, tilt = the screen looks down.
All angles are stand degrees unless the name says motor.
"""
import ctypes
import json
import math
import os
import socket
import struct
import sys
import time

WINDOWS = os.name == "nt"
if WINDOWS:
    import msvcrt
else:
    import atexit
    import select
    import subprocess
    import termios
    import tty

    class msvcrt:
        """The keys of the window, with the names that Windows has for it."""
        @staticmethod
        def kbhit():
            if not hasattr(msvcrt, "was"):
                msvcrt.was = termios.tcgetattr(0)
                atexit.register(termios.tcsetattr, 0, termios.TCSADRAIN, msvcrt.was)
                tty.setcbreak(0)
            return bool(select.select([0], [], [], 0)[0])

        @staticmethod
        def getwch():
            k = os.read(0, 8).decode("utf8", "replace")
            return ({"\x1b[A": "up", "\x1b[B": "down", "\x1b[C": "right", "\x1b[D": "left", "\x1b[5~": "page up", "\x1b[6~": "page down"}.get(k, "?") if len(k) > 1 and k[0] == "\x1b" else k[:1].replace("\n", "\r"))

# ---------- settings ----------

BRICK = "00:16:53:00:00:00"     # Bluetooth address of the EV3

FULL = False            # full tracking: she may turn round and round. The user asks for it with his voice; NEVER with a cable plugged in

# Lower these when the stand shakes or a motor cannot keep up. Speed in degrees per second, ramp in degrees per second per second.
MAX_SPEED = {"turn": 90.0, "lean": 30.0, "tilt": 60.0}
MAX_RAMP = {"turn": 600.0, "lean": 60.0, "tilt": 400.0}      # the shake of "error" needs 588 (12 * 7 * 7), the nod of "done" 360
BLEND = 1.5             # seconds in which one status changes into the next

RATIO = {"B": 3, "C": 4, "A": 3}        # motor degrees for one stand degree
SIGN = {"B": 1, "C": 1, "A": 1}         # +1 or -1: which way the motor runs. "calibrate" finds these and keeps them in SAVED
HERE = os.path.dirname(os.path.abspath(__file__))
if not WINDOWS:                         # the package puts this file where nobody may write
    HERE = os.path.join(os.environ.get("NOVA_DATA") or os.path.join(os.environ.get("XDG_DATA_HOME") or os.path.expanduser("~/.local/share"), "nova"), "stand")
    os.makedirs(HERE, exist_ok=True)
SAVED = os.path.join(HERE, "directions.json")
if os.path.exists(SAVED):
    with open(SAVED, encoding="utf-8") as f:
        SIGN.update(json.load(f))
SIGN.pop("view", None)                  # from when it had to learn that
# What she learned in train.py: how eagerly she turns and looks (higher is faster), degrees per second for leaning, and how large her gestures are
UNTRAINED = {"turn": 3.0, "look": 3.0, "lean": 12.0, "nod": 1.0, "shake": 1.0, "dance": 1.0}
TRAINED = UNTRAINED | SIGN.pop("trained", {})
SAFE_LEAN = SIGN.pop("lean", None)      # how far "weigh" could lean; None: not measured yet

# The stabiliser: the brick holds a motor 500 times per second (4 % power for each motor degree), the PC corrects what is left.
SLOW = {"B": 15.0, "C": 8.0, "A": 15.0}     # stand degrees per second in the calibration
MANUAL_SPEED = {"turn": 30.0, "lean": 8.0, "tilt": 15.0}        # stand degrees per second with the keys
MANUAL_RAMP = {"turn": 60.0, "lean": 20.0, "tilt": 40.0}
NOVA_SPEED = {"turn": 60.0, "lean": 12.0, "tilt": 25.0}         # with Nova. Lower is calmer; MAX_SPEED is the most
NOVA_RAMP = {"turn": 120.0, "lean": 18.0, "tilt": 70.0}
HEAVY = 50              # percent of its power that motor C may need: with more the keys do not lean further
AHEAD = 0.25            # seconds that a command to a running motor looks ahead: the next one comes before it ends, so the motor does not stop in between
AHEAD_DOWN = 0.1        # the same while the arm leans further down
LATE = 0.04             # seconds between counting and the next command
SLOWEST = {"A": 5, "B": 3, "C": 3}      # percent of full speed: with less the motors stutter
FULL_SPEED = {"A": 1500, "B": 1020, "C": 1020}      # motor degrees per second
LOST = 24               # motor degrees beside the path: the arm falls or the motor is stuck
PUSH = 25               # percent of full speed that a motor gets extra for each second that it does not start
NEAR = 3                # motor degrees: a small step that ends this close is good enough
PATIENCE = 1.5          # seconds that it may take to come back from there
HELP = 18               # motor degrees that the PC may aim higher against the weight: 72 % power. More would overheat the motor
HOME = os.path.join(HERE, "position.json")       # when the brick was switched on, for known_position()
LOG = os.path.join(HERE, "stand.log")

LEAN = (0.0, 40.0)
HEAD = (-10.0, 50.0)    # head = lean - tilt. Where the head cannot get in reality, "nova" finds out and keeps in SAVED
if "head" in SIGN:
    HEAD = (max(HEAD[0], SIGN["head"][0]), min(HEAD[1], SIGN.pop("head")[1]))
MARGIN = 1.0            # the path already brakes this many degrees before the ends of HEAD
TURN = (-150.0, 150.0)  # without full tracking
MID = 0.0               # the full circle that these count from

SEND = 0.08             # seconds between two commands to the brick
STEP = 0.01             # seconds between two points of the calculated path

# Following the face. The camera is in the phone, so it turns with the stand.
VIEW = (32.0, 25.0)     # degrees that the camera sees from the middle to the side and to the top. Measured on the real stand, like LAG
LAG = 0.2               # seconds that a picture is late, mostly
DOUBT = 0.4             # seconds: sometimes a picture is this much later
LOW_BATTERY = 6.5       # volt: below this it goes back to the start position and ends. At 6.1 the motors were too weak
CALM = 4.0              # degrees that the user may move before the stand follows
FOLLOW_SPEED = 40.0     # degrees per second at most; faster blurs the picture
REST = 120.0            # seconds that nothing happens before she goes to the start position and lets the motors go, to save the battery
QUIET = ("idle", "sleepy", "sleeping", "offline")       # the states in which nothing happens
LIGHT = 12              # percent: a motor that needs more power than this to stay in the start position is not let go
SLIP = 3                # motor degrees that a released motor may move before it holds again
GONE, LEFT = 4.0, 0.5   # seconds out of sight before it starts to search; LEFT when he was walking away or at the edge of the picture
SEARCH, STARE = 40, 0.8 # it searches in steps of so many degrees and stands still so many seconds at each: it knows no face while it turns
GIVE, GIVE_CLOSE = 8.0, 18.0    # degrees that it may look below the user to be able to lean forward, and in the states of CLOSE
CLOSE = ("listening", "asking", "unclear", "notify")
PORT_NOVA = 18772       # on this PC only: face_show and face_look in face.ratel send here what the phone gets

AXES = ("turn", "lean", "tilt")

# ---------- movements ----------

sin = math.sin


def fade(t, start, end):
    """1 until start, then gently to 0 at end."""
    k = clamp((t - start) / (end - start), 0.0, 1.0)
    return 1 - k * k * (3 - 2 * k)


# One movement for each state of the face (FACE_STATES in face.ratel). t = seconds since it began; turn and tilt are added to the direction of
# the user, tilt is positive when the screen looks down, lean is how close it comes.
MOVES = {
    "idle": lambda t: (0, 8, 0),                                                                                   # stands still: slow swaying makes the motors beep
    "waking": lambda t: (0, 8, 14 * math.exp(-1.2 * t)),                                                            # lifts its head
    "listening": lambda t: (1.5 * sin(0.5 * t), 28, 1.5 * sin(1.1 * t)),                                            # comes close
    "thinking": lambda t: (10 + 5 * sin(0.55 * t), 3, -8 + 2 * sin(0.8 * t)),                                       # leans back and looks up beside you
    "busy": lambda t: (9 * sin(0.7 * t), 16 + 3 * sin(0.9 * t), 7 + 1.5 * sin(1.3 * t)),                            # bends over its work
    "talking": lambda t: (4 * sin(0.8 * t), 15 + 2 * sin(0.5 * t), 2.5 * sin(2.1 * t) * (0.6 + 0.4 * sin(0.7 * t))),        # small nods
    "done": lambda t: (0, 12, 6 * sin(3.2 * t) * fade(t, 1.9, 2.9)),                                                # nods yes
    "unclear": lambda t: (6, 24, 3),                                                                                # comes close, a little aside
    "asking": lambda t: (2 * sin(0.6 * t), 22, 1.5 * sin(0.9 * t)),                                                 # close, and waits
    "error": lambda t: (7 * sin(3.4 * t) * fade(t, 1.8, 2.8), 3, 7),                                                # shakes no, head down
    "happy": lambda t: (8 * sin(3 * t) * fade(t, 2.1, 3.2), 14, 2 * sin(3 * t + 1.5) * fade(t, 2.1, 3.2)),          # dances
    "notify": lambda t: (0, 20, -2 + 4 * sin(3.2 * t) * fade(t, 1.9, 2.9)),                                         # comes to tell something
    "music": lambda t: (7 * sin(2.6 * t), 10, 2 * sin(5.2 * t)),                                                    # sways, at 100 beats per minute
    "gaming": lambda t: (0, 17, 0),                                                                                # leans in, concentrated, and stands still
    "sleepy": lambda t: (0, 4, 12),                                                                                # its head hangs, and it stands still
    "sleeping": lambda t: (0, 0, 0),
    "battery": lambda t: (0, 3, 10),
    "scrolling": lambda t: (0, 12, 9),                                                                             # looks down at the little phone, and stands still
    "offline": lambda t: (0, 0, 0),
}
# What the user can ask her to do with her body: {"body": [{"move": ..., "amount": degrees, "seconds": how long she stays so}]}. hands.ratel has the same list.
ORDERS = ("turn", "look", "lean", "nod", "shake", "dance", "around", "home", "still", "follow", "full_tracking", "normal_tracking")
GESTURES = {"nod": ("done", 3), "shake": ("error", 3), "dance": ("happy", 4)}       # a movement of MOVES, and its seconds
STILL = ("sleeping", "offline")         # in the start position, without looking at anybody
SECONDS = {"waking": 3, "done": 4, "unclear": 5, "error": 8, "happy": 4, "notify": 7}       # states that end by themselves, as in Face.java


def clamp(x, low, high):
    return max(low, min(high, x))


def circle(turn):
    """The nearest direction that is straight ahead."""
    return 360.0 * round(turn / 360)


def limit(turn, lean, tilt):
    """The nearest allowed pose. Everything that goes to a motor passes here."""
    if not FULL:
        turn = clamp(turn, MID + TURN[0], MID + TURN[1])
    lean = clamp(lean, *LEAN)
    return turn, lean, lean - clamp(lean - tilt, *HEAD)


def motors(turn, lean, tilt):
    """Motor degrees from the start position. The angle of motor A is the head angle itself, so limiting it here
    holds during a movement too, wherever motor C is at that moment."""
    turn, lean, tilt = limit(turn, lean, tilt)
    return {"B": SIGN["B"] * RATIO["B"] * turn, "C": SIGN["C"] * RATIO["C"] * lean, "A": SIGN["A"] * RATIO["A"] * (lean - tilt)}


class Motion:
    """The path of the stand. It starts in the start position and never exceeds its speeds and ramps."""

    def __init__(self, top=MAX_SPEED, ramp=MAX_RAMP):
        self.top, self.ramp = top, ramp
        self.pose = [0.0, 0.0, 0.0]
        self.speed = [0.0, 0.0, 0.0]
        self.now = 0.0
        self.move = lambda t: (0, 0, 0)
        self.began = 0.0
        self.rebase()

    def show(self, status):
        self.move = MOVES[status]
        self.began = self.now
        self.rebase()

    def rebase(self):
        """From here the old pose fades into the new movement. The movement itself keeps its full size."""
        self.blend = self.now
        self.offset = [p - m for p, m in zip(self.pose, self.move(self.now - self.began))]
        self.last = limit(*self.pose)

    def wish(self):
        k = clamp((self.now - self.blend) / BLEND, 0.0, 1.0)
        left = 1 - k * k * (3 - 2 * k)
        return limit(*(m + o * left for m, o in zip(self.move(self.now - self.began), self.offset)))

    def step(self):
        self.now += STEP
        wish = list(self.wish())
        for i, axis in enumerate(AXES):
            if axis == "tilt":      # lean is slower than tilt: what the head may do depends on where lean is now, not on where it goes
                lean = self.pose[1]
                wish[i] = lean - clamp(lean - wish[i], HEAD[0] + MARGIN, HEAD[1] - MARGIN)
            top, ramp = self.top[axis], self.ramp[axis]
            miss = wish[i] - self.pose[i]
            catch_up = math.copysign(min(8 * abs(miss), math.sqrt(ramp * abs(miss))), miss)      # can still brake in time
            aim = clamp((wish[i] - self.last[i]) / STEP + catch_up, -top, top)
            if axis == "tilt":      # never faster towards an end of HEAD than it can still brake
                head = lean - self.pose[2]
                down, up = (math.sqrt(1.2 * ramp * max(0.0, room)) for room in (head - HEAD[0] - MARGIN, HEAD[1] - MARGIN - head))
                aim = clamp(aim, self.speed[1] - up, self.speed[1] + down)
            if axis == "lean":      # the same for the ends of LEAN; the last bit goes slower and slower
                down, up = (min(8 * room, math.sqrt(1.2 * ramp * room)) for room in (max(0.0, self.pose[i] - LEAN[0]), max(0.0, LEAN[1] - self.pose[i])))
                aim = clamp(aim, -down, up)
            self.speed[i] += clamp(aim - self.speed[i], -ramp * STEP, ramp * STEP)
            self.pose[i] += self.speed[i] * STEP
        self.last = wish
        held = limit(*self.pose)
        for i in range(3):
            if abs(held[i] - self.pose[i]) > 1e-9:      # not just a rounding difference
                self.pose[i], self.speed[i] = held[i], 0.0


class Body(Motion):
    """The movements of Nova: one for each state of her face, and toward the user."""

    def __init__(self, most):
        super().__init__(NOVA_SPEED | {"lean": TRAINED["lean"]}, NOVA_RAMP | {"lean": 1.5 * TRAINED["lean"]})
        self.most = most                # degrees that it may lean
        self.act, self.seen, self.resting = "idle", False, False
        self.aim, self.base, self.pace = [0.0, 0.0], [0.0, 0.0], [0.0, 0.0]         # turn and tilt toward the user: where to, how far it is, how fast it goes
        self.then, self.until, self.met, self.bpm = "idle", None, None, 100.0
        self.highest = 0.0              # how far the head really got
        self.past = []                  # (time, turn, tilt): where the stand really was
        self.user = []                  # (time, turn): where the user was, in the last second
        self.lost, self.since = None, 0.0       # the directions where it still searches, and since when it stands still at one
        self.high = 0.0                 # the tilt toward the user
        self.shown = None               # the last new picture: x, y, and where the stand looked
        self.busy_at, self.placed = 0.0, None       # when something happened last, and where the user was then
        self.orders, self.order, self.extra = [], None, 0.0     # what the user asked, the one that she does now (its name, until when), and leaning for it
        self.move = self.blended
        self.rebase()

    def blended(self, t):
        if self.act in STILL or self.resting:
            return self.base[0], 0.0, 0.0
        order = self.order and self.order[0]
        if order in GESTURES:
            turn, lean, tilt = MOVES[GESTURES[order][0]](t)
            turn, tilt = turn * TRAINED[order], tilt * TRAINED[order]
        elif order:
            turn, lean, tilt = 0.0, 8.0 + self.extra, 0.0       # what he asked for, without the movements of the face
        else:
            turn, lean, tilt = MOVES[self.act](t * self.bpm / 100 if self.act == "music" else t)
        room = HEAD[1] - MARGIN - 4 + self.base[1] + (GIVE_CLOSE if self.act in CLOSE or order == "lean" else GIVE)     # who looks up cannot lean far forward too
        return turn + self.base[0], clamp(lean, 0.0, min(self.most, max(0.0, room))), tilt + self.base[1]

    def start(self, act):
        if act != self.act:
            self.act, self.began = act, self.now
            self.rebase()

    def begin(self, act):
        self.start(act)

    def step(self):
        for i in (0, 1):                            # like a soft spring: starts and ends gently
            eager = TRAINED["look" if i else "turn"]
            self.pace[i] += (eager ** 2 * (self.aim[i] - self.base[i]) - 2 * eager * self.pace[i]) * STEP
            self.pace[i] = clamp(self.pace[i], -FOLLOW_SPEED, FOLLOW_SPEED)
            self.base[i] += self.pace[i] * STEP
        super().step()

    def wake(self):
        """Something happens: no rest, or the end of it."""
        self.busy_at = self.past[-1][0] if self.past else 0.0
        if self.resting:
            self.resting = False
            self.rebase()

    def ask(self, orders):
        """The user wants her to move. Gives what she answers: "ok ..." or why not."""
        if self.act in STILL:
            return "no: she sleeps, and stays still"
        new = []
        for o in orders[:10]:
            name, amount, seconds = o["move"], float(o.get("amount") or 0), float(o.get("seconds") or 0)
            if name not in ORDERS or not (abs(amount) <= 360 and 0 <= seconds <= 600):
                return f"no: {name} {amount:g} is not possible"
            if name == "around":
                if not (FULL or any(o[0] == "full_tracking" for o in new)):
                    return "no: she turns at most 150 degrees to each side. All the way round is only possible after the user says full tracking"
                amount, seconds = amount or 360.0, max(seconds, abs(amount or 360.0) / FOLLOW_SPEED + 1.5)
            elif name in GESTURES:
                seconds = GESTURES[name][1]
            new.append((name, amount, seconds or (600.0 if name == "still" else 6.0)))
        self.wake()
        self.orders, self.order = new[:], None
        self.obey(self.past[-1][0])
        return f"ok, takes {sum(o[2] for o in new if o[0] != 'follow'):.0f} seconds, then she looks at the user again"

    def obey(self, t):
        """The next order; after the last one she looks at the user again."""
        global FULL, MID
        self.extra, self.lost = 0.0, None
        asked = bool(self.orders)
        name, amount, seconds = self.orders.pop(0) if asked else ("follow", 0.0, 0.0)
        self.order = (name, t + seconds)
        if name in ("turn", "around"):              # + is to her own left: the right of who stands in front of her
            self.turn_to(self.base[0] - SIGN["B"] * amount)
        elif name == "look":                        # + is up
            self.aim[1] = clamp(self.base[1] - amount, -45.0, 35.0)
        elif name == "lean":                        # + is closer
            self.extra = amount
        elif name == "home":
            self.turn_to(circle(self.base[0]))
            self.aim[1] = 0.0
        elif name in ("full_tracking", "normal_tracking"):
            FULL, MID = name == "full_tracking", circle(self.base[0])
            return self.obey(t)
        elif name == "still":
            self.aim, self.pace = self.base[:], [0.0, 0.0]
            self.extra = self.pose[1] - 8.0
        elif name == "follow":
            self.order = None
            self.orders = []
            self.aim[1] = self.high
            if asked and not self.user:             # never seen: search
                self.user = [(t, self.base[0])]
            if self.user:                           # to where he was; when he is not there it searches
                self.turn_to(self.user[-1][1])
                self.seen, self.met = True, t + 1.0
        self.began = self.now
        self.rebase()

    def turn_to(self, turn):
        self.aim[0] = limit(turn, 0, 0)[0]

    def where(self, t):
        """Turn and tilt of the stand at that time."""
        for a, b in zip(self.past[-2::-1], self.past[::-1]):
            if a[0] <= t:
                k = clamp((t - a[0]) / max(1e-6, b[0] - a[0]), 0.0, 1.0)
                return a[1] + k * (b[1] - a[1]), a[2] + k * (b[2] - a[2])
        return self.past[0][1:]

    def tick(self, t, turn, tilt, lean=0.0):
        """Each round: the time, and where the stand really is."""
        self.past = self.past[-250:] + [(t, turn, tilt)]
        self.highest = max(self.highest, lean - tilt)
        if self.until is not None and t > self.until:
            self.until = None
            self.begin(self.then)
        if self.busy_at == 0.0 or self.act not in QUIET or self.order:
            self.busy_at = t
        elif not self.resting and self.lost is None and (t - self.busy_at > REST or self.act in STILL):
            self.resting, self.aim = True, [circle(self.base[0]), 0.0]
            self.rebase()
        if self.order and (t > self.order[1] or self.act in STILL):
            if self.act in STILL:
                self.orders = []
            self.obey(t)
        if self.order or self.resting:
            pass                                    # it does not follow or search now
        elif self.seen:
            first, last = self.user[0], self.user[-1]
            speed = (last[1] - first[1]) / max(0.3, last[0] - first[0])
            beside = last[1] - self.where(last[0])[0]       # he walked that way, or else he was at that side of the picture
            leaves = abs(speed) > 20 or abs(beside) > 0.7 * VIEW[0]         # else he is still there, and only his face was not clear for a moment
            if t - self.met > (LEFT if leaves else GONE):
                self.seen, self.since = False, t
                self.lost = self.places(last[1], math.copysign(1, speed if abs(speed) > 20 else beside), leaves)
                self.turn_to(self.lost.pop(0))
        elif self.lost is not None:
            if self.act in STILL:
                self.lost = None
            elif abs(self.base[0] - self.aim[0]) > 3:
                self.since = t
            elif t - self.since > STARE:
                self.since = t
                if self.lost:
                    self.turn_to(self.lost.pop(0))
                else:
                    self.lost = None

    def places(self, was, side, leaves):
        """Where to search, one after the other: on in the direction where he went, then the rest, and at last where he was."""
        if FULL:
            return [was + side * SEARCH * k for k in range(1, 19)] + [was + side * 720]
        ways = {}
        for way in (1, -1):
            end = MID + (TURN[1] if way > 0 else TURN[0])
            ways[way] = [was + way * SEARCH * k for k in range(1, 9) if way * (end - was) > SEARCH * k] + [end]
        on, back = ways[side], ways[-side]
        if not leaves:                              # it does not know the side: first a look on both sides
            return [on[0], was, back[0]] + back[1:] + [was] + on[1:] + [was]
        return on + on[-2::-1] + [was] + back + [was]

    def hear(self, line, t):
        """One message, the same as the phone gets."""
        m = json.loads(line)
        state, look = m.get("state"), m.get("look")
        if state in MOVES:
            then = m.get("then")
            now = self.act
            if state not in QUIET or now in STILL:
                self.wake()
            if state != "notify":
                self.then = then if then in MOVES and then not in SECONDS else "idle"
            elif now not in SECONDS:                # afterwards it goes on with what it did
                self.then = now
            seconds = m.get("seconds") or SECONDS.get(state)
            self.until = t + float(seconds) if seconds else None
            self.bpm = clamp(float(m.get("bpm") or 100), 40.0, 150.0)
            self.begin(state)
        if isinstance(m.get("body"), list) and self.past:
            return self.ask(m["body"])
        if look and self.past:
            x, y = float(look[0]), float(look[1])
            if not (abs(x) <= 1.5 and abs(y) <= 1.5) or self.act in STILL:
                return
            turn, tilt = self.where(t - LAG)
            shown, self.met = self.shown, t
            if shown and abs(x - shown[0]) < 0.012 and abs(y - shown[1]) < 0.012 and abs(turn - shown[2]) + abs(tilt - shown[3]) > 1.5:
                return              # the same picture again while the stand turned: it says nothing about where he is now
            self.shown = x, y, turn, tilt
            # where the user is, wherever the stand looks now. Motor B is in it because the camera does not care what calibration called clockwise
            turn, tilt = turn - x * VIEW[0] * SIGN["B"], tilt + y * VIEW[1]
            # a late picture while the stand turns gives a wrong place, that it would chase forever: only what cannot come from that counts
            recent = [p for p in self.past if p[0] >= t - DOUBT]
            doubt = [max(p[i] for p in recent) - min(p[i] for p in recent) for i in (1, 2)]
            if self.placed is None or abs(turn - self.placed) > 20:       # he walks, or he is back
                self.placed = turn
                self.wake()
            if self.order or self.resting:
                pass
            elif abs(turn - self.aim[0]) > CALM + doubt[0] or self.lost is not None:
                self.turn_to(turn)
            if not self.order and not self.resting and abs(tilt - self.aim[1]) > CALM + doubt[1]:
                self.aim[1] = clamp(tilt, -45.0, 35.0)
            self.high = clamp(tilt, -45.0, 35.0)
            self.user = [u for u in self.user if t - u[0] < 1.0] + [(t, turn)]
            self.seen, self.lost = True, None


def save():
    """Keeps what is known about the stand: the directions of the motors, and how far it and its head may lean."""
    known = {**SIGN, "lean": SAFE_LEAN, "head": HEAD if HEAD != (-10.0, 50.0) else None, "trained": TRAINED if TRAINED != UNTRAINED else None}
    with open(SAVED, "w", encoding="utf-8") as f:
        json.dump({k: v for k, v in known.items() if v is not None}, f)


# ---------- the brick ----------

def number(n):
    """A constant in a direct command."""
    if -32 < n < 32:
        return bytes([n & 0x3F])
    return b"\x82" + struct.pack("<h", n)


def reply_at(i):
    """Where in the reply an answer goes (0 to 31)."""
    return bytes([0x60 | i])


PORT = {"A": 1, "B": 2, "C": 4}        # the bit of each port in a motor command
ALL = 7
KIND = {"A": (8, "medium"), "B": (7, "large"), "C": (7, "large")}


ROUND = 2 ** 32 / 1e6                   # seconds until the clock of the brick starts again


class Stuck(Exception):
    """A motor did not do what it was told. All motors are stopped then. blocked: the port, when it only could not get further."""
    blocked = ""


class Brick:
    """EV3 direct commands over Bluetooth. Every wait has a time limit; a lost brick gives an OSError."""

    def __init__(self):
        self.count = 0
        self.link = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
        try:
            self.link.settimeout(20)
            self.link.connect((BRICK, 1))
            self.link.settimeout(1)
        except OSError:
            self.link.close()
            raise

    def close(self):
        try:
            self.link.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass            # it was gone already
        self.link.close()

    def tell(self, command):
        """Sends one direct command without waiting for an answer."""
        self.count = (self.count + 1) & 0xFFFF
        body = struct.pack("<HBH", self.count, 0x80, 0) + command
        self.link.sendall(struct.pack("<H", len(body)) + body)

    def read(self, size):
        data = b""
        while len(data) < size:
            part = self.link.recv(size - len(data))
            if not part:
                raise ConnectionError("the brick closed the connection")
            data += part
        return data

    def ask(self, command, size=0):
        """Sends one direct command and gives the size bytes that it answers."""
        self.count = (self.count + 1) & 0xFFFF
        body = struct.pack("<HBH", self.count, 0, size) + command
        self.link.sendall(struct.pack("<H", len(body)) + body)
        while True:
            answer = self.read(struct.unpack("<H", self.read(2))[0])
            if struct.unpack("<H", answer[:2])[0] == self.count:
                if answer[2] != 2:
                    raise OSError("the brick refuses the command " + command.hex(" "))
                return answer[3:3 + size]

    def battery(self):
        """Volt and percent."""
        return struct.unpack("<fB", self.ask(b"\x81\x01" + reply_at(0) + b"\x81\x12" + reply_at(4), 5))

    def firmware(self):
        return self.ask(b"\x81\x0a" + number(16) + reply_at(0), 16).split(b"\0")[0].decode("ascii", "replace")

    def switched_on(self):
        """When the brick was switched on, in seconds, as far as its clock can tell: that starts again each 72 minutes."""
        return (time.time() - struct.unpack("<I", self.ask(b"\x8f" + reply_at(0), 4))[0] / 1e6) % ROUND

    def beep(self):
        self.ask(b"\x94\x01" + number(20) + number(880) + number(200))        # volume, hertz, milliseconds

    def kinds(self):
        """The type number of the motor on each port."""
        got = self.ask(b"".join(b"\x99\x05\0" + number(16 + i) + reply_at(2 * i) + reply_at(2 * i + 1) for i in range(3)), 6)
        return dict(zip("ABC", got[::2]))

    def zero(self, ports=ALL):
        """All motors, or some, hold where they are and count from there. One command: the arm is not loose in between."""
        self.ask(b"\xa3\0" + number(ports) + number(1) + b"\xa2\0" + number(ports) + b"\xb2\0" + number(ports))

    def stop(self, hold=True, ports=ALL):
        """Stops all motors, or some. hold: they keep their place, so that the arm does not fall."""
        self.ask(b"\xa3\0" + number(ports) + number(int(hold)))

    def look(self):
        """The counters, and which motors are still busy with a step. It also restarts the sleep timer of the brick (0x90):
        commands alone do not, and a brick that falls asleep lets go of the arm."""
        got = self.ask(b"".join(b"\xb3\0" + number(i) + reply_at(4 * i) for i in range(3))
                       + b"".join(b"\xa9\0" + number(PORT[p]) + reply_at(12 + i) for i, p in enumerate("ABC"))
                       + b"\x90" + reply_at(15), 16)
        return dict(zip("ABC", struct.unpack("<3i", got[:12]))), dict(zip("ABC", got[12:15]))

    def step(self, moves, push={}):
        """Turns motors by {port: motor degrees}, from where they are now, so fast that it takes AHEAD seconds. The brick holds by itself
        afterwards, also when the connection is lost. A new step takes over from one that still runs, without a stop in between.
        push: {port: percent} that a motor gets extra."""
        self.tell(b"".join(
            b"\xa2\0" + number(PORT[p]) + b"\xae\0" + number(PORT[p])
            + number(int(math.copysign(clamp(round(100 * abs(d) / AHEAD / FULL_SPEED[p]) + push.get(p, 0), SLOWEST[p], 60), d)))
            + number(0) + number(abs(d) - 1) + number(1) + number(1) for p, d in moves.items()))        # without the last part of 1 a step ends at 1 % speed: too weak for the head


class Keeper:
    """The stabiliser. Each tick() reads where the motors are, moves them a little along their path, and pushes back when one sags.
    It must be called all the time, also while the user thinks about an answer."""

    def __init__(self, brick, at=None):
        """at: where the motors hold now, when that is not the start position."""
        self.brick = brick
        self.moved_on = at is not None
        at = at or {p: 0 for p in PORT}
        self.goal, self.path, self.held = ({p: float(at[p]) for p in PORT} for _ in range(3))
        self.help = {p: 0.0 for p in PORT}
        self.now, self.beside, self.busy, self.moved, self.turned = dict(at), {}, {}, {}, {}
        self.trail = [dict(self.path)]      # the path of the last ticks: a motor is always a little late, and that is no fault
        self.loose, self.firm, self.calm = set(), set(), None       # motors that are let go, that must hold also at rest, and since when nothing moves
        self.motion = None          # a Motion that gives the path, instead of straight to the goal
        self.load = 0.0             # power("C"), smoothed
        self.time = time.monotonic()
        self.log = open(LOG, "a" if self.moved_on else "w", encoding="utf-8", buffering=1)
        self.log.write("seconds; counted A B C; path A B C; held A B C\n")
        self.began = self.time

    def grab(self, p):
        self.brick.stop(ports=PORT[p])
        self.loose.discard(p)
        self.held[p], self.help[p] = self.now[p], 0.0

    def rest(self, wanted):
        """Lets the motors go one by one when the stand is where it must be, to save the battery. tick() grabs a motor that then moves."""
        there = all(abs(self.path[p] - self.goal[p]) < 0.5 and abs(self.path[p] - self.trail[0][p]) < 0.1 and abs(self.now[p] - self.path[p]) < 4 for p in PORT)
        if not wanted:
            for p in list(self.loose):
                self.grab(p)
        if not wanted or not there or self.calm is None:
            self.calm = self.time
        elif self.time - self.calm > 1.5:
            self.calm = self.time
            self.firm |= {p for p in PORT if self.power(p) > LIGHT} | ({"C"} if self.load > LIGHT else set())
            for p in [p for p in "BAC" if p not in self.loose | self.firm][:1]:
                self.brick.stop(hold=False, ports=PORT[p])
                self.loose.add(p)
                self.held[p] = self.now[p]

    def stuck(self, why, blocked=""):
        self.brick.stop()
        e = Stuck(f"{why} (battery {self.brick.battery()[0]:.1f} volt)")
        e.blocked = blocked
        raise e

    def tick(self):
        time.sleep(max(0.0, self.time + SEND - time.monotonic()))
        t = time.monotonic()
        passed, self.time = min(t - self.time, 0.3), t
        before, (self.now, busy) = self.now, self.brick.look()
        for p in list(self.loose):
            if abs(self.now[p] - self.held[p]) > SLIP:         # it does not stay by itself: hold it again, and do not try this again
                self.grab(p)
                self.firm.add(p)
        self.load += 0.2 * (self.power("C") - self.load)
        moves = {}
        self.trail = self.trail[-4:] + [dict(self.path)]
        aimed = self.trail[-2]
        beside = {}
        for p in PORT:
            low, high = min(x[p] for x in self.trail), max(x[p] for x in self.trail)
            beside[p] = clamp(self.now[p], low, high) - self.now[p]
        if self.motion and all(abs(m) < LOST / 2 for m in beside.values()):       # else first come back, then go on
            for _ in range(round(passed / STEP)):
                self.motion.step()
            self.path = motors(*self.motion.pose)
            self.goal = motors(*self.motion.wish())
        for p in PORT:
            if p in self.loose:
                self.beside[p] = self.moved[p] = self.turned[p] = t
                self.busy.pop(p, None)
                continue
            miss = beside[p]
            if abs(miss) > 3 * LOST:
                self.stuck(f"motor {p} fell to {self.now[p]} motor degrees and must be at {self.path[p]:.0f}")
            if abs(miss) <= LOST and not (abs(self.help[p]) == HELP and abs(miss) > 3):      # full help and still beside: too heavy
                self.beside[p] = t
            elif t - self.beside.get(p, t) > PATIENCE:
                self.stuck(f"motor {p} is at {self.now[p]} motor degrees and must be at {self.path[p]:.0f}: stuck, or the load is too heavy", p if abs(self.path[p]) > abs(self.now[p]) else "")       # it had to go further out: perhaps the end of the head
            else:
                self.beside.setdefault(p, t)
            if not self.motion and abs(miss) < LOST / 2:
                most = SLOW[p] * RATIO[p] * passed
                self.path[p] += clamp(self.goal[p] - self.path[p], -most, most)
            pace = (self.path[p] - self.trail[-1][p]) / max(passed, STEP)
            if self.now[p] != before[p]:
                self.moved[p] = t
            if self.now[p] != before[p] or not busy[p]:
                self.turned[p] = t
            elif t - self.turned.setdefault(p, t) > PATIENCE + 1:       # full power by now, and nothing turns
                self.stuck(f"motor {p} does not turn at {self.now[p]} motor degrees: stuck, or the load is too heavy", p)
            if abs(self.path[p] - self.trail[0][p]) > 0.5:      # on the way: one flowing movement, a bit ahead of the path
                self.busy.pop(p, None)
                down = p == "C" and pace * self.now[p] > 0          # leaning further: the weight pulls along, and the brick brakes only at the end of a step
                to = self.path[p] + pace * (AHEAD_DOWN if down else AHEAD)
                if not self.motion:                             # that path stops at once at its goal
                    to = clamp(to, min(self.path[p], self.goal[p]), max(self.path[p], self.goal[p]))
                far = round(to + self.help[p] - self.now[p] - pace * LATE)
                if abs(far) > 1:
                    moves[p] = far
                    self.held[p] = self.now[p] + far
                if abs(far) < 4:
                    self.moved[p] = t
                elif t - self.moved.setdefault(p, t) > PATIENCE:
                    self.stuck(f"motor {p} does not get further than {self.now[p]} motor degrees: stuck, or the load is too heavy", p)
                continue
            self.moved[p] = t
            if busy[p]:
                late = t - self.busy.setdefault(p, t)
                if late > 0.4 and self.now[p] == before[p] and abs(self.held[p] - self.now[p]) <= NEAR:       # friction holds it just before the end of the step: near enough
                    self.brick.stop(ports=PORT[p])
                    self.held[p] = self.now[p]
                    self.busy.pop(p)
                elif late <= PATIENCE:
                    if self.now[p] == before[p] and self.held[p] != self.now[p]:
                        moves[p] = round(self.held[p] - self.now[p])
                else:
                    self.stuck(f"motor {p} cannot finish a small step at {self.now[p]} motor degrees: stuck, or the load is too heavy", p)
                continue
            self.busy.pop(p, None)
            # an arm that still swings is left to the brick: a correction then only feeds the swing
            # with Nova, turn and head may stand a little beside it: correcting that goes back and forth forever, and beeps
            if abs(aimed[p] - self.now[p]) > (NEAR if p != "C" and isinstance(self.motion, Body) else 1) and (abs(self.now[p] - before[p]) <= 1 or abs(self.path[p] - self.goal[p]) > 0.5 or abs(miss) > LOST / 2):
                self.help[p] = clamp(self.help[p] + 0.25 * (aimed[p] - self.now[p]), -HELP, HELP)
            want = round(self.path[p] + self.help[p])
            if abs(want - self.held[p]) > 1:
                moves[p] = (want - self.now[p]) or 1
                self.held[p] = want
        self.log.write("; ".join([f"{t - self.began:.2f}"] + [" ".join(f"{d[p]:.0f}" for p in "ABC") for d in (self.now, self.path, self.held)]) + "\n")
        if moves:
            # friction holds a motor that stands still more than one that turns: push harder the longer it does not start
            self.brick.step(moves, {p: PUSH * max(0.0, t - self.turned[p] - 0.15) for p in moves})

    def wait(self, seconds):
        end = self.time + seconds
        while self.time < end:
            self.tick()

    def go(self, goals, most=15):
        """Moves to {port: motor degrees} and waits until the motors stand there."""
        self.goal.update(goals)
        began, good = time.monotonic(), None
        while good is None or self.time - good < 0.4:
            self.tick()
            there = all(self.path[p] == self.goal[p] and abs(self.goal[p] - self.now[p]) <= 3 for p in PORT)
            good = (good or self.time) if there else None
            if self.time - began > most:
                self.stuck(f"the motors do not get to {self.goal}: they are at {self.now}")

    def pose(self):
        """Where the stand really is: turn, lean, tilt."""
        turn, lean, head = (SIGN[p] * self.now[p] / RATIO[p] for p in "BCA")
        return turn, lean, lean - head

    def power(self, port):
        """Percent of its power that the motor needs to stay where it is."""
        return min(100, abs(4 * (self.held[port] - self.now[port])))


def key(question, keys, keeper):
    """Asks for one key while the stabiliser goes on."""
    print(question, end=" ", flush=True)
    while msvcrt.kbhit():
        msvcrt.getwch()
    while True:
        keeper.tick()
        if msvcrt.kbhit():
            k = msvcrt.getwch().lower()
            if k == "\x03":
                raise KeyboardInterrupt
            if k in keys:
                print("" if k in "\r " else k)
                return k


def drop_link():
    """Windows sometimes keeps the link of an earlier program, and the brick takes only one. True when Windows dropped it."""
    if not WINDOWS:
        return subprocess.run(["bluetoothctl", "disconnect", BRICK], capture_output=True).returncode == 0

    class Search(ctypes.Structure):
        _fields_ = [("size", ctypes.c_uint32)]
    radio, got = ctypes.c_void_p(), ctypes.c_uint32()
    api, kernel = ctypes.WinDLL("bthprops.cpl"), ctypes.WinDLL("kernel32")
    api.BluetoothFindFirstRadio.restype = ctypes.c_void_p
    found = api.BluetoothFindFirstRadio(ctypes.byref(Search(ctypes.sizeof(Search))), ctypes.byref(radio))
    if not found:
        return False
    address = ctypes.c_uint64(int(BRICK.replace(":", ""), 16))
    done = kernel.DeviceIoControl(radio, 0x41000C, ctypes.byref(address), 8, None, 0, ctypes.byref(got), None)     # IOCTL_BTH_DISCONNECT_DEVICE
    kernel.CloseHandle(radio)
    api.BluetoothFindRadioClose(ctypes.c_void_p(found))
    return bool(done)


def reach():
    for left in (3, 2, 1, 0):       # the brick often needs a while before it takes a new connection
        try:
            print("Connecting with the EV3 ...", flush=True)
            return Brick()
        except OSError as e:
            if not left:
                sys.exit(f"No connection with the EV3: {e}\nLook at the brick: is it on, and is the Bluetooth sign in the top left corner of its screen? "
                         "If it is on and this goes on, switch the brick off and on (hold the arm).")
            print(f"  not yet: {e}" + (". Windows still had an old link with it: dropped" if drop_link() else ""), flush=True)
            time.sleep(5)


def known_position(brick):
    """The counters still count from the start position when the brick was not switched off since: also when the arm was moved by hand."""
    try:
        with open(HOME, encoding="utf-8") as f:
            off = abs(brick.switched_on() - json.load(f)["on"]) % ROUND
    except (OSError, ValueError, KeyError, TypeError):
        return False
    now = brick.look()[0]
    near = abs(now["B"]) < 30 * 360 and -10 < SIGN["C"] * now["C"] / RATIO["C"] < 45      # an arm that lies on the table is lifted by hand
    return min(off, ROUND - off) < 3 and near


def remember_position(brick):
    with open(HOME, "w", encoding="utf-8") as f:
        json.dump({"on": brick.switched_on()}, f)


def start_position(brick, ask=input):
    """Releases the motors so that the user can set the stand by hand, and counts from there. Gives the stabiliser, or None: do not move."""
    kinds = brick.kinds()
    volt = brick.battery()[0]
    if volt < LOW_BATTERY + 0.3:
        print(f"The battery is too low: {volt:.1f} volt. The motors are too weak then, and the arm falls when it is empty. Charge it first. Nothing moves.")
        return None
    print(f"Battery {volt:.1f} volt.")
    wrong = [f"port {p}: no {name} motor" for p, (kind, name) in KIND.items() if kinds[p] != kind]
    if wrong:
        print("; ".join(wrong))
        return None
    if known_position(brick):
        remember_position(brick)                    # the clocks drift apart slowly
        brick.stop()
        keeper = Keeper(brick, brick.look()[0])
        turn, lean, tilt = keeper.pose()
        print(f"The stand still knows where it is: turn {turn:.0f}, lean {lean:.0f}, tilt {tilt:.0f} degrees.")
        said = ask('Keep your hand near the arm. Enter = go to the start position from here, "new" = set it by hand: ').strip().lower()
        if not said:
            keeper.time = time.monotonic()
            home = SIGN["B"] * RATIO["B"] * circle(turn)
            keeper.go({"A": 0.0, "B": home, "C": 0.0}, 60)
            if home:                                # it turned round a few times: count from here again
                brick.zero(PORT["B"])
                keeper = Keeper(brick, brick.look()[0])
            return keeper
        if said != "new":
            print("Not confirmed: nothing moves.")
            return None
    ask("HOLD THE ARM: the motors let go now. Press Enter. ")
    brick.stop(hold=False)
    print("Set the arm upright, the screen level and facing forward. KEEP HOLDING IT.")
    if ask('Type "ready" when it stands like that and may move: ').strip().lower() != "ready":
        print("Not confirmed: nothing moves.")
        return None
    brick.zero()
    remember_position(brick)
    keeper = Keeper(brick)
    print("The motors hold now. Let go SLOWLY and keep your hand under the arm.")
    keeper.wait(4)
    return keeper


def hold(brick, ask=input, key=key):
    """Only the stabiliser: the arm must stay upright."""
    keeper = start_position(brick, ask)
    if not keeper:
        return False
    for _ in range(100):
        keeper.tick()
        print(f"\rlean motor {keeper.now['C'] / RATIO['C']:6.1f} degrees beside upright, needs {keeper.power('C'):3.0f} % of its power  ", end="", flush=True)
    print("\nDone. HOLD THE ARM if it needs much power: the motors keep holding, but the PC does not help any more.")
    return True


TRIES = (               # port, name, what the user can answer: +1 is the first
    ("B", "TURN", "Seen from above, did it turn (c)lockwise or (a)nticlockwise?", "ca"),
    ("C", "LEAN", "Did the arm go (f)orward or (b)ackward?", "fb"),
    ("A", "HEAD", "Does the screen look more (u)p or more (d)own?", "ud"),       # head = lean - tilt: positive is up
)


def calibrate(brick, ask=input, key=key):
    """Gives the stabiliser, with the stand in the start position, or None."""
    keeper = start_position(brick, ask)
    if not keeper:
        return None
    found = {}
    for port, name, question, answers in TRIES:
        key(f"\n{name}, motor {port}: goes 5 degrees, and back after your answer. Press Enter.", "\r", keeper)
        while True:
            keeper.go({port: 5 * RATIO[port]})
            answer = key(f"{question} (r) = again, (q) = quit:", answers + "rq", keeper)
            keeper.go({port: 0})
            if answer != "r":
                break
        if answer == "q":
            print("Stopped. Nothing is saved.")
            return None
        found[port] = 1 if answer == answers[0] else -1
    SIGN.update(found)
    save()
    print(f"\nSaved in {SAVED}: {found}\nPositive turn = clockwise seen from above.")
    return keeper


ARROWS = {"H": "up", "P": "down", "K": "left", "M": "right", "I": "page up", "Q": "page down", "G": "home"}
KEYS = {                # key: axis (0 turn, 1 lean, 2 tilt) and stand degrees for one press
    "right": (0, 5.0), "left": (0, -5.0), "up": (1, 2.0), "down": (1, -2.0), "page down": (2, 3.0), "page up": (2, -3.0),
}


def pressed():
    """The key that was pressed, or ""."""
    if not msvcrt.kbhit():
        return ""
    k = msvcrt.getwch()
    if k in "\0\xe0" and msvcrt.kbhit():
        return ARROWS.get(msvcrt.getwch(), "?")
    if k == "\x03":
        raise KeyboardInterrupt
    if k in KEYS:
        return k
    return k.lower()


def manual(brick, ask=input, key=key, pressed=pressed):
    """Moves with the keys. True when it ended in the start position."""
    keeper = ready(brick, ask, key)
    if not keeper:
        return False
    print("""
  left / right         turn 5 degrees (right = clockwise seen from above)
  up / down            lean 2 degrees forward / back
  page up / page down  screen 3 degrees up / down
  space                STOP: stay here
  home                 back to the start position
  q                    back to the start position and end
  Ctrl+C               stop all motors and end, without going back
""")
    want = [0.0, 0.0, 0.0]
    keeper.motion = motion = Motion(MANUAL_SPEED, MANUAL_RAMP)
    motion.move = lambda t: tuple(want)
    note, leaving, still = "", False, 0
    while True:
        keeper.tick()
        k = pressed()
        if k:
            note, leaving = "", k == "q"
        if k in KEYS:
            axis, step = KEYS[k]
            if axis == 1 and step > 0 and keeper.load > HEAVY:
                note = "too heavy to lean further"
            elif abs(want[axis] + step - motion.pose[axis]) > 3 * abs(step):        # a key that is held down must not run far ahead
                note = "wait"
            else:
                asked = want[:]
                asked[axis] += step
                want[:] = limit(*asked)
                if abs(want[axis] - asked[axis]) > 0.01:
                    note = "limit"
        elif k == " ":
            want[:] = motion.pose
            motion.speed = [0.0, 0.0, 0.0]
            motion.last = tuple(want)
            note = "stopped"
        elif k in ("home", "q"):
            want[:] = 0.0, 0.0, 0.0
        turn, lean, tilt = keeper.pose()
        print(f"\rturn {turn:6.1f}  lean {lean:5.1f}  tilt {tilt:5.1f}  head {lean - tilt:5.1f}  lean motor {keeper.load:3.0f} %  {note:26}", end="", flush=True)
        still = still + 1 if all(abs(x) < 0.3 for x in motion.pose) and all(abs(n) <= 4 for n in keeper.now.values()) else 0
        if leaving and still > 5:
            print("\nBack in the start position. The motors hold their place; the brick falls asleep after a while and then lets go.")
            return True


def ready(brick, ask, key):
    """The stabiliser in the start position, with known directions, or None."""
    if not os.path.exists(SAVED):
        print("The directions are not known yet: first the calibration.")
        return calibrate(brick, ask, key)
    return start_position(brick, ask)


def back(keeper):
    """To the start position, from wherever it is."""
    last = keeper.motion
    keeper.motion = motion = Motion(MANUAL_SPEED, MANUAL_RAMP)
    motion.pose = last.pose[:]
    home = circle(motion.pose[0])
    motion.move = lambda t: (home, 0.0, 0.0)
    motion.rebase()
    still, began, there = 0, keeper.time, motors(home, 0, 0)
    while still < 6:
        keeper.tick()
        still = still + 1 if all(abs(x - h) < 0.3 for x, h in zip(motion.pose, (home, 0, 0))) and all(abs(keeper.now[p] - there[p]) <= 4 for p in PORT) else 0
        if keeper.time - began > 60:
            keeper.stuck(f"the stand does not get back to the start position: {keeper.now}")
    keeper.motion = None
    keeper.goal = dict(keeper.path)
    if home:                                        # it turned round a few times: the next time it counts from here
        keeper.brick.zero(PORT["B"])


def weigh(brick, ask=input, key=key, pressed=pressed, keeper=None):
    """Leans forward slowly, 2 degrees at a time, as far as the motor carries the arm with at most HEAVY percent. Saves how far that is."""
    global SAFE_LEAN
    keeper = keeper or ready(brick, ask, key)
    if not keeper:
        return None
    print("\nIn 4 seconds it measures how far the arm can lean: slowly to 30 degrees. HAND UNDER THE ARM. Any key stops it.")
    keeper.wait(4)
    keeper.motion = motion = Motion(MANUAL_SPEED, MANUAL_RAMP)
    lean, good = [0.0], 0.0
    motion.move = lambda t: (0.0, lean[0], 0.0)
    while lean[0] < 30:
        lean[0] += 2
        began = keeper.time
        while abs(motion.pose[1] - lean[0]) > 0.1 or keeper.time - began < 1.5:
            keeper.tick()
            if pressed():
                print("\nStopped by you. Nothing is saved.")
                back(keeper)
                return None
            if keeper.time - began > 10:
                keeper.stuck("the arm does not get further forward")
        print(f"lean {keeper.pose()[1]:4.1f} degrees: {keeper.load:3.0f} % power")
        if keeper.load > HEAVY:
            break
        good = lean[0]
    back(keeper)
    SAFE_LEAN = good
    save()
    print(f"It may lean to {good:.0f} degrees. Saved.")
    return keeper


def head_end(brick, keeper, body, why):
    """The head cannot get further. All motors stand still already. Keeps away from that place from now on, and goes on from here."""
    global HEAD
    now = brick.look()[0]
    turn, lean, head = (SIGN[p] * now[p] / RATIO[p] for p in "BCA")
    low, high = HEAD
    if head > 10:
        high = min(high, head - 2)
    elif head < 0:
        low = max(low, head + 2)
    if (low, high) == HEAD or high < 10 or high < body.highest - 5:
        raise why                       # not an end, or it got further before: something is wrong
    HEAD = (low, high)
    save()
    print(f"\nSTOPPED: {why}\nThe head stays between {low:.0f} and {high:.0f} degrees from now on (saved), and Nova goes on. "
          "Does something touch or pull there, the phone or a cable?")
    keeper.log.close()
    keeper = Keeper(brick, now)
    body.pose, body.speed = list(limit(turn, lean, lean - head)), [0.0, 0.0, 0.0]
    body.rebase()
    keeper.motion = body
    return keeper


def nova(brick, ask=input, key=key, pressed=pressed, hear=None, answer=None):
    """Nova moves the stand: the status of her face, and toward the user. True when it ended in the start position."""
    global FULL, MID
    FULL, MID = False, 0.0                          # full tracking lasts until the program ends
    keeper = ready(brick, ask, key)
    if keeper and SAFE_LEAN is None:
        keeper = weigh(brick, ask, key, pressed, keeper)
    if not keeper:
        return False
    if hear is None:
        box = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        box.bind(("127.0.0.1", PORT_NOVA))
        box.setblocking(False)
        tell_tray("NovaStandOn")
        who = [None]

        def hear():
            try:
                data, who[0] = box.recvfrom(4096)
                return data.decode("utf-8", "replace")
            except (BlockingIOError, ConnectionResetError):
                return ""

        def answer(text):
            try:
                box.sendto(text.encode(), who[0])
            except OSError:
                pass                    # who asked is gone already
    print("\nNova takes over now. Space = pause and go on, q = back to the start position and end, Ctrl+C = stop all motors.")
    keeper.motion = body = Body(SAFE_LEAN)
    began = keeper.time
    paused, ends, volts, leave = False, 0, [], False
    while True:
        try:
            keeper.tick()
        except Stuck as e:
            ends += 1
            if e.blocked != "A" or ends > 3:
                raise
            keeper = head_end(brick, keeper, body, e)
            keeper.tick()
        turn, lean, tilt = keeper.pose()
        body.tick(keeper.time, turn, tilt, lean)
        for _ in range(50):
            line = hear()
            if not line:
                break
            if '"quit"' in line:                         # "Stand stoppen" in the menu of the icon
                leave = True
                continue
            try:
                said = body.hear(line, keeper.time) if not (paused and '"body"' in line) else "no: she is paused with the space bar"
                if said:
                    print(f"\nasked to move: {line.strip()[:200]}\n{said}")
                    answer(said)
                if '"look"' in line:
                    keeper.log.write(f"{keeper.time - keeper.began:.2f}; {line.strip()}\n")
            except (ValueError, TypeError, IndexError, KeyError, AttributeError) as e:
                print(f"\na message that makes no sense: {e}")
        keeper.rest(body.resting and not paused)
        if keeper.load > HEAVY:                     # the arm got heavier than when it was weighed
            body.most = max(5.0, body.most - 0.5)
        k = "q" if leave else pressed()
        if keeper.time > 10 * len(volts) + began:
            volts.append(brick.battery()[0])
            if len(volts) > 2 and max(volts[-3:]) < LOW_BATTERY:        # three times: a motor that starts pulls it down for a moment
                print(f"\nThe battery is too low: {volts[-1]:.1f} volt. Going back to the start position. HOLD THE ARM and charge it.")
                k = "q"
        if k == " ":
            paused = not paused
            if paused:
                keeper.motion = None
                keeper.goal = dict(keeper.path)
            else:
                body.speed = [0.0, 0.0, 0.0]
                keeper.motion = body
        elif k == "q":
            keeper.rest(False)
            keeper.motion = body
            back(keeper)
            print("\nBack in the start position. Hold the arm: the brick falls asleep after a while and then lets go.")
            return True
        what = "PAUSED" if paused else "rests, motors off: " + ("".join(sorted(keeper.loose)) or "none") if body.resting else body.act + (", looks at you" if body.seen else ", searches" if body.lost is not None else "")
        print(f"\r{what:26} turn {turn:6.1f}  lean {lean:5.1f}  tilt {tilt:5.1f}  lean motor {keeper.load:3.0f} %  ", end="", flush=True)


TOLD = []


def tell_tray(name):
    """The icon next to the clock (tray.ratel) sees this name until the program ends."""
    if WINDOWS:
        ctypes.WinDLL("kernel32").CreateMutexW(None, False, name)
    else:
        seen = socket.socket(socket.AF_UNIX)
        seen.bind("\0" + name)
        seen.listen()
        TOLD.append(seen)


def moving(what):
    """Runs something that moves. However it ends, the motors are stopped. True when it went well."""
    brick = reach()
    try:
        return what(brick)
    except KeyboardInterrupt:
        print("\nStopped by you.")
    except Stuck as e:
        print(f"\nSTOPPED, HOLD THE ARM: {e}\nWhat happened is in {LOG}")
    except OSError as e:
        print(f"\nThe connection broke: {e}. The brick ends its last movement by itself.")
    finally:
        try:
            brick.stop()
        except OSError as e:
            print(f"STOP DID NOT ARRIVE ({e}): look at the stand, and take the battery out if it still moves.")
        brick.close()


def connect():
    brick = reach()
    try:
        volt, percent = brick.battery()
        print(f"connected. Battery {volt:.2f} V, {percent} %. Firmware {brick.firmware()}")
        brick.beep()
        times = []
        for _ in range(100):
            start = time.perf_counter()
            brick.battery()
            times.append(1000 * (time.perf_counter() - start))
        times.sort()
        print(f"beeped. Question and answer take {times[50]:.0f} ms, the slowest of 100 {times[-1]:.0f} ms; a command goes out every {1000 * SEND:.0f} ms")
    except OSError as e:
        sys.exit(f"The connection broke: {e}")
    finally:
        brick.close()


# ---------- dry run ----------

def dry(words):
    plan = [(s, 5.0) for s in MOVES if s not in STILL]
    if words:
        plan = [(s, float(n)) for s, n in zip(words[::2], words[1::2])]
        if len(words) % 2 or any(s not in MOVES for s, _ in plan):
            sys.exit("dry <status> <seconds> ... Statuses: " + " ".join(MOVES))
    motion = Motion()
    for status, seconds in plan:
        print(f"\n{status}\n   time |   turn   lean   tilt   head |  motor B  motor C  motor A")
        motion.show(status)
        for _ in range(round(seconds / SEND)):
            for _ in range(round(SEND / STEP)):
                motion.step()
            turn, lean, tilt = motion.pose
            m = motors(*motion.pose)
            print(f"{motion.now:7.1f} |{turn:7.1f}{lean:7.1f}{tilt:7.1f}{lean - tilt:7.1f} |{m['B']:9.0f}{m['C']:9.0f}{m['A']:9.0f}")


# ---------- check ----------

def test():
    global HEAD
    HEAD = (-10.0, 50.0)
    import random
    random.seed(1)
    near = 1e-6
    SIGN.update(A=1, B=1, C=1)
    lowest, highest = 99.0, -99.0

    # the bytes of a command, as in LEGO's manual
    assert number(20) == b"\x14" and number(-1) == b"\x3f" and number(880) == b"\x82\x70\x03" and reply_at(4) == b"\x64"

    # wrong wishes are clamped
    assert limit(500, 90, 0) == (150, 40, 0) and limit(-500, -5, 30) == (-150, 0, 10)
    assert motors(10, 20, -40) == {"B": 30, "C": 80, "A": 150}       # head would be 60: held at 50

    # any change at any moment: limits, speeds and ramps hold at every point of the path
    motion, top = Motion(), {}
    for _ in range(3000):
        motion.show(random.choice(list(MOVES)))
        for _ in range(random.choice((20, 100, 500)) * random.randrange(1, 11) // 10):
            before, speed = motion.pose[:], motion.speed[:]
            motion.step()
            turn, lean, tilt = motion.pose
            assert abs(turn) <= 150 + near and -near <= lean <= 40 + near and -10 - near <= lean - tilt <= 50 + near, motion.pose
            lowest, highest = min(lowest, lean - tilt), max(highest, lean - tilt)
            for i, axis in enumerate(AXES):
                v, a = abs(motion.pose[i] - before[i]) / STEP, abs(motion.speed[i] - speed[i]) / STEP
                assert v <= MAX_SPEED[axis] + near and a <= MAX_RAMP[axis] + near, (axis, v, a)
                top[axis] = max(top.get(axis, 0), v)

    # after the change the stand does what was asked
    for status, move in MOVES.items():
        motion, worst = Motion(), 0.0
        motion.show("idle")
        for _ in range(300):
            motion.step()
        motion.show(status)
        for n in range(1500):
            motion.step()
            t = motion.now - motion.began
            if t > BLEND + 0.3:
                worst = max(worst, *(abs(p - w) for p, w in zip(motion.pose, move(t))))
        assert worst < 1.0, (status, worst)
        print(f"{status:10} at most {worst:.2f} degrees beside the asked movement")
    print("highest speeds:", ", ".join(f"{a} {v:.0f}" for a, v in top.items()))
    print(f"head between {lowest:.1f} and {highest:.1f}")
    print("ok")


if __name__ == "__main__":
    what, *rest = sys.argv[1:] or [""]
    if what == "dry":
        dry(rest)
    elif what == "connect":
        connect()
    elif what == "calibrate":
        moving(calibrate)
    elif what == "manual":
        moving(manual)
    elif what == "nova":
        tell_tray("NovaStand")
        sys.exit(0 if moving(nova) else 1)      # 1: the window that the icon opened stays, with the reason
    elif what == "weigh":
        moving(weigh)
    elif what == "hold":
        moving(hold)
    elif what == "forget":
        HEAD = (-10.0, 50.0)
        save()
        print("Forgotten how far the head can get. The next time Nova finds it out again.")
    elif what == "test":
        test()
    else:
        print(__doc__)
