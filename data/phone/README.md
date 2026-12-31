# Nova on the phone

Android app `be.nova.phone` (Android 13 or later, made for a Galaxy S25 Edge). It listens for "hey Nova" on the phone itself, sends the sentence after it to Nova on the PC and says the answer. Nova can also ring the phone, be called with video, see what the camera shows and control the phone. The PC side is `..\..\phone.ratel`; the comment at its top is the contract.

## Build

`./pack.sh` in Git Bash makes `dist/nova.apk`. It needs JDK 17 and the Android SDK (build-tools 34.0.0, platform android-34), no Gradle. The only library is onnxruntime-android from Maven Central (pinned version and SHA-256, fetched when it is missing).

- `debug.keystore` and `keystore_password.txt` are made the first time. Keep both and never share them: without them an update does not install over the app.
- `assets/wake.bin`, `melspectrogram.onnx` and `embedding_model.onnx` are the wake word; `train\` makes `wake.bin`.
- `./pack.sh test` makes `dist/nova-test.apk` for the emulator only: its "microphone" is the file `files/mic.raw`.
- `test/check.sh` tests everything that needs no Android: end of a sentence, the conversation, and the wake word against `test/wake_expected.csv`.

## Try it on the emulator

`test/emu/pc.py` pretends to be the PC (never pair the emulator with the real Nova: that replaces the phone of the user). Put `token` = t and `address` = 10.0.2.2:18779 in `shared_prefs/nova.xml` with `run-as`. `act.sh '[{"do":"look"}]'` does steps; `chain.ratel` runs a request through the real Claude.

## Install

1. Copy `dist/nova.apk` to the phone and open it.
2. Allow in the app: microphone, camera, notifications, battery exception and, when it asks, full-screen calls. On a Samsung also set Settings > Battery > Background usage limits > Never sleeping apps > Nova.
3. For control of the phone: "Nova mag mijn telefoon bedienen" opens the accessibility settings; switch Nova on there. When it is grey: app info of Nova, three dots, "Beperkte instellingen toestaan", then again.
4. Turn Tailscale on, on the phone and on the PC.
5. Say to the PC "hey Nova, koppel de app" and type the code.

## How it works

- `NovaService` holds the microphone, the wake word (`Wake`) and the long poll to the PC. `Brain` decides what happens (no Android in it), `Endpoint` hears when a sentence is over. The knobs for that are at the top of `Endpoint.java`.
- Before the wake word no sound leaves the phone. After it the app asks the PC (`/wake`) who answers; when the PC heard it too, the phone stays silent.
- `CallActivity` shows Nova's face (`Face` and `FaceView` of the face app, compiled in by `pack.sh`) and the camera (`Eye`). In a call with the camera on, every sentence takes the picture of that moment along (`/say?jpeg=N`). The PC blacks out faces before it goes to Claude.
- `Hands` is an accessibility service that does the steps of the `phone` tool (`hands_phone` in `hands.ratel`): event `act`, answer on `/did`. Never on a locked phone, never passwords, never in bank apps. Paying, deleting, installing and giving rights stops until he says yes on the PC side. Those rules come from the PC with every request.
- `Bar` is the bar of the PC (`overlay.ratel`: same colours, icons and clock) above other apps: listening, what she heard, what she does, the answer, an error. A tap stops her. While `Hands` works, touches go through it, and it is hidden for a screenshot. It needs "Nova boven andere apps laten zien". Android hides it over its own settings, over permission questions and over the lock screen. The texts come as `heard` and `status` events.
- `TrainActivity` teaches her the user's voice through the phone's microphone: PIN on the PC, then 16 sentences to `/train` (`speaker_course` in `speaker.ratel`). They become the rows `nl-phone` and `en-phone` in `profile.bin`, beside those of the PC. Nothing is kept when it is stopped halfway.
- `uiautomator dump` or switching `Hands` on right after an install can leave it reading nothing on the emulator: switch the service off and on.
- Bank apps refuse to work while any accessibility service is on. `Hands` switches itself off as soon as one opens (`BANKS`), and a notification switches it on again: with one tap after `adb shell pm grant be.nova.phone android.permission.WRITE_SECURE_SETTINGS` (once), else it opens the settings.
- Plain http, so `Net` only sends through the Tailscale tunnel: a VPN with an address in 100.64.0.0/10, to an address in that range, and only when that VPN has a route to the PC. No redirects.

## Limits

- The wake word was only tested with computer voices. In Dutch about 1 in 4 bare "Nova" was missed in clear sound and 1 in 17 with a word in front ("hey Nova"); far away or in noise it misses more. With talk or a TV on all the time, expect a needless beep about twice an hour; the PC then drops the sentence.
- After a restart of the phone, an update or when Android stops the app, you have to tap the notification "Tik om Nova weer te laten luisteren". Android does not let an app open the microphone from the background.
- Android shows the green microphone dot all the time, and listening costs battery.
- During a normal phone call, also in WhatsApp and the like, Nova does not listen, ring or talk; what it had to say becomes a notification. While another app records, Android can give this app silence.
- The switch "Luisteren" stops everything: then Nova cannot ring either.
- Calls use the loudspeaker or a headset, not the earpiece.
