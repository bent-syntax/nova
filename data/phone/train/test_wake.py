"""Checks: (1) our streaming features equal openWakeWord's own, (2) the head file and the test vectors agree,
(3) the phrases in the test recording wake and the sentences do not.   python test_wake.py"""
import csv, sys
from pathlib import Path

import numpy as np
from openwakeword.utils import AudioFeatures

import wake

TEST = Path(__file__).resolve().parent.parent / "test"
pcm = np.frombuffer((TEST / "wake_test.raw").read_bytes(), "<i2") if len(sys.argv) < 2 else \
    (np.random.default_rng(1).normal(size=16000 * 20) * np.linspace(1, 4000, 16000 * 20)).astype(np.int16)

theirs, ours = AudioFeatures(inference_framework="onnx"), wake.Stream()
worst = 0
for k in range(len(pcm) // wake.CHUNK):
    chunk = pcm[k * wake.CHUNK:(k + 1) * wake.CHUNK]
    theirs(chunk)
    mine = ours.step(chunk)
    if k >= 9:      # by then the 76 start rows are gone
        worst = max(worst, np.abs(theirs.feature_buffer[-1] - mine).max())
print("biggest difference with openWakeWord:", worst)
assert worst < 1e-2
if len(sys.argv) < 2:
    head = wake.Head()
    s = wake.scores(pcm, head)
    want = np.array([float(r["score"]) for r in csv.DictReader(open(TEST / "wake_expected.csv"))])
    assert np.abs(s - want).max() < 1e-4
    live = wake.Live()      # the PC does the same
    assert np.abs([live.predict(pcm[k:k + wake.CHUNK]) for k in range(0, len(pcm), wake.CHUNK)] - want).max() < 1e-4
    hits, skip = [], -1
    for k in np.flatnonzero(s >= head.threshold):
        if k > skip:
            hits, skip = hits + [round(float((k + 1) * .08), 2)], k + 15
    print("threshold", head.threshold, "wakes at seconds", hits)
    assert len(hits) == 8, "8 phrases and 2 sentences expected"
print("OK")
