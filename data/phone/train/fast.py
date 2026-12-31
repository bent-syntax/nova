"""train.py with several workers: python fast.py. Finished parts in cache\\ are kept, train.py does the last steps."""
import ctypes, os, sys, time, zipfile
from concurrent.futures import ProcessPoolExecutor, ThreadPoolExecutor, as_completed

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import numpy as np
import train as t

WORKERS, STREAMS = 3, 4
t.THREADS = 4


def low():
    k = ctypes.windll.kernel32
    k.SetPriorityClass(ctypes.c_void_p(-1), 0x4000)
    real = np.savez

    def savez(path, **kw):                      # a stopped worker must not leave half a file
        tmp = str(path)[:-4] + ".tmp.npz"
        real(tmp, **kw)
        os.replace(tmp, path)
    np.savez = savez


def job(kind, *a):
    start = time.time()
    if kind == "speech":
        t.make_speech(*a)
    elif kind == "head":
        for _ in t.make_model(*a):
            pass
    else:
        with ThreadPoolExecutor(t.THREADS) as pool:
            for _ in {"pos": lambda: t.make_features("pos", a[0], pool), "neg": lambda: t.make_features("neg", a[0], pool),
                      "test": lambda: t.make_test(a[0], pool), "real": lambda: t.make_real(pool), "dutch": lambda: t.make_dutch(pool)}[kind]():
                pass
    return f"{kind} {a} {time.time() - start:.0f} s"


def fetch(url, name, *part):
    for i in range(30):
        try:
            return t.get(url, name, *part)
        except Exception as e:
            err = e
            time.sleep(10)
    raise err


def run(pool, jobs):
    for f in as_completed([pool.submit(job, *j) for j in jobs]):
        print(time.strftime("%H:%M:%S"), f.result(), flush=True)


def main():
    low()
    ctypes.windll.kernel32.SetThreadExecutionState(0x80000001)      # no standby while this runs
    C = t.CACHE
    done = lambda name: (C / name).exists()
    for f in list(C.glob("*.tmp.np*")) + list(C.glob("*.part")):
        f.unlink()
    for f in C.glob("*.npz"):
        if not zipfile.is_zipfile(f):
            print("half a file, made again:", f.name)
            f.unlink()
    net = ThreadPoolExecutor(STREAMS)
    small = [net.submit(fetch, t.FLEURS + f"{c}/train.tsv", f"{c}.tsv") for c in ("nl_nl", "en_us")]
    for v in t.PIPER:
        if not (t.VOICES / f"{v}.onnx").exists():
            lang, speaker, size = v.split("-")
            url = f"{t.HF}rhasspy/piper-voices/resolve/main/{v[:2]}/{lang}/{speaker}/{size}/{v}.onnx"
            small += [net.submit(fetch, url + ".json", f"{v}.onnx.json"), net.submit(fetch, url, f"{v}.onnx")]
    real = {p: net.submit(fetch, t.FLEURS + f"nl_nl/audio/{p}.tar.gz", f"fleurs_{p}.tar.gz") for p in ("dev", "test")}
    valid = net.submit(fetch, t.FEAT + "validation_set_features.npy", "validation.npy")

    def piece(i):
        at = 128 + int(t.rng_for("acav", i).integers(t.ACAV_ROWS - t.ACAV_SIZE)) * 3072
        return fetch(t.FEAT + "openwakeword_features_ACAV100M_2000_hrs_16bit.npy", f"acav_{i}.f16", at, at + t.ACAV_SIZE * 3072 - 1)
    mined = lambda i: i >= t.ACAV_PARTS and done("neg_mined_%d_%02d.npy" % divmod(i - t.ACAV_PARTS, t.MINE_PARTS))
    pieces = {i: net.submit(piece, i) for i in range(t.ACAV_PARTS + t.ROUNDS * t.MINE_PARTS) if not mined(i)}
    [f.result() for f in small]

    parts = list(t.shards())
    with ProcessPoolExecutor(WORKERS, initializer=low) as pool:
        run(pool, [("speech", *s) for s in parts if not done(f"speech_{s[0]}.npz")])
        [f.result() for f in real.values()]
        run(pool, [(sign, s) for s, n, a, _ in parts if a < t.PIPER[n][1] for sign in ("pos", "neg") if not done(f"{sign}_{s}.npy")]
            + [("test", s) for s, n, _, b in parts if b > t.PIPER[n][1] and not done(f"test_{s}.npz")]
            + [j for j, name in ((("real",), "neg_real.npy"), (("dutch",), "test_dutch.npy")) if not done(name)])
        [pieces[i].result() for i in range(t.ACAV_PARTS)]
        if not done("head_0_0.bin"):
            run(pool, [("head", 0, 0)])
        for turn in range(t.ROUNDS):
            for i in range(t.MINE_PARTS):
                n = t.ACAV_PARTS + turn * t.MINE_PARTS + i
                if n in pieces:
                    pieces[n].result()
                    t.mine(turn, i)
            print(time.strftime("%H:%M:%S"), "mined", turn, flush=True)
            run(pool, [("head", turn + 1, s) for s in range(t.HEADS if turn + 1 == t.ROUNDS else 1) if not done(f"head_{turn + 1}_{s}.bin")])
    valid.result()
    sys.argv = ["train.py"]
    t.main()


if __name__ == "__main__":
    main()
