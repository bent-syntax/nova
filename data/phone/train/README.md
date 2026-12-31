# Wake word for the phone

`train.py` makes `..\assets\wake.bin`, `wake.py` is the reference of what the app must do, `test_wake.py` checks both.

    ..\..\.venv\Scripts\python.exe train.py --seconds 95     (again and again until it prints ALL DONE)
    ..\..\.venv\Scripts\python.exe test_wake.py

Everything goes into `cache\` (3.4 GB) and may be deleted afterwards. A training from nothing downloads about 14 GB and
takes about two hours; `fast.py` does the same with three workers and parallel downloads in about one hour, but uses the whole processor. The model step needs roughly 0.5 GB of memory of its own. Copy `cache\report.json` to
`report.json` to keep the results; the one here belongs to the present `wake.bin`.

## Exact streaming recipe

Sound: 16 kHz, mono, PCM16. One step = 1280 samples (80 ms). Numbers stay in the int16 range
(-32768..32767) as float32: do NOT divide by 32768.

State at the start (and after the microphone was closed and opened again):

- `audio`: the last 480 samples, all 0
- `mel`: 76 rows of 32 numbers, all 1.0
- `emb`: empty list of embeddings, `step = 0`

Every step with 1280 new samples:

1. Input = the last 480 old samples + the 1280 new ones = 1760 samples, float32, shape `[1, 1760]`.
2. Run `melspectrogram.onnx`, input name `input`. Output shape `[1, 1, 8, 32]`: 8 rows of 32.
   One call per step, never several steps in one batch: the model limits the sound to 80 dB below the
   loudest point of the whole input, so another input size gives other numbers.
3. Each number becomes `x / 10 + 2`.
4. Drop the oldest 8 rows of `mel`, add the 8 new rows at the end. So the 76 row window moves 8 rows per step.
5. Run `embedding_model.onnx`, input name `input_1`, float32, shape `[1, 76, 32, 1]`, oldest row first.
   Output shape `[1, 1, 1, 96]`: one embedding.
6. Add the embedding to `emb`, keep the last 16. `step += 1`.
7. Warm-up: until `step` is 25 (2 seconds) the score is 0. From step 25 on, everything in the window is real sound.
8. x = the 16 embeddings one after another, oldest first = 1536 numbers.
   `score = sigmoid(relu(((x - mean) / scale) * W1 + b1) * W2 + b2)`.
9. Wake when `score >= threshold` (last number in `wake.bin`). After a wake, ignore the score for about 2 seconds:
   the score stays high for several steps after the word.

openWakeWord's own `AudioFeatures` gives exactly the same embeddings from step 10 on (`test_wake.py` checks it). The only
differences are in the start: it begins without the 480 zeros and fills its embedding list with random noise.

`..\test\wake_test.raw` holds 8 phrases and 2 ordinary sentences of voices that were not trained on;
`..\test\wake_expected.csv` has the score of every step (row 0 = after the first 1280 samples, 0 during the warm-up).

## wake.bin

Little endian: int32 nIn = 1536, int32 nHidden, then float32: mean[nIn], scale[nIn], W1[nIn][nHidden] (row per input),
b1[nHidden], W2[nHidden], b2, threshold.

## How it is trained

- Wake phrases and look-alikes from Piper voices, with random speed, pitch, echo, noise, talk in the background,
  microphone sound and loudness. A window counts as "wake" from the first step that heard the whole phrase, plus 4 steps.
- Two whole Dutch/Flemish voices (nl_BE-rdh, nl_NL-ronnie) and about 70 English speakers are only used for the test.
- `nl_NL-mls-medium` is not used: it babbles in short phrases (checked with a speech model). The English voices with
  many speakers say half of their clips with Dutch sounds instead (`en+nl` in the report).
- Ordinary sound: real Dutch recordings (FLEURS dev), made-up noise, and pieces of openWakeWord's 2000 hours of features.
  After each of the first three trainings the script looks through 1.2 million more windows and keeps only what the head
  took for Nova.
- The last training makes three heads; `wake.bin` is their average, stored as one head with 3 x 128 hidden units.
- The present `wake.bin` was made while this script was still being changed (weaker regularisation in the first three
  trainings, 64 hidden units in the first), so a new training gives about the same head, not the same bytes.
- The threshold was first the lowest one with at most one false alarm per two hours (0.964), then set to 0.88 by hand: the PC checks
  every wake again, so missing the owner is worse. `train.py` now allows 2.5 per hour. All counted on openWakeWord's 11 hours of validation
  sound. Because that is also the sound it is counted on, `report.json` also gives the rate when one half picks the
  threshold and the other half is counted.

## Another threshold

The threshold is the last float32 in `wake.bin`; the app may also use its own value. Test voices only, made-up speech.
"clear" = little noise and echo, "all" = also far away and noisy. "with word" = hey/yo/ja/he/ey Nova.

| threshold | false alarms per hour | Dutch clear, with word / only "Nova" | Dutch all | English clear | English all |
|---|---|---|---|---|---|
| 0.500 | 20.8 | 98% / 95% | 97% / 83% | 100% / 99% | 99% / 95% |
| 0.800 | 5.6 | 95% / 85% | 92% / 77% | 99% / 97% | 95% / 91% |
| **0.880, in use** | 2.2 | 94% / 77% | 88% / 70% | 99% / 95% | 94% / 84% |
| 0.940 | 1.3 | 88% / 65% | 82% / 62% | 98% / 87% | 91% / 77% |
| 0.964 | 0.4 | 83% / 60% | 77% / 57% | 98% / 81% | 89% / 66% |

No real person has been tested. Only two Dutch voices are in the test, so the Dutch numbers are rough.
