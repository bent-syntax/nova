# Nova

A voice assistant for Windows and Arch Linux with a wake word ("hey Nova"), written in [Ratel](https://github.com/bent-syntax/ratel). She speaks Dutch and understands Dutch and English. She knows her owner by voice and face, controls the PC through Claude Code, and has a face on an old phone, an app on the phone in your pocket, and a LEGO stand that turns her head.

**This is the source of a personal project.** It was built for one person, one laptop and the things on one desk. Take from it what you like. Everything private was left out: settings, keys, the voice and face of the owner, and logs.

## Arch Linux

```
git clone https://github.com/bent-syntax/nova
cd nova/arch
makepkg -si
nova-setup
```

`makepkg` builds Ratel and Nova and installs them as a package. `nova-setup` gets the models (about 1.1 GB, each with a check of its SHA-256), listens how loud your microphone is, and starts Nova now and at every login. Then say "hey Nova, volume omlaag", or "hey Nova, leer mijn stem" (learn my voice): until she knows your voice she obeys everybody.

The package brings the small programs that she uses. Also install, for what you want:

- **Claude Code**, signed in, for everything that is not a fixed command.
- **KDE**: `spectacle`, for pictures of the screen.
- **GNOME**: log out and in after installing, then run `nova-setup` again. That switches on the extension of Nova, without which she cannot see or move windows. The icon next to the clock also needs an extension for tray icons, such as AppIndicator.
- **The phone as webcam**: `v4l2loopback-dkms` and the headers of your kernel (`linux-headers`), then run `nova-setup` again. Programs then see "Nova Camera".
- **In calls**: choose the microphone "Nova-Microphone" in the program. Your voice and the sounds of the soundboard are both in it.
- **The LEGO stand**: `python`, `bluez-utils` and `xdg-terminal-exec`, and `python-opencv` for its training. Its files are in `~/.local/share/nova/stand`.
- Hyprland and Sway without a session manager do not start user services by themselves. Put this in their settings: `exec-once = systemctl --user import-environment && systemctl --user start nova` (Sway: `exec` instead of `exec-once =`).
- Learning your voice asks your password through polkit. That needs an agent: KDE and GNOME have one, for Hyprland there is `hyprpolkitagent`.
- Settings are in `~/.config/nova/env`: `NOVA_MIC`, `NOVA_GAIN`, `NOVA_SCREEN`, and `NOVA_KEYS` for the layout of your keyboard (such as `be`) when `localectl` does not know it. The log: `journalctl --user -fu nova`. Stop her: `systemctl --user disable --now nova`.

| | Hyprland, Sway, X11 | KDE and GNOME on Wayland |
|---|---|---|
| Wake word, speech, Claude, music, volume, files, commands | yes | yes |
| Open programs and sites | yes | yes |
| Focus, close, move and list windows | yes | yes, on GNOME with the extension |
| Type and press keys | yes | yes, text goes by the clipboard, which then gets back what it had |
| Click, also on buttons by their text | yes | yes |
| Screenshot, with private text blurred and without her own bar | yes | yes |
| The bar and the aura, the icon next to the clock | yes | yes |
| Her sleep with the screens off, until somebody touches the PC | yes | yes |

Different from Windows:

- A tiled window only goes back to its screen, not to its exact place.
- On Wayland she clicks and types with a mouse and a keyboard of her own (`uinput`). The package lets everybody who sits at the computer make those.
- On X11 without a compositor, the bar has black corners.
- Speech runs on the processor with Parakeet; the small Whisper only gets the last word on a short word that is not clear. In the check below she now and then misheard "volume omlaag" in a computer voice.
- The trained voice is only protected by the rights on its file, Windows encrypts it.
- No sign-in on the locked screen of Windows, of course: she opens the lock of the desktop itself (`loginctl unlock-session`), after the same proof of who asks.

### Typing to her (a test)

`nova chat` opens a small purple window to type in, on Windows and Linux. It is a page in Edge or Chromium that only this PC can open; without such a browser it is a tab in the browser you have. On Windows **Ctrl+Alt+N** opens it, also when Nova is off, and so does "Typen" in the menu of the icon next to the clock. On Linux it is in the menu of programs and of the icon; KDE knows Ctrl+Alt+N by itself, on another desktop you bind a key to `nova chat`:

- Hyprland: `bind = CTRL ALT, N, exec, nova chat`
- Sway: `bindsym Ctrl+Mod1+n exec nova chat`
- GNOME: Settings > Keyboard > Custom Shortcuts

On the desktop [Oxide](https://github.com/veelvoer/oxide) its own chat panel can do the same. Run `nova-oxide` once, as yourself, and again after an update of Oxide. It makes a copy of Oxide's shell in which the panel talks to Nova and the accent is purple; Oxide's own files stay as they are. Then choose it in Settings > Advanced > Shells, and press Super+A. To go back, choose Oxide there again.

- What you type counts as said at the PC: no voice check, and a locked PC refuses. What is risky is asked first, with buttons. She answers there as text, not aloud.
- While she types or clicks herself, no new sentence is taken, and she does not type or click in her own window. So she can never type to herself there.
- Some commands only work by voice, such as learning your voice and the test screen. "Nieuw" or "New conversation" empties it, but Nova still knows the last requests.
- On Oxide she cannot switch the screens off, and does not open its own lock.
- `ratel run test_chat.ratel` and `ratel run test_oxide.ratel` check it with an invisible browser, a made-up panel and a fake Claude. `arch/oxide.sh` does it on a real Oxide that nobody sees.

She never uses `sudo`. A command that does more than show something is asked first, every time. The rules are in `linux.ratel`.

**What was tested, and where.** [This check](.github/workflows/arch.yml) runs after every push, on computers of GitHub without a real screen, microphone or user. It installs the package on a clean Arch, says "hey Nova, volume omlaag" to her with a computer voice and looks whether the volume goes down, and then that a locked PC refuses. It tries windows, typing, the mouse, pictures, the bar and buttons on X11, Sway, KDE and GNOME, a call and the webcam with programs that only pretend, and the stand with a pretend brick. **Never tried:** a real desktop that somebody uses, Hyprland, a real microphone or phone, a call in a real program, opening another lock than swaylock, the password question of polkit, Claude Code on Linux, Orca Slicer, and a real LEGO EV3.

## Windows

1. Put Nova and Ratel next to each other, and build Ratel (needs [Go](https://go.dev/dl) 1.25 or newer):

```
git clone https://github.com/bent-syntax/ratel
git clone https://github.com/bent-syntax/nova
cd ratel
go build -o ratel.exe .
cd ..\nova
..\ratel\ratel.exe build nova.ratel -o nova.exe
```

2. `.\start-nova.ps1` starts her, `-Restart` and `-Quit` do what they say.

Building works like this. To really run her you also need what is below.

## What you must bring yourself

- **Folder**: her data is in `nova\data` in your home folder. `NOVA_DATA` sets another folder.
- **Claude Code**, signed in: it does everything that is not a fixed order.
- **Models**, not in here because of their size and licences: Whisper (`ratel get whisper`, wants an NVIDIA card), a [Piper](https://github.com/OHF-Voice/piper1-gpl) voice in `data\voices`, and the models for voice and face. The file names are in `look.ratel` and `speaker.ratel`, with the SHA-256 that each must have.
- **Wake word**: `data\phone\train` trains `wake.bin`.
- **Your own voice and face**: Nova asks for them.

## Change these to yours

Made-up values are in the places where private ones were:

| Where | What |
|---|---|
| `ROUTER_HA`, `ROUTER_CEILING`, `ROUTER_DESK`, `ROUTER_GOVEE` in `router.ratel`, and `light.` in `nova.ratel` | Home Assistant and the lamps |
| `SSH_HOST`, `LINK_HOST`, `REEL_HOST`, `REEL_VAULT` | a home server for the calendar, WhatsApp and notes |
| `hands_printer_url` in `hands.ratel`, and the address in `agent.ratel` | the camera of a 3D printer |
| `FACE_MODEL` in `face.ratel` | the model of the phone with her face |
| `DEFAULT` in `Net.java`, `ADDRESS` in `Away.java` | Tailscale addresses of the PC and the home server |
| `BRICK` in `stand\stand.py` | the Bluetooth address of the LEGO EV3 |

## Be careful

Nova can click, type, run PowerShell and unlock the PC. `shell.ratel`, `risk.ratel` and `hands.ratel` decide what runs without asking. That was tried by one person and not checked by an expert. Read those files before you let her do anything on your PC, and think twice about `data\unlock`, which signs in to Windows.

## Checks

```
python make\feat\parts.py [part ...]       the checks of the parts; many need the models in make\feat\data
bash test/check.sh test gate               the checks of the main loop, with fakes (also: test loop)
```

## Licence

[GPL-3.0](LICENSE), because the speech uses espeak-ng, which has that licence. The models are not part of it. In the release [models-1](https://github.com/bent-syntax/nova/releases/tag/models-1): `wake.bin` ("hey Nova") is [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/), because it was trained with the [features of openWakeWord](https://huggingface.co/datasets/davidscripka/openwakeword_features); `redimnet2-b6.onnx` is [ReDimNet 2](https://github.com/PalabraAI/redimnet2), MIT, turned into ONNX.

## What she remembers and does by herself

| File | What | Try |
|---|---|---|
| `memory` | facts, names, past work, routines, timers and planned tasks, in `data\memory.json` | "onthoud dat ...", "zet een timer van 10 minuten", "als ik filmavond zeg, ..." |
| `watch` | tells when a print or download is ready and when an appointment is near (`WATCH_AGENDA`) | |
| `back` | takes the last action back | "nee, dat bedoelde ik niet" |

Game mode starts with a game and stops when the game is in the background for `GAME_AWAY` seconds, or by "stop gaming mode".

Time questions, "zet game mode uit" and "klik op de ... knop" are done without Claude. In a window that tells nothing (a game) the text is read from its picture, and a named button is clicked directly; a button with only an icon still goes to Claude.

The large speech model runs when the graphics card has room; else, in gaming mode or after a slow sentence, the turbo model (`ears_model` in `ears.ratel`).

A reminder stays on the phone until OK (`phone_remind`, `Reminders.java`); when the phone is not online it goes to WhatsApp. `data/phone/pack.sh test` with `make/feat/fakepc.py` tests that screen on the emulator.

A routine that switches lights or sleeps keeps how the lamps were (`state_keep`); coming back or "herstel de lichten" puts them back.

Hermes is asked through its own address (tunnel 18642 to 8642 on the home server, key in `data/hermes_token.txt`); ssh is the reserve.

## Hand signs, memes and calls

`signs.ratel` measures hands and face in the pictures of the face phone, `panel.ratel` decides, `call.ratel` (in `nova.exe webcam`) shows and plays.

- **Hand signs**: `data\gestures.json` says what each sign does; any sentence that Nova understands is possible, "" is nothing. In a call, a game or with the memes on only `rock`, `call` and `timeout` work. Voice: "gebaren uit", or the button "Gebaren" on the panel; the hand signs of memes keep working then.
- **Memes**: pictures in `Downloads\memes`. Voice: "meme modus aan". 35 of them work by a word in their file name (the list with the face or hand sign of each is `meme_known` in `panel.ratel`); any other picture can be taught with "Leer gezicht" on the panel (`data\memes.json`), and "Wis gezicht" forgets that again. "Instellen" on the panel changes one meme per tap: uit, snel, traag, normal (`data\memes_level.json`); how long a face must last is `MEME_WAIT`. A clear face without a meme leaves its numbers in the log ("no meme for this face"). They are drawn on the page http://127.0.0.1:8791 in OBS.
- **Calls**: a program that uses a microphone is a call (`CALL_NOT`: which are not). The panel then opens on the face phone (app 2.1). Sounds are in `Downloads\sounds`. The app of WhatsApp does not show the OBS camera (it is a DirectShow camera): choose "Nova Camera" there. The call must use "Microphone (Steam Streaming Microphone)": microphone and sounds together. Garbled: `python make\cable.py`.

## Nova Camera

`camera\` makes a camera of Windows itself, which every app sees. `source.cpp` is `NovaCamera.dll`, loaded by the camera service of Windows; `helper.cpp` is `novacam.exe`, started by `nova.exe webcam`: it gives that dll the picture of OBS's virtual camera (OBS open and "Start Virtual Camera" on) or of the face phone (OBS closed), only while an app looks. `camera\build.cmd` builds both. A new dll needs `camera\install.ps1` as administrator (`-Remove` takes it away). `camera\novacam.exe test` reads pictures like an app does.

## The icon next to the clock

`nova.exe tray` (`tray.ratel`) shows her in the menu of hidden icons: coloured is on, grey is off. A click gives "Uitzetten" or "Aanzetten" and "Herstarten". Off stops Nova, not the webcam. After the next login she is on again. `python make\icon.py picture.jpeg` makes the icons again (needs Pillow and the same drawing).

"Stand starten" opens a window that runs `python stand.py nova`; nothing moves before the user confirms there how the arm stands. "Stand stoppen" sends `{"quit": true}`: the stand goes back to the start position and ends. It is apart from Nova: switching her off leaves the stand on.

## The parts

One program, `nova.exe`. Some parts run as a process of their own: `nova.exe cover`, `overlay`, `hands`, `webcam`, `testscreen`. By hand, after a crash: `nova.exe screens` (all screens on), `nova.exe mics` (microphones on), `nova.exe face pair ...` (pair the face phone).

| File | What |
|---|---|
| `nova` `desk` `hearing` `words` | the main loop: listening, whose voice, orders, sleep and waking |
| `ears` `say` `sound` | speech to text, text to speech, microphone and loudspeaker |
| `speaker` `sight` `look` `testscreen` | is it the owner: voice, face, live or a recording |
| `router` `session` `link` `orca` `reel` | fixed orders, Claude Code sessions, WhatsApp, slicer, TikTok |
| `agent` `hands` `ui` `shell` `risk` `redact` | Claude, and what it may do on the PC |
| `pc` `screens` `mics` `cover` `overlay` `away` | windows, screens, microphones, the black screen, the status box, leaving the room |
| `face` `phone` `webcam` | the face phone, the phone app, the phone as webcam |

## Linux

The same sources also build on Linux. `LINUX` and `SSH` are in `base.ratel`; a function that needs Windows starts with `if LINUX { return lx_... }`, and everything `lx_` is in `linux.ratel`. `ratel check nova.ratel` on Windows also checks that code. `arch/` holds the package for Arch, `nova-setup`, the services and the extension for GNOME, and what GitHub runs after every push: `test.sh` (the package on X11), `wayland.sh` (Sway and KDE without a screen) and `live.sh` (KDE and GNOME in a real login, with a mouse and a keyboard).

## The stand under her face

A LEGO EV3 turns, leans and tilts the face phone. `cd stand`, then `python stand.py nova`: it asks to set the arm upright, measures once how far the arm can lean, and then moves (not with a battery below 6.8 volt) with the status of the face and toward the user. `face_show` and `face_look` in `face.ratel` send it (UDP, 127.0.0.1:18772) what the phone gets; without the stand nobody listens. She turns at most 150 degrees to each side, unless the user says "full tracking" (then never with a cable plugged in). When she loses the user she stays 4 seconds, or goes on at once in the direction where they walked, and searches in steps, because she knows no face while she turns. `python train.py` (folder `stand`): she tries her moves at several speeds, the laptop camera measures the shaking, and the best is kept (`TRAINED`). The tool `body` (`hands.ratel`) lets her move herself when the user asks; the stand answers over the same link. After 2 quiet minutes (`REST`) she goes to the start position and lets the motors go; a motor that then slips holds again. The other commands and all settings are in `stand/stand.py`. Checks without a brick: `python stand/stand.py test`, `python stand/test_calibrate.py`, `python stand/test_nova.py`, `python stand/test_train.py` (run the last three in the folder `stand`).
