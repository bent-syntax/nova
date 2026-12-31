"""Streaming wake word features and head, with nothing but onnxruntime and numpy.

This is the reference for the phone app: the app must do exactly what Stream.step does.
"""
from collections import deque
from pathlib import Path

import numpy as np
import onnxruntime as ort

ASSETS = Path(__file__).resolve().parent.parent / "assets"
CHUNK, HISTORY, WARMUP = 1280, 480, 25


def session(path, threads=1):
    o = ort.SessionOptions()
    o.intra_op_num_threads = o.inter_op_num_threads = threads
    return ort.InferenceSession(str(path), o, providers=["CPUExecutionProvider"])


class Stream:
    """step(1280 int16 samples) -> one embedding of 96 numbers."""
    mel_model = emb_model = None

    def __init__(self):
        if Stream.mel_model is None:
            Stream.emb_model = session(ASSETS / "embedding_model.onnx")
            Stream.mel_model = session(ASSETS / "melspectrogram.onnx")
        self.audio = np.zeros(HISTORY + CHUNK, np.float32)
        self.mel = np.ones((76, 32), np.float32)

    def push(self, pcm):
        """Mel part only: 8 new rows in the 76 row window."""
        self.audio = np.concatenate([self.audio[-HISTORY:], pcm.astype(np.float32)])
        rows = self.mel_model.run(None, {"input": self.audio[None]})[0].reshape(8, 32)
        self.mel = np.concatenate([self.mel[8:], rows / 10 + 2])

    def step(self, pcm):
        self.push(pcm)
        return self.emb_model.run(None, {"input_1": self.mel[None, :, :, None]})[0].reshape(96)


def embed(pcm, first=0):
    """Embeddings of a whole clip, one per 80 ms step, starting at step `first`."""
    s, windows = Stream(), []
    for k in range(len(pcm) // CHUNK):
        s.push(pcm[k * CHUNK:(k + 1) * CHUNK])
        if k >= first:
            windows.append(s.mel)
    return np.concatenate([
        s.emb_model.run(None, {"input_1": np.array(windows[i:i + 32])[..., None]})[0].reshape(-1, 96)
        for i in range(0, len(windows), 32)])


def windows16(emb):
    """(n, 96) -> (n - 15, 1536): row i ends at embedding i + 15, oldest embedding first."""
    return np.lib.stride_tricks.sliding_window_view(emb, 16, axis=0).transpose(0, 2, 1).reshape(-1, 1536)


class Head:
    def __init__(self, path=ASSETS / "wake.bin"):
        raw = Path(path).read_bytes()
        n, h = np.frombuffer(raw, "<i4", 2)
        f = np.frombuffer(raw, "<f4", offset=8)
        self.mean, self.scale, w1, self.b1, self.w2, b2, thr = np.split(
            f, np.cumsum([n, n, n * h, h, h, 1]))
        self.w1, self.b2, self.threshold = w1.reshape(n, h), b2[0], thr[0]

    def __call__(self, x):
        hidden = np.maximum(((x - self.mean) / self.scale) @ self.w1 + self.b1, 0)
        return 1 / (1 + np.exp(-(hidden @ self.w2 + self.b2)))


class Live:
    """For the PC: predict(1280 int16 samples) -> score, as in the app. After reset() 0 until the old sound is out of the window."""
    def __init__(self, path=ASSETS / "wake.bin"):
        self.head, self.stream, self.emb, self.wait = Head(path), Stream(), deque(maxlen=16), WARMUP

    def reset(self):
        self.wait = max(self.wait, 16)

    def predict(self, pcm):
        self.emb.append(self.stream.step(pcm))
        self.wait -= 1
        return 0.0 if self.wait > 0 else float(self.head(np.concatenate(self.emb)))


def scores(pcm, head):
    """Score per 80 ms step for a clip; 0 during the warm-up, just like the app."""
    s = head(windows16(embed(pcm)))
    out = np.concatenate([np.zeros(15), s])
    out[:WARMUP - 1] = 0
    return out
