"""A pretend EV3 for the tests: it reads the real command bytes, drives its motors like LEGO's motor driver (d_pwm.c, every 2 ms)
and has an arm that gravity pulls down. With its own clock, so a test takes no real time."""
import math
import struct

import stand
from stand import clamp

TICK = 0.002
FULL = {"A": 1500.0, "B": 1020.0, "C": 1020.0}      # motor degrees per second without load
STALL = {"A": 0.12, "B": 0.40, "C": 0.40}           # Nm


class Motor:
    def __init__(self, port):
        self.port, self.angle, self.speed = port, 0.0, 0.0
        self.zero, self.base = 0, 0                 # where the two counters of the brick began
        self.state, self.power, self.goal, self.way, self.want, self.hold, self.old = "idle", 0.0, 0, 1, 0, 1, 0.0
        self.whole, self.idle, self.percent = 0, 1.0, 0.0
        self.blocked, self.creeps, self.locked, self.sum = False, False, False, 0

    def regulate(self, want, percent):
        """The speed regulator of the driver, with whole numbers. It never brakes in the direction of the step."""
        gain, slow = (4, 3) if self.port == "A" else (2, 4)
        off = want - int(percent)
        self.sum = int(self.sum * 9 / 10) + int(off / slow)
        self.power = max(-10000, min(10000, self.power + gain * off + self.sum + 80 * (off - self.old)))
        self.old = off
        if self.power * want < 0:
            self.power = 0

    def drive(self):
        """One round of the motor driver."""
        whole = int(math.floor(self.angle))
        self.idle += TICK
        if whole != self.whole:             # the driver knows the speed only from the time between two counts
            self.percent = clamp(100 * (whole - self.whole) / self.idle / FULL[self.port], -100, 100)
            self.whole, self.idle = whole, 0.0
        elif self.idle > 0.1:
            self.percent = 0.0
        count, percent = whole - self.base, self.percent
        if self.state == "hold":
            self.power = max(-10000, min(10000, -400 * count))
        elif self.state == "step":
            left = (self.goal - count) * self.way
            near = int(percent) * self.way // (3 if self.port == "A" else 2)
            if self.creeps and (self.locked or left - near <= 0) and left > 0:      # a step without a last part ends at 1 or 2 % speed
                self.locked = True
                self.regulate(self.way if left > 5 else left * self.way, percent)
            elif left > 0:
                self.regulate(self.want, percent)
            else:
                self.base += self.goal
                self.power, self.state = 0, "hold" if self.hold else "idle"
        elif self.state == "idle":
            self.power = 0


class World(stand.Brick):
    """load: Nm that the arm needs when it lies flat. ahead: degrees that its weight is in front of the axle when upright."""

    def __init__(self, load=0.35, ahead=10.0, friction=0.03, kinds=(8, 7, 7), delay=0.057, holds=True):
        self.m = {p: Motor(p) for p in "ABC"}
        self.load, self.ahead, self.friction, self.kinds_, self.delay = load, ahead, friction, kinds, delay
        self.head = 0.045           # friction of the head motor, in Nm
        self.volt = 7.9
        self.stick = 1.0            # how much more it takes to start a motor than to keep it going; the real ones: 2 to 3
        self.end = None             # motor degrees where the head cannot get further
        self.on = 4000.0            # seconds that the brick was on already
        self.holds = holds         # False: a brick that lets go after each step
        self.now, self.log, self.track, self.forward, self.lost = 0.0, [], [], -1, False     # forward: which way motor C goes for forward

    # its clock takes the place of the module time
    def monotonic(self):
        return self.now

    def time(self):
        return 1.8e9 + self.now

    def sleep(self, seconds):
        for _ in range(round(seconds / TICK)):
            self.now += TICK
            for p, m in self.m.items():
                m.drive()
                if m.state == "hold" and not self.holds:
                    m.power = 0
                torque = STALL[p] * m.power / 10000 * (1 - m.speed / FULL[p] * (1 if m.power > 0 else -1)) if m.power else 0.0
                inertia, rub = 4e-5 + {"A": 1.2e-4, "B": 7e-4, "C": 0}[p], self.head if p == "A" else 0.01     # the head carries the phone
                if p == "C":
                    lean = self.forward * m.angle / stand.RATIO["C"]
                    torque += self.forward * self.load * math.sin(math.radians(lean + self.ahead)) / stand.RATIO["C"]
                    inertia += self.load / 9.8 * 0.25 / stand.RATIO["C"] ** 2
                    rub = max(rub, self.friction)
                push = torque * TICK / inertia * 57.3
                drag = rub * TICK / inertia * 57.3 * (self.stick if m.speed == 0 else 1)
                v = m.speed + push
                m.speed = 0.0 if abs(v) <= drag or m.blocked else v - math.copysign(drag, v)
                m.angle += m.speed * TICK
                if p == "A" and self.end is not None and abs(m.angle) > self.end:       # something is in the way of the head
                    m.angle, m.speed = math.copysign(self.end, m.angle), 0.0
                if p == "C" and abs(m.angle) > 416:     # on the table
                    m.angle, m.speed = math.copysign(416, m.angle), 0.0
            self.track.append(self.lean())

    def lean(self):
        return self.forward * self.m["C"].angle / stand.RATIO["C"]

    def ask(self, command, size=0):
        self.sleep(self.delay / 2)
        if self.lost:
            raise OSError("lost")
        out = self.run(command)
        assert len(out) == size, (command.hex(" "), out)
        self.sleep(self.delay / 2)
        return out

    def tell(self, command):
        if self.lost:
            raise OSError("lost")
        self.run(command)

    def close(self):
        pass

    def run(self, c):
        i, out = 0, b""

        def value():
            nonlocal i
            b = c[i]
            i += 1
            if b == 0x82:
                i += 2
                return struct.unpack("<h", c[i - 2:i])[0]
            assert b < 0x40, hex(b)
            return b - 64 if b & 0x20 else b
        while i < len(c):
            op = c[i]
            i += 1
            if op == 0x99:
                assert value() == 5 and value() == 0
                out += bytes([self.kinds_[value() - 16], 0])
                i += 2
                continue
            if op == 0x8F:
                out += struct.pack("<I", int((self.now + self.on) * 1e6) % 2 ** 32)
                i += 1
                continue
            if op == 0x81:                  # battery: volt, percent
                out += struct.pack("<f", self.volt) if c[i] == 1 else b"\x50"
                i += 2
                continue
            if op == 0x90:
                out += b"\x1e"
                i += 1
                continue
            assert value() == 0
            who = value()
            if op == 0xB3:
                m = self.m["ABC"[who]]
                out += struct.pack("<i", int(math.floor(m.angle)) - m.zero)
                i += 1
                continue
            hit = [self.m[p] for p in "ABC" if stand.PORT[p] & who]
            if op == 0xA9:
                out += bytes([any(m.state == "step" for m in hit)])
                i += 1
            elif op == 0xA3:
                hold = value()
                self.log.append(("stop", hold))
                for m in hit:
                    m.state, m.power, m.base = "hold" if hold else "idle", 0, int(math.floor(m.angle))
            elif op in (0xA2, 0xB2):
                for m in hit:
                    if op == 0xA2:
                        m.base = int(math.floor(m.angle))
                    else:
                        m.zero = int(math.floor(m.angle))
            elif op == 0xAE:
                speed, up, const, down, hold = value(), value(), value(), value(), value()
                steps = up + const + down
                assert len(hit) == 1 and speed and steps > 0
                self.log.append(("move", hit[0].port))
                for m in hit:
                    m.state, m.hold, m.want, m.old = "step", hold, speed, 0.0
                    m.creeps, m.locked, m.sum = not down, False, 0
                    m.way = 1 if speed > 0 else -1
                    m.goal = steps * m.way
            else:
                assert op == 0xA6, hex(op)
        return out
