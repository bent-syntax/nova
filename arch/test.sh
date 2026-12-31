#!/bin/bash
# Checks an installed Nova on a machine without a screen, a microphone or a user: its own X server, window manager and sound server, and a voice that talks to her. For .github/workflows/arch.yml.
set -uo pipefail
cd "$(dirname "$0")/.."
export DISPLAY=:9 HOME; unset WAYLAND_DISPLAY; bad=0
trap 'kill $(jobs -p) 2> /dev/null; pkill -u "$(id -u)" "xterm|openbox|pulseaudio|Xvfb|dbus"' EXIT
step() { echo; echo "=== $*"; }
Xvfb :9 -screen 0 1600x900x24 > /dev/null 2>&1 & sleep 2
export XDG_RUNTIME_DIR=/tmp/run-$(id -u); mkdir -p -m 700 "$XDG_RUNTIME_DIR"
eval "$(dbus-launch --sh-syntax)"
openbox > /dev/null 2>&1 &
pulseaudio --start --exit-idle-time=-1
pactl load-module module-null-sink sink_name=room > /dev/null
pactl load-module module-null-sink sink_name=speaker > /dev/null
pactl load-module module-remap-source master=room.monitor source_name=mic source_properties=device.description=Mic > /dev/null
pactl set-default-source mic; pactl set-default-sink speaker
mkdir -p fake "$HOME"/{Downloads,Documents}
printf '#!/bin/sh\ncase "$*" in *Display*) echo 1;; *LockedHint*) cat %s/fake/locked;; esac\n' "$PWD" > fake/loginctl; echo no > fake/locked; printf '#!/bin/sh\necho "$*" >> %s/fake/shown; echo 7\n' "$PWD" > fake/notify-send; chmod +x fake/loginctl fake/notify-send   # there is no login here
export PATH=$PWD/fake:$PATH
(cd "$HOME" && exec xterm > /dev/null 2>&1) & sleep 2

step 'the addons of Ratel'
[ -z "${RATEL_SOURCE:-}" ] || (cd "$RATEL_SOURCE" && CGO_ENABLED=0 timeout 200 go test -v -count=1 ./addon/bus ./addon/access ./addon/glass ./addon/tray ./addon/input ./addon/camera 2>&1 | grep -v '^=== \|access_test.go:41' | cut -c1-200 | head -70; exit "${PIPESTATUS[0]}") || bad=1

step 'the checks on the desktop'
export NOVA_SHOTS=$PWD/fake
magick -size 900x200 xc:white -fill black -font DejaVu-Sans -pointsize 20 -annotate +30+60 'Plain words stay' -annotate +30+130 'mail jan.peeters@example.com' fake/light.png
magick fake/light.png -negate fake/dark.png
mkdir -p fake/src/test; cp test/arch.ratel fake/src/test/                # without the checks in the files themselves: those are for Windows
for f in *.ratel; do awk '/^test "/ { skip = 1 } !skip { print } /^}/ { skip = 0 }' "$f" > "fake/src/$f"; done
timeout -s QUIT -k 5 300 ratel test fake/src/test/arch.ratel > fake/checks.log 2>&1 || bad=1; grep -v 'no leak check' fake/checks.log | cut -c1-300 | head -150

step 'the whole program'
ratel build test/speak.ratel -o fake/speak || bad=1
nova > fake/nova.log 2>&1 & nova=$!
for i in $(seq 90); do grep -q 'ready: zeg' fake/nova.log && break; sleep 1; done
sleep 3
volume() { pactl get-sink-volume speaker | grep -o '[0-9]*%' | head -1; }
say() { PULSE_SINK=room timeout -s QUIT -k 5 40 fake/speak "$@" 2>&1 | head -40; }
ask() { : > fake/shown; say 'Hey Nova.' - "$1"; sleep 9; }        # more than 1.3 s after her name is too late, also on Windows
for round in 1 2 3; do
    v=$(volume); ask 'Volume omlaag.'; cat fake/shown
    echo "volume: $v, then $(volume)"; [ "$v" != "$(volume)" ] || { echo 'FAILED: she did not do it'; bad=1; }
done
echo yes > fake/locked; sleep 2; v=$(volume); ask 'Volume omlaag.'
echo "locked: $v, then $(volume)"; [ "$v" = "$(volume)" ] && grep -q 'vergrendeld' fake/nova.log || { echo 'FAILED: a locked PC'; bad=1; }
echo no > fake/locked
[[ $(timeout 5 nova 2>&1) == *'already runs'* ]] || { echo 'FAILED: a second Nova starts'; bad=1; }
kill -0 $nova || { echo 'FAILED: Nova stopped'; bad=1; }
kill $nova; sleep 2; pgrep -a parec | grep -v defunct && { echo 'FAILED: the microphone stays open'; bad=1; }
step log; cut -c1-300 fake/nova.log | tail -60
exit $bad
