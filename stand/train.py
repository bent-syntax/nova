"""She learns to move well: python train.py, with the laptop camera looking at the whole stand and nobody moving in the picture.

She does each move at several speeds. The camera sees what the motors cannot count: shaking on the way and swinging after the stop. The best speed
is saved (TRAINED in stand.py). A gesture that is hardly visible gets larger. It takes about 2 minutes. Any key stops it.
A few small pictures of each move are kept in the folder train, on this PC only.
"""
import os
import statistics
import threading
import time

import stand

TRIES = {"turn": (2.5, 3.0), "look": (2.5, 3.0, 3.5), "lean": (8.0, 12.0, 17.0, 23.0)}      # only speeds with which following passes test_nova.py: faster looks fine to a camera, but overshoots the user
SIZE = {"turn": 30, "look": 15, "lean": 10}
SEEN = 2                # a gesture must move the picture this many times more than the noise of the camera
PICTURES = os.path.join(stand.HERE, "train")


class Camera:
    """How much the picture moves, all the time: seen is a list of (time, pixels per picture)."""

    def __init__(self, number=0):
        import cv2
        self.cv2, self.seen, self.small, self.on = cv2, [], [], True
        self.film = cv2.VideoCapture(number, cv2.CAP_DSHOW if stand.WINDOWS else cv2.CAP_V4L2)
        self.film.set(3, 640)
        self.film.set(4, 360)
        if not self.film.read()[0]:
            raise OSError("the laptop camera gives no picture: is another program using it?")
        self.job = threading.Thread(target=self.look, daemon=True)
        self.job.start()

    def look(self):
        old = None
        while self.on:
            ok, picture = self.film.read()
            if not ok:
                continue
            t = time.monotonic()
            grey = self.cv2.GaussianBlur(self.cv2.cvtColor(self.cv2.resize(picture, (320, 180)), self.cv2.COLOR_BGR2GRAY), (5, 5), 0)
            if old is not None:
                flow = self.cv2.calcOpticalFlowFarneback(old, grey, None, 0.5, 3, 15, 2, 5, 1.1, 0)
                far = sorted(((flow ** 2).sum(axis=2) ** 0.5).ravel().tolist())
                self.seen.append((t, statistics.fmean(far[-len(far) // 20:])))       # the twentieth of the picture that moves most: the stand
            old = grey
            self.small = self.small[-300:] + [(t, self.cv2.resize(picture, (320, 180)))]

    def moved(self, start, end):
        return [v for t, v in self.seen if start <= t < end]

    def keep(self, name, start, end):
        """Eight pictures of a move, next to each other."""
        film = [p for t, p in self.small if start <= t < end]
        if len(film) >= 8:
            os.makedirs(PICTURES, exist_ok=True)
            some = [film[i * (len(film) - 1) // 7] for i in range(8)]
            self.cv2.imwrite(os.path.join(PICTURES, name + ".jpg"), self.cv2.vconcat([self.cv2.hconcat(some[:4]), self.cv2.hconcat(some[4:])]))

    def close(self):
        self.on = False
        self.job.join(2)
        self.film.release()


def shaking(seen):
    """How unevenly the picture moved, in pixels: each picture against the mean of the five around it."""
    if len(seen) < 8:
        raise OSError("the camera gave too few pictures")
    return statistics.mean(abs(seen[i] - statistics.mean(seen[i - 2:i + 3])) for i in range(2, len(seen) - 2))


def train(brick, camera, ask=input, key=stand.key, pressed=stand.pressed):
    keeper = stand.ready(brick, ask, key)
    if not keeper:
        return None
    if stand.SAFE_LEAN is None:
        print("First run: python stand.py nova. That measures how far the arm can lean.")
        return None
    clock = stand.time
    keeper.motion = body = stand.Body(stand.SAFE_LEAN)

    def run(seconds):
        end = keeper.time + seconds
        while keeper.time < end:
            keeper.tick()
            turn, lean, tilt = keeper.pose()
            body.tick(keeper.time, turn, tilt, lean)
            if pressed():
                raise KeyboardInterrupt
        return keeper.time

    def do(move, amount, seconds):
        """Gives when it began and when it ended."""
        start = clock.monotonic()
        said = body.ask([{"move": move, "amount": amount, "seconds": 60}])
        if not said.startswith("ok"):
            raise ValueError(said)
        return start, run(seconds)

    print("Training. HAND NEAR THE ARM, and stay out of the picture of the laptop camera. Any key stops all motors.")
    run(0.5)
    do("home", 0, 3)
    start, end = do("still", 0, 3)
    noise = statistics.mean(camera.moved(start, end))
    for move, speeds in TRIES.items():
        marks = {}
        for speed in speeds:
            stand.TRAINED[move] = speed
            if move == "lean":
                body.top["lean"], body.ramp["lean"] = speed, 1.5 * speed
            parts = []
            for way in (1, -1):
                amount = SIZE[move] * way if move != "lean" else SIZE[move] * (way > 0)
                start, end = do(move, amount, 4.5)
                rest = statistics.mean(camera.moved(end - 1.5, end))            # it must stand still again by then
                parts.append(shaking(camera.moved(start, end - 1.5)) + max(0.0, rest - noise))
                if way > 0:
                    camera.keep(f"{move} {speed:g}", start, end)
            marks[speed] = sum(parts) / 2
        least = min(marks.values())
        best = max(s for s, m in marks.items() if m <= 1.25 * least + 0.02)     # as fast as it can without shaking clearly more
        stand.TRAINED[move] = best
        body.top["lean"], body.ramp["lean"] = stand.TRAINED["lean"], 1.5 * stand.TRAINED["lean"]
        print(f"\n{move}: " + ", ".join(f"speed {s:g} shakes {m:.2f}" for s, m in marks.items()) + f". Keeps {best:g}.")
        do("home", 0, 3)
    for move, (_, seconds) in stand.GESTURES.items():
        for size in (1.0, 1.4, 1.8):
            stand.TRAINED[move] = size
            start = clock.monotonic()
            body.ask([{"move": move}, {"move": "still"}])
            end = run(seconds)
            seen = statistics.mean(camera.moved(start, end)) / max(noise, 0.01)
            camera.keep(move, start, end)
            do("home", 0, 2)
            if seen >= SEEN:
                break
        print(f"\n{move}: size {size:g}, the picture moves {seen:.1f} times more than the noise" + ("." if seen >= SEEN else ": hardly visible for this camera."))
    stand.save()
    stand.back(keeper)
    print(f"\nLearned and saved: {stand.TRAINED}")
    return stand.TRAINED


def main():
    camera = Camera()
    before = dict(stand.TRAINED)
    try:
        stand.moving(lambda brick: train(brick, camera))
    finally:
        camera.close()
    if stand.TRAINED == before:
        print("Nothing changed.")


if __name__ == "__main__":
    main()
