# The face of Nova

Android app `be.nova.face` (Android 13 or later, made for a Redmi 12). It shows full screen, in landscape, what Nova is doing, and it is her eyes. It can also be her ears and voice (`PHONE_SOUND` in `face.ratel`, off now: the laptop's own microphone and speakers are used). The laptop does the thinking and tells the face which state to show with `face.ratel`. The shapes come from the approved example, `example.html`.

## Build and install

`./pack.sh` in Git Bash makes `dist/face.apk`; then `adb install -r dist/face.apk`. It needs JDK 17 and the Android SDK (build-tools 34.0.0, android-34), no Gradle and no libraries. It is signed with `..\phone\debug.keystore`; without that key an update does not install over the app.

Check without a phone: `python make\feat\parts.py face` in the nova folder. It runs `Face`, `Mood` and `Link` on this PC (java needed): no jumps in any change of state, the rules for what is shown, pairing, and the connection.

## Test mode

Tap the face for the next state, press long for the menu. A test ends after a minute without a tap, with "Test stoppen", or when the laptop sends a state.

## Connect the laptop

1. Turn Tailscale on, on the phone and on the laptop.
2. Press long on the face, tap "Koppel laptop", and type the command on the screen on the laptop, in the `nova` folder.

Without Tailscale it also works through the USB cable: the same window then shows two commands. After a loose cable Nova repairs the connection by itself within seconds (only for the model in `FACE_MODEL` of `face.ratel`): it repeats `adb forward`, puts the app back on the screen, and starts `adb` again when that lost the phone. Until then the laptop's own microphone and loudspeaker take over.

**Turn Tailscale on, on the phone, and the cable is only for power.** When the cable is out, or the USB side of the phone hangs (`adb devices` then says `offline` until the cable was out and in), Nova connects over Wi-Fi by herself. Pairing again is not needed; the phone must have "redmi" or its model number in its Tailscale name.

**Tick "Always allow from this computer" once** when the phone asks to allow USB debugging. Without it the phone asks again after every loose cable, and nothing works until somebody taps. `nova.log` then says `face: the phone asks to allow USB debugging`.

`window.ps1` shows the face in a window on the PC (needs scrcpy). It comes back by itself after a loose cable; closing it ends it.

The key is stored in `..\face_phone.json`; never share it. Pairing again shuts the old laptop out. The app only accepts connections from Tailscale or the cable, because the messages themselves are not encrypted.

## The phone as webcam

Choose **OBS Virtual Camera** as the camera in Discord, Teams, Zoom or a browser. That is all: the phone starts filming when an app uses that camera (after about two seconds), its camera icon turns red, and it stops when the app is done. It films all that the front camera can see (4:3; a wide picture would show a quarter less) in 1440 x 1080, 30 pictures per second by day and about 20 in the evening. `nova.exe webcam` puts that in the middle of a 1920 x 1080 picture, with a dark blur of itself on both sides. The lens cannot go wider: put the phone further away for more of the room. Nova keeps her own small pictures meanwhile, so she still knows and follows you.

**With OBS open** you decide in OBS what other programs see: size, mirror, overlays.

1. In **Sources**: **+**, **Browser**, URL `http://127.0.0.1:8791`, width 1440, height 1080, OK. That is the whole picture of the phone, without the blurred sides.
2. Drag the red corners for the size. Right-click the picture, **Transform**: **Fit to Screen** shows all of it, **Flip Horizontal** mirrors it.
3. An overlay is another source above the camera in that list: **Image**, **Text**, or **Browser** for an overlay from a website.
4. Click **Start Virtual Camera**. In the other program choose **OBS Virtual Camera**.

The phone films as long as OBS is open with that source. When OBS closes, the camera shows the plain picture of the phone again. Do not add "OBS Virtual Camera" as a source inside OBS: that would be OBS looking at itself.

`nova.exe webcam` does all this. It starts at login together with Nova but does not need her. OBS must be installed. It fills OBS's camera while OBS is closed, and gives the film to the page while somebody looks at it. Only this PC can open that page, and other websites in a browser do not get the film. The log is `..\webcam.log`.

- Tap the camera icon on the phone to switch the camera off, also for the webcam. The apps then see a dark picture that says so. Some apps keep the camera while you only mute it (Firefox on some sites): then the icon stays red until you leave the call.
- An app that was already open before `nova.exe webcam` ran must be closed and opened once.
- Windows' own Camera app does not show it: it knows only real cameras.
- The sound comes from the microphone of the PC, not from the phone.

## Send a state

By hand: `nova.exe face busy "Spotify openen"`. Nova does it through `Follow` in `face.ratel`.

It is a WebSocket on port 18771 with JSON text messages. The request needs the header `X-Token`; `X-Stay: 1` marks a laptop that stays connected, `X-Film: 1` one that uses the phone as webcam: the phone films as long as that connection is open.

| To the phone | Meaning |
|---|---|
| `{"state": "busy", "text": "..."}` | Show this state, with a short text (at most 200 characters) |
| `"seconds": 5` | With a state: how long. Otherwise as in the table below |
| `"then": "gaming"` | With a state that goes away by itself: what comes after it, else `idle` |
| `"id": "7"` | With `asking`: comes back with the answer |
| `"bpm": 120` | With `music`: the rhythm (40 to 220, else 100) |
| `{"senses": {"camera": true, "mic": true}}` | What the laptop wants to use. The phone answers with what is really on, also after a tap on an icon |
| `{"look": [-0.4, 0.1, 0.2]}` | Where the user's face is, seen from the screen: x -1 left to 1 right, y -1 up to 1 down, near 0 to 1. `null` = out of sight. The head of the body can follow the same numbers later |
| `{"voice": 22050}`, binary messages, `{"voice": 0}` | The voice: the rate, 16 bit mono sound, the end. `{"hush": true}` stops it at once |
| `{"page": {"url", "js"}}`, `{"swipe": true}`, `{"laugh": 3}` | The little phone: open a TikTok page with this script, next video, laugh for 3 seconds. It is in view while the state is `scrolling`. The app answers with `{"seen": ...}` |
| `{"level": 0.4}` | How loud the voice is, 0 to 1, about 20 times a second. Without it the mouth makes its own movement |

From the phone, binary: `[1 picture, 2 sound, 3 film][8 bytes: milliseconds]`, then for a picture one byte with the quarter turns that put it upright and a JPEG of 640 x 480 (at most 15 per second, a late one is dropped), and for sound 80 ms of 16 kHz 16 bit mono. Film has the same byte for the turns and then one picture of an H.264 stream, only for `X-Film`; when the network is too slow it skips to a new key picture. Pictures and sound go only to the laptop that stays connected, only when it asks, and only while the app is on the screen. Nothing is kept on the phone. Also `{"menu": "test"}` or `"learn"`, and `{"tap": true}` on the sleeping face.

From the phone: `{"answer": "yes", "id": "7"}` or `"no"`, after a tap on Ja or Nee. **Anyone near the phone can tap.** Nova treats it like a click on the PC: only for the question that is open now, and yes only while the PC is unlocked.

| Stays until the next one | Goes away by itself |
|---|---|
| `idle` `listening` `thinking` `busy` `talking` `asking` `music` `gaming` `sleepy` `sleeping` `battery` `offline` | `waking` 3 s, `done` 4 s, `happy` 4 s, `unclear` 5 s, `notify` 7 s, `error` 8 s; then `idle`, or after `notify` what it did before |

The phone decides three things itself, only when there is nothing else to show: `sleepy` from 23:00 to 6:00, `battery` at 15 % or less without a charger, and `offline` 15 seconds after a laptop that stays connected is gone (not while sleeping).

## How it works, and where the rest goes

| File | Does |
|---|---|
| `Face.java` | The face as 43 numbers. A state is only a set of targets; springs move the numbers there, so every change flows |
| `FaceView.java` | Draws those numbers at every screen refresh |
| `Mood.java` | Which state is shown: test, laptop, or what the phone knows |
| `Link.java` | The WebSocket server and pairing |
| `Reel.java` | The little phone in Nova's hand: a page of TikTok, without sound; only TikTok addresses open. Also the page to sign in on |
| `Senses.java` | Camera (small pictures for Nova, film for the webcam), microphone (with echo removal) and loudspeaker |
| `MainActivity.java` | Screen, texts, buttons, menu, and the two icons: green = on now, red = films for an app on the laptop, crossed out = switched off here |

- **Eyes that follow:** `Face.look()` ignores tiny changes, slides to the new place in about 0.2 s and the springs do the rest. Without news for 1.5 s, or after `null`, the eyes go back to the middle and the ordinary glances return. States with an expression in the eyes (thinking, sleeping) keep it.
- **A body, later:** `face.look()` on the laptop is the one place that knows where the user is. Give the motors the same three numbers there.

## Limits

- It only works while the app is open, also as microphone. The phone needs a charger: the screen never switches off.
- The app asks for 60 pictures per second, but HyperOS uses the refresh rate of the phone's own display setting (90 on the Redmi 12). Setting that to 60 keeps the phone cooler.
