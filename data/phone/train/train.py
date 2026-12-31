"""Trains the phone's wake word head on synthetic speech. See README.md.

Every finished step is kept in cache\\, so it can be stopped and started again until it prints ALL DONE.
    python train.py [--seconds 100]
"""
import argparse, csv, ctypes, io, json, os, pickle, sys, tarfile, time, urllib.request, wave, zlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

os.environ["OPENBLAS_NUM_THREADS"] = "4"      # before numpy: every thread costs memory
import numpy as np
from scipy.io import wavfile
from scipy.signal import butter, fftconvolve, resample, sosfilt

import wake

HERE = Path(__file__).resolve().parent
CACHE, ASSETS, TEST = HERE / "cache", HERE.parent / "assets", HERE.parent / "test"
windows16 = wake.windows16
VOICES = HERE.parent.parent / "voices"
HF = "https://huggingface.co/"
FEAT = HF + "datasets/davidscripka/openwakeword_features/resolve/main/"
FLEURS = HF + "datasets/google/fleurs/resolve/main/data/"
THREADS, SR = 4, 16000

# nl_NL-mls-medium (52 Dutch speakers) is left out on purpose: it babbles in short phrases. Instead the English
# voices with many speakers say half of their clips with Dutch sounds, marked "en+nl".
# voice: (language, how many speakers train, how many test, wake clips per speaker)
PIPER = {
    "nl_BE-nathalie-medium": ("nl", 1, 0, 300), "nl_BE-flemishguy-medium": ("nl", 1, 0, 300),
    "nl_NL-pim-medium": ("nl", 1, 0, 200), "nl_NL-alex-medium": ("nl", 1, 0, 200),
    "nl_BE-rdh-medium": ("nl", 0, 1, 180), "nl_NL-ronnie-medium": ("nl", 0, 1, 180),
    "en_US-libritts_r-medium": ("en", 240, 40, 12), "en_GB-vctk-medium": ("en", 85, 24, 24),
    "en_US-l2arctic-medium": ("en", 18, 6, 30),
}
PREFIX = {
    "nl": {"Nova": "", "hey Nova": "hˈeːi", "yo Nova": "jˈoː", "ja Nova": "jˈaː",
           "hé Nova": "hˈeː", "ey Nova": "ˈeːi"},
    "en": {"Nova": "", "hey Nova": "hˈeɪ", "yo Nova": "jˈoʊ", "ja Nova": "jˈɑː",
           "hé Nova": "hˈɛ", "ey Nova": "ˈeɪ"},
}
# Long and short last a, now and then the English o or a v that sounds like f.
NAME = {"nl": ["nˈoːvaː"] * 6 + ["nˈoːvɑ"] * 3 + ["nˈoːfaː"], "en": ["nˈoʊvə"] * 2 + ["nˈəʊvə"]}
# "over" after an n ("dan over", "run over") is nearly the same sound, so it is in here often.
HARD = {
    "nl": """over|dan over|en over|gaan over|het gaat over|ben over|in over|en over een uur|dan over morgen|zijn over|van over|aan over|
ja over|overal|overmorgen|oven|de oven|een oven|nota|de nota|notaris|Nora|hey Nora|Noah|hey Noah|hé Noah|yo Noah|ja Noah|Nola|
november|in november|innovatie|innovatief|renovatie|renoveren|novelle|nooit|ja nooit|nooit van|nou|nou ja|nou van|no|nog|nog wat|nog van|
ja nog|hey nog|noten|noden|nodig|ja nodig|zo van|ja zo van|sofa|Eva|hey Eva|oma|hey oma|opa|Jonas|Rosa|Fiona|nonkel|
loven|boven|naar boven|geloven|woonkamer|goed zo|hoe dan|ja|hey|hé|yo|ja maar|hey daar|hé wacht|ja natuurlijk|motor|foto|auto|noorden""",
    "en": """over|run over|come on over|been over|in over|an over|on over|and over|when over|over and over|no|no way|no but|no of course|
know of a|know about|I know a|no one|nobody|Noah|hey Noah|yo Noah|Nora|hey Nora|Nolan|novel|a novel|novels|November|novice|nerve|never|
innovate|innovation|renovate|another|mother of a|clover|rover|Range Rover|Dover|moreover|sofa|soda|yoga|Toyota|Nokia|Motorola|quota|
nothing|noted|notice|normal|yeah|hey|yo|hey there|yes but|hey guys|hey Eva|Eva|hey no|yo no|hey now|yeah no|yeah now|nose|
Alexa|hey Google|okay Google|hey Siri|computer|go for a|so far|loafer|gopher|snow far|own a|phone a|stone of a""",
}
COMMANDS = {
    "nl": """doe het licht aan|hoe laat is het|zet de muziek wat zachter|wat voor weer wordt het morgen|speel iets rustigs|
kan je mij helpen|bel me over tien minuten|zet een timer van vijf minuten|wat staat er op mijn agenda|vergrendel de computer|
welterusten|goeiemorgen|stop maar|wie is dat|open de browser|ben je daar|luister eens|stuur een bericht""",
    "en": """turn on the lights|what time is it|lower the volume|what is the weather tomorrow|play some music|can you help me|
call me in ten minutes|set a timer for five minutes|what is on my calendar|lock the computer|good night|good morning|
stop that|who is that|open the browser|are you there|listen|send a message""",
}
split = lambda s: [w.strip() for w in s.replace("\n", "").split("|") if w.strip()]
HARD, COMMANDS = ({k: split(v) for k, v in d.items()} for d in (HARD, COMMANDS))
ACAV_ROWS, ACAV_PARTS, ACAV_SIZE = 5_625_000, 14, 20_000
MINE_PARTS, ROUNDS, HEADS = 60, 3, 3      # the last round trains 3 heads, wake.bin is their average


def rng_for(*key):
    return np.random.default_rng(zlib.crc32(repr(key).encode()))


def get(url, name, first=None, last=None):
    """Downloads into cache\\name once; first/last ask for a byte range."""
    path = CACHE / name
    if not path.exists():
        req = urllib.request.Request(url, headers={} if first is None else {"Range": f"bytes={first}-{last}"})
        tmp = path.with_suffix(".part")
        with urllib.request.urlopen(req, timeout=60) as r, open(tmp, "wb") as f:
            while block := r.read(1 << 20):
                f.write(block)
        if first is not None and tmp.stat().st_size != last - first + 1:
            raise OSError(f"{name}: wrong size")
        tmp.replace(path)
    return path


def sentences(lang):
    code = {"nl": "nl_nl", "en": "en_us"}[lang]
    rows = get(FLEURS + f"{code}/train.tsv", f"{code}.tsv").read_text("utf8").splitlines()
    return sorted({r.split("\t")[2] for r in rows if 20 < len(r.split("\t")[2]) < 110})


# ---------------------------------------------------------------- speech
def load_voice(name):
    from piper_tts import PiperVoice
    lang, country = name[:2], name[:5]
    url = f"{HF}rhasspy/piper-voices/resolve/main/{lang}/{country}/{name.split('-')[1]}/{name.split('-')[2]}/{name}.onnx"
    path = VOICES / f"{name}.onnx"
    if not path.exists():
        get(url + ".json", f"{name}.onnx.json")
        path = get(url, f"{name}.onnx")
    voice = PiperVoice.load(path)
    voice.session = wake.session(path, THREADS)
    return voice


def say(voice, speaker, text, rng):
    from piper_tts import SynthesisConfig
    cfg = SynthesisConfig(speaker_id=speaker, length_scale=float(rng.uniform(.7, 1.3)),
                          noise_scale=float(rng.uniform(.4, .9)), noise_w_scale=float(rng.uniform(.4, 1)))
    a = np.concatenate([c.audio_float_array for c in voice.synthesize(text, cfg)])
    a = resample(a, int(len(a) * SR / voice.config.sample_rate))
    loud = np.flatnonzero(np.abs(a) > .008 * np.abs(a).max())     # cut the silence, so the end is known
    return (a[loud[0]:loud[-1] + 1] / np.abs(a).max() * 32000).astype(np.int16)


def shards():
    """Pieces of work of about a minute: (piece name, voice, from speaker, to speaker)."""
    for name, (_, n_train, n_test, per_speaker) in PIPER.items():
        size = max(300 // per_speaker, 1)
        for a in range(0, n_train + n_test, size):
            yield f"{name}_{a:03d}", name, a, min(a + size, n_train + n_test)


def make_speech(shard, name, first, last):
    """Clips of some speakers of one Piper voice: phrases, look-alikes, commands and sentences."""
    lang, n_train, n_test, per_speaker = PIPER[name]
    voice = load_voice(name)
    own_accent = voice.config.espeak_voice
    speakers = rng_for("speakers", name).permutation(max(voice.config.num_speakers, 1))
    rng = rng_for("speech", shard)
    clips, info = [], []
    for i in range(first, last):
        spk = speakers[i]
        part = "test" if i >= n_train else "train"
        jobs = []
        accents = [lang, "nl"]                              # the same thing twice for a Dutch voice
        for j in range(per_speaker):
            accent = accents[j // 6 % 2]
            phrase = list(PREFIX[accent])[j % 6]
            before = PREFIX[accent][phrase]
            sep = (", " if rng.random() < .15 else " ") if before else ""
            sound = str(rng.choice(NAME[accent]))
            jobs.append(("wake", phrase, f"[[ {before}{sep}{sound}{rng.choice(list('.?!,'))} ]]", sound, accent))
        n = max(per_speaker * 2 // 3, 8)
        for accent in accents:
            jobs += [("hard", t, t + str(rng.choice(list(".?!,"))), "", accent) for t in rng.choice(HARD[accent], n // 2)]
            jobs += [("command", t, t + ".", "", accent) for t in rng.choice(COMMANDS[accent], max(n // 8, 1))]
            jobs += [("sentence", t, t, "", accent) for t in rng.choice(sentences(accent), max(n // 6, 1))]
        for kind, label, text, sound, accent in jobs:
            voice.config.espeak_voice = own_accent if accent == lang else "nl"
            clips.append(say(voice, int(spk) if voice.config.num_speakers > 1 else None, text, rng))
            info.append((kind, label, sound, lang if accent == lang else f"{lang}+{accent}", part, f"{name}/{spk}"))
    np.savez(CACHE / f"speech_{shard}.npz", pcm=np.concatenate(clips),
             ends=np.cumsum([len(c) for c in clips]), info=np.array(info))


def speech(shard):
    d = np.load(CACHE / f"speech_{shard}.npz")
    return list(zip(np.split(d["pcm"], d["ends"][:-1]), d["info"].tolist()))


def fleurs(part):
    """Real Dutch recordings."""
    with tarfile.open(get(FLEURS + f"nl_nl/audio/{part}.tar.gz", f"fleurs_{part}.tar.gz")) as t:
        for m in t:
            if m.name.endswith(".wav"):
                sr, a = wavfile.read(io.BytesIO(t.extractfile(m).read()))
                assert sr == SR
                a = a.astype(np.float32)
                yield (a / max(np.abs(a).max(), 1e-9) * 32000).astype(np.int16)


# ---------------------------------------------------------------- the room
def noise(n, rng):
    """Noise with a random colour: hiss, fan, rumble, sometimes hum."""
    f = np.fft.rfftfreq(n, 1 / SR)
    spec = (rng.normal(size=len(f)) + 1j * rng.normal(size=len(f))) * np.maximum(f, 40) ** -rng.uniform(0, 1.4)
    if rng.random() < .3:
        spec *= 1 + 4 * np.exp(-((f - rng.uniform(100, 5000)) / rng.uniform(50, 1000)) ** 2)
    a = np.fft.irfft(spec, n)
    if rng.random() < .3:
        a *= 1 + .8 * np.sin(np.arange(n) / SR * 2 * np.pi * rng.uniform(.2, 5) + rng.uniform(0, 6))
    return a / a.std()


def room(a, rng, level, babble=None, easy=False):
    """Pitch-neutral room: echo, phone microphone, noise, loudness. level = loudness of the speech in int16 rms."""
    a = a.astype(np.float64)
    if rng.random() < (.5 if easy else .75):
        rt = rng.uniform(.15, .4 if easy else .8)
        t = np.arange(int(rt * SR)) / SR
        tail = rng.normal(size=len(t)) * np.exp(-6.9 * t / rt) * (t > .002)
        # direct sound against echo: far away means more echo
        tail *= 10 ** (-rng.uniform(3 if easy else -3, 15) / 20) / np.sqrt((tail ** 2).sum())
        tail[0] = 1
        a = fftconvolve(a, tail)[:len(a)]
    if rng.random() < .7:
        a = sosfilt(butter(1, [rng.uniform(60, 300), rng.uniform(3500, 7500)], "bandpass", fs=SR, output="sos"), a)
    speech_rms = np.sqrt((a ** 2)[np.abs(a) > .05 * np.abs(a).max()].mean()) if a.any() else 1
    snr = rng.uniform(15, 35) if easy else rng.uniform(0, 30)
    n = noise(len(a), rng)
    if babble is not None and rng.random() < .3:
        b = np.resize(babble, len(a)).astype(np.float64)
        n = n * .3 + b / max(b.std(), 1)
    a = a / speech_rms * level + n * level * 10 ** (-snr / 20)
    return np.clip(a, -32768, 32767).astype(np.int16)


def level(rng, easy=False):
    return float(np.exp(rng.uniform(np.log(400 if easy else 80), np.log(6000))))


def scene(clip, rng, others, easy=False):
    """A wake clip with something before and after it. Returns the audio and the sample where the phrase ends."""
    clip = resample(clip.astype(np.float32), int(len(clip) * rng.uniform(.87, 1.15)))
    other = lambda: others[rng.integers(len(others))]
    before = np.zeros(int(rng.uniform(2.2, 2.6) * SR), np.float32)
    if rng.random() < .3:                                   # was already talking
        o = other()[-len(before):]
        gap = int(rng.uniform(.15, .8) * SR)
        before = np.concatenate([before, o, np.zeros(gap)])[-len(before):]
    after = np.zeros(int(1.2 * SR), np.float32)
    if rng.random() < .55:                                  # goes straight on with the question
        gap = int(rng.uniform(0, .3) * SR)
        after = np.concatenate([np.zeros(gap), other(), after])[:len(after)]
    end = len(before) + len(clip)
    return room(np.concatenate([before, clip, after]), rng, level(rng, easy), other(), easy), end


# ---------------------------------------------------------------- features
def save(name, blocks):
    np.save(CACHE / f"{name}.tmp.npy", np.concatenate(blocks).astype(np.float16))
    (CACHE / f"{name}.tmp.npy").replace(CACHE / f"{name}.npy")


def pooled(pool, fn, items):
    """pool.map in small steps, so that a time limit can stop in between."""
    for i in range(0, len(items), 64):
        yield list(pool.map(fn, items[i:i + 64]))


def make_features(sign, name, pool):
    clips = [c for c in speech(name) if c[1][4] == "train"]
    others = [p for p, i in clips if i[0] in ("command", "sentence", "hard")]

    def positive(job):
        i, copy = job
        rng = rng_for("pos", name, i, copy)
        pcm, end = scene(clips[i][0], rng, others)
        last = -(-end // wake.CHUNK)                        # first step that has heard the whole phrase
        return windows16(wake.embed(pcm[:(last + 4) * wake.CHUNK], last - 16))

    def negative(job):
        i, copy = job
        rng = rng_for("neg", name, i, copy)
        pcm = clips[i][0]
        front = np.zeros(int(rng.uniform(1.2, 1.6) * SR), np.int16)
        nxt = others[rng.integers(len(others))] if rng.random() < .5 else front
        pcm = np.concatenate([front, pcm, np.zeros(int(rng.uniform(.1, .6) * SR), np.int16), nxt[:SR]])
        w = windows16(wake.embed(room(pcm, rng, level(rng), others[rng.integers(len(others))]), 8))
        return w[rng.integers(3)::3]

    fn, kinds, copies = {"pos": (positive, ("wake",), 8 if name.startswith("nl") else 4), "neg": (negative, ("hard", "command", "sentence"), 2)}[sign]
    jobs = [(i, c) for i, (_, k) in enumerate(clips) if k[0] in kinds for c in range(copies)]
    blocks = []
    for part in pooled(pool, fn, jobs):
        blocks += part
        yield
    save(f"{sign}_{name}", blocks)


def make_real(pool):
    """Real Dutch speech and pure noise as extra negatives."""
    def one(job):
        i, pcm = job
        rng = rng_for("real", i)
        return windows16(wake.embed(room(pcm, rng, level(rng)) if i % 2 else pcm, 8))[::4]

    def quiet(i):
        rng = rng_for("quiet", i)
        a = noise(SR * 12, rng) * np.exp(rng.uniform(np.log(.3), np.log(4000)))
        if i % 3 == 0:                                      # knocks and clicks
            for at in rng.integers(0, len(a) - 2000, 15):
                a[at:at + 2000] += noise(2000, rng) * np.exp(-np.arange(2000) / rng.uniform(20, 600)) * rng.uniform(100, 9000)
        return windows16(wake.embed(np.clip(a * (i % 40 != 0), -32768, 32767).astype(np.int16), 8))[::4]

    blocks = []
    for fn, jobs in ((one, list(enumerate(fleurs("dev")))), (quiet, list(range(300)))):
        for part in pooled(pool, fn, jobs):
            blocks += part
            yield
    save("neg_real", blocks)


def make_test(shard, pool):
    """Streams of speakers that were never trained on: embeddings per step, plus where the phrase ends."""
    clips = [c for c in speech(shard) if c[1][4] == "test"]
    others = [p for p, i in clips if i[0] != "wake"]

    def one(job):
        i, easy = job
        pcm, info = clips[i]
        rng = rng_for("test", shard, i, easy)
        if info[0] == "wake":
            pcm, end = scene(pcm, rng, others, easy)
            pcm = pcm[:len(pcm) // wake.CHUNK * wake.CHUNK]
        else:
            pcm, end = room(np.concatenate([np.zeros(SR * 2, np.int16), pcm, np.zeros(SR, np.int16)]), rng, level(rng)), 0
        return wake.embed(pcm), (*info, str(-(-end // wake.CHUNK)), "easy" if easy else "all")

    jobs = [(i, e) for i, (_, k) in enumerate(clips) for e in ((0, 1) if k[0] == "wake" else (0,))]
    embs, info = [], []
    for part in pooled(pool, one, jobs):
        embs += [p[0] for p in part]
        info += [p[1] for p in part]
        yield
    np.savez(CACHE / f"test_{shard}.npz", emb=np.concatenate(embs).astype(np.float16),
             ends=np.cumsum([len(e) for e in embs]), info=np.array(info))


def make_dutch(pool):
    """Real Dutch speech as one long stream, for the false alarm rate."""
    blocks = []
    for part in pooled(pool, wake.embed, list(fleurs("test"))):
        blocks += part
        yield
    save("test_dutch", blocks)


def acav(i):
    """A piece of openWakeWord's own 2000 hours of negatives, as (20000, 1536) numbers. That data is not the test data."""
    at = 128 + int(rng_for("acav", i).integers(ACAV_ROWS - ACAV_SIZE)) * 3072
    path = get(FEAT + "openwakeword_features_ACAV100M_2000_hrs_16bit.npy", f"acav_{i}.f16", at, at + ACAV_SIZE * 3072 - 1)
    return np.memmap(path, "<f2", "r", shape=(ACAV_SIZE, 1536))


def mine(turn, i):
    """Looks through a new piece for sound that the head of the last turn takes for Nova, and keeps only that."""
    number = ACAV_PARTS + turn * MINE_PARTS + i
    x = np.array(acav(number))
    (CACHE / f"acav_{number}.f16").unlink()
    head = load_head(turn)
    s = np.concatenate([head(x[k:k + 4000].astype(np.float32)) for k in range(0, len(x), 4000)])
    save(f"neg_mined_{turn}_{i:02d}", [x[s > .05]])


def load_head(turn, threshold=.5):
    """The head of this round. More heads become one: hidden units side by side, output = the average."""
    n, parts = 1536, []
    for f in sorted(CACHE.glob(f"head_{turn}_*.bin")):
        h, x = int(np.fromfile(f, "<i4", 2)[1]), np.fromfile(f, "<f4", offset=8)
        parts.append(np.split(x, np.cumsum([n, n, n * h, h, h])))
    mean, scale = parts[0][:2]                              # the same for all: same data
    w1 = np.concatenate([q[2].reshape(n, -1) for q in parts], 1)
    b1, w2 = (np.concatenate([q[i] for q in parts]) for i in (3, 4))
    x = [mean, scale, w1.ravel(), b1, w2 / len(parts), sum(q[5] for q in parts) / len(parts), [threshold]]
    path = CACHE / "try.bin"
    path.write_bytes(np.array(w1.shape, "<i4").tobytes() + np.concatenate(x).astype("<f4").tobytes())
    return wake.Head(path)


# ---------------------------------------------------------------- the head
def give_back_memory():
    """The feature files are mapped; without this Windows keeps up to 2 GB of them in memory for us."""
    k = ctypes.windll.kernel32
    k.SetProcessWorkingSetSize(ctypes.c_void_p(-1), ctypes.c_size_t(-1), ctypes.c_size_t(-1))


def make_model(turn, seed, hidden=128, epochs=12):
    from sklearn.neural_network import MLPClassifier
    import warnings
    warnings.filterwarnings("ignore")
    pos = [np.load(f, mmap_mode="r") for f in sorted(CACHE.glob("pos_*.npy"))]
    files = sorted(CACHE.glob("neg_*.npy"))
    neg = [np.load(f, mmap_mode="r") for f in files]
    # sound that already fooled a head counts most; false alarms count more than a missed 80 ms step
    weight = np.array([1] * len(pos) + [10 if "mined" in f.name else 3 for f in files] + [3] * ACAV_PARTS, np.float32)
    neg += [acav(i) for i in range(ACAV_PARTS)]
    parts = pos + neg
    where = np.concatenate([np.stack([np.full(len(p), i), np.arange(len(p))], 1) for i, p in enumerate(parts)])
    y = where[:, 0] < len(pos)
    print(f"{y.sum()} wake windows, {(~y).sum()} other windows")
    mean = sum(p[::7].astype(np.float64).sum(0) for p in parts) / sum(len(p[::7]) for p in parts)
    scale = np.sqrt(sum(((p[::7] - mean) ** 2).sum(0) for p in parts) / sum(len(p[::7]) for p in parts)) + 1e-3
    mean, scale = mean.astype(np.float32), scale.astype(np.float32)
    net = MLPClassifier((hidden,), alpha=1.0, batch_size=512, learning_rate_init=1e-3, random_state=seed)
    start, saved = 0, CACHE / f"net_{turn}_{seed}.pkl"
    if saved.exists():
        start, net = pickle.loads(saved.read_bytes())
    for epoch in range(start, epochs):
        net.learning_rate_init = 1e-3 * .7 ** epoch
        if epoch:
            net._optimizer.learning_rate_init = net.learning_rate_init
        order = rng_for("model", epoch, seed).permutation(len(where))
        for i in range(0, len(order), 10_000):              # in parts, to stay small in memory
            take = where[np.sort(order[i:i + 10_000])]
            x = np.concatenate([parts[p][take[take[:, 0] == p, 1]] for p in np.unique(take[:, 0])])
            net.partial_fit((x - mean) / scale, take[:, 0] < len(pos), classes=[False, True],
                            sample_weight=weight[take[:, 0]])
            if i % 50_000 == 0:
                give_back_memory()
        saved.write_bytes(pickle.dumps((epoch + 1, net)))
        print("epoch", epoch, "loss", round(net.loss_, 5), flush=True)
        yield
    (w1, w2), (b1, b2) = net.coefs_, net.intercepts_
    raw = np.array([1536, hidden], "<i4").tobytes() + np.concatenate(
        [mean, scale, w1.ravel(), b1, w2.ravel(), b2]).astype("<f4").tobytes()
    (CACHE / f"head_{turn}_{seed}.bin").write_bytes(raw)


def alarms(s, thr):
    """Separate alarms in a stream; after an alarm the app is busy, so 2 seconds do not count."""
    n, skip = 0, -1
    for k in np.flatnonzero(s >= thr):
        if k > skip:
            n, skip = n + 1, k + 25
    return n


def validation():
    return np.load(get(FEAT + "validation_set_features.npy", "validation.npy"), mmap_mode="r")


def run(emb, fn):
    """Score per step of a stream of embeddings."""
    w = windows16(np.asarray(emb))
    return np.concatenate([fn(w[i:i + 4096].astype(np.float32)) for i in range(0, len(w), 4096)])


def make_report():
    """Threshold from all 11 hours. For an honest false alarm rate it is also picked on each half and counted on the other."""
    head = load_head(ROUNDS)
    dutch = np.load(CACHE / "test_dutch.npy")
    clips, info = [], []
    for f in sorted(CACHE.glob("test_*.npz")):
        test = np.load(f)
        clips += np.split(test["emb"], test["ends"][:-1])
        info += test["info"].tolist()
    res = {}
    for label, fn in (("new", head),):
        d = run(dutch, fn)
        v = run(validation(), fn)
        hours = lambda s: len(s) * .08 / 3600
        # lowest threshold with at most 2.5 alarms per hour of continuous talk and noise: the PC checks every wake again, so missing the owner is worse
        steps = 1 / (1 + np.exp(-np.arange(-3, 12, .1)))
        pick = lambda s: next((t for t in steps if alarms(s, t) <= hours(s) * 2.5), 1)
        halves, thr = np.array_split(v, 2), pick(v)
        res[f"{label}: false alarms per hour on the half that did not pick the threshold"] = [
            round(alarms(b, pick(a)) / hours(b), 2) for a, b in (halves, halves[::-1])]
        tops = []
        for emb, i in zip(clips, info):
            s, end = run(emb, fn), int(i[6]) - 1 - 15       # score index of the step that heard the end
            tops.append(s[max(end - 1, 0):end + 11].max() if i[0] == "wake" else s.max())
        tops = np.array(tops)
        for t in sorted({.5, round(float(thr), 5)}):
            r = {"false alarms per hour": {
                f"mixed audio ({hours(v):.1f} h)": alarms(v, t) / hours(v),
                f"real Dutch speech ({hours(d):.1f} h)": alarms(d, t) / hours(d)}}
            groups = {}
            for i, top in zip(info, tops):
                keys = [f"{i[7]} {i[3]} {i[1]}", f"{i[7]} {i[3]} TOTAL", f"voice {i[5].split('/')[0]} {i[7]}",
                        f"sound {i[2]} {i[7]}"] if i[0] == "wake" else [f"wrong {i[3]} {i[0]}"]
                for k in keys:
                    groups.setdefault(k, []).append(top >= t)
            r["share that wakes"] = {k: f"{np.mean(g):.3f} of {len(g)}" for k, g in sorted(groups.items())}
            res[f"{label} at {t:.5f}"] = r
        if label == "new":
            chosen, words = thr, {}
            for i, top in zip(info, tops):
                if i[0] == "hard":
                    words.setdefault(i[1], []).append(top >= thr)
            res["worst look-alikes"] = {k: f"{sum(g)}/{len(g)}" for k, g in sorted(words.items(), key=lambda g: -np.mean(g[1]))[:15]}
    (CACHE / "report.json").write_text(json.dumps(res, indent=1, ensure_ascii=False), "utf8")
    load_head(ROUNDS, chosen)
    (ASSETS / "wake.bin").write_bytes((CACHE / "try.bin").read_bytes())


def make_vectors():
    """A few phrases of unseen voices in one file, with the score the app must find at every step."""
    rng, bits = rng_for("vectors"), [np.zeros(SR * 3, np.int16)]
    for name in ("nl_BE-rdh-medium", "en_GB-vctk-medium"):
        clips = [c for shard, n, _, _ in shards() if n == name for c in speech(shard) if c[1][4] == "test"]
        for kind, label in [("wake", p) for p in ("Nova", "hey Nova", "yo Nova", "ja Nova")] + [("sentence", None)]:
            pcm = next(p for p, i in clips if i[0] == kind and label in (None, i[1]) and i[2][:1] in ("n", ""))
            bits += [pcm, np.zeros(int(SR * 1.5), np.int16)]
    a = room(np.concatenate(bits), rng, 2000, easy=True)
    a = a[:len(a) // wake.CHUNK * wake.CHUNK]
    (TEST / "wake_test.raw").write_bytes(a.astype("<i2").tobytes())
    with open(TEST / "wake_expected.csv", "w", newline="") as f:
        w = csv.writer(f)
        w.writerow(["step", "score"])
        w.writerows((k, f"{s:.6f}") for k, s in enumerate(wake.scores(a, wake.Head())))


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--seconds", type=float, default=1e9, help="stop after about this many seconds; run again to go on")
    stop = time.time() + p.parse_args().seconds
    ctypes.windll.kernel32.SetPriorityClass(ctypes.windll.kernel32.GetCurrentProcess(), 0x4000)   # below normal
    for d in (CACHE, ASSETS, TEST):
        d.mkdir(exist_ok=True)

    with ThreadPoolExecutor(THREADS) as pool:
        parts = list(shards())
        steps = [(f"speech_{s[0]}.npz", lambda s=s: make_speech(*s)) for s in parts]
        steps += [(f"{sign}_{s}.npy", lambda s=s, sign=sign: make_features(sign, s, pool))
                  for s, n, a, _ in parts if a < PIPER[n][1] for sign in ("pos", "neg")]
        steps += [(f"test_{s}.npz", lambda s=s: make_test(s, pool)) for s, n, _, b in parts if b > PIPER[n][1]]
        steps += [("neg_real.npy", lambda: make_real(pool)),
                  ("test_dutch.npy", lambda: make_dutch(pool))]
        steps += [(f"acav_{i}.f16", lambda i=i: acav(i)) for i in range(ACAV_PARTS)]
        steps += [("validation.npy", validation)]
        steps += [("head_0_0.bin", lambda: make_model(0, 0))]
        for turn in range(ROUNDS):
            steps += [(f"neg_mined_{turn}_{i:02d}.npy", lambda t=turn, i=i: mine(t, i)) for i in range(MINE_PARTS)]
            steps += [(f"head_{turn + 1}_{seed}.bin", lambda t=turn, seed=seed: make_model(t + 1, seed))
                      for seed in range(HEADS if turn + 1 == ROUNDS else 1)]
        steps += [("report.json", make_report)]
        for name, make in steps:
            if (CACHE / name).exists():
                continue
            t = time.time()
            work = make()
            for _ in work if hasattr(work, "__next__") else ():
                if time.time() > stop:
                    sys.exit(f"time is up inside {name}, that step starts again")
            print(name, f"{time.time() - t:.0f} s", flush=True)
            if time.time() > stop:
                sys.exit("time is up, run again")
    make_vectors()
    print((CACHE / "report.json").read_text("utf8"))
    print("ALL DONE")


if __name__ == "__main__":
    main()
