#!/bin/bash
# The real desktop Oxide on a screen that nobody sees (a window in a KWin without a screen): typing to Nova in its panel and in her own window, and then her hands. Claude is a fake.
# Needs oxide, oxide-ctl, quickshell, ratel and nova. For .github/workflows/arch.yml.
set -uo pipefail
cd "$(dirname "$0")/.."
shots=$PWD/fake bad=0
unset DISPLAY WAYLAND_DISPLAY SWAYSOCK
export XDG_SESSION_TYPE=wayland LIBGL_ALWAYS_SOFTWARE=1 GSK_RENDERER=cairo NOVA_SHOTS=$shots NOVA_NO_INPUT=1 XDG_RUNTIME_DIR=/tmp/run-$(id -u) OXIDE_TEST=1 OXIDE_NO_PAD=1
mkdir -p fake/src/test "$HOME"/{Downloads,Documents}; mkdir -p -m 700 "$XDG_RUNTIME_DIR"
trap 'kill $(jobs -p) 2> /dev/null' EXIT
eval "$(dbus-launch --sh-syntax)"
ok() { if [ "$2" = 0 ]; then echo "ok: $1"; else echo "WRONG: $1"; bad=1; fi; }
until_() { local end=$((SECONDS + $1)); shift; until "$@" > /dev/null 2>&1; do [ $SECONDS -lt $end ] || return 1; sleep 0.3; done; }
says() { grep -qF -- "$1" fake/serve.log; }
count() { grep -cF -- "$1" fake/serve.log; }
picture() { grim "$shots/$1.png"; }
# Clicks on that word, where the picture shows it.
press() {
    picture look && ffmpeg -loglevel error -y -i fake/look.png -vf 'scale=iw*3:ih*3:flags=lanczos' fake/look3.png || return 1
    local at; at=$(tesseract fake/look3.png - --psm 11 tsv 2> /dev/null | awk -F '\t' -v w="$1" '$12 == w { print ($7 + $9 / 2) / 3, ($8 + $10 / 2) / 3 }' | tail -1)
    echo "$1 is at ${at:-no place}"; [ -n "$at" ] && oxide-ctl input click $at
}

ratel build test_chat.ratel -o fake/serve || exit 1
kwin_wayland --virtual --width 2640 --height 1200 --no-lockscreen --socket oxhost > fake/host.log 2>&1 &
until_ 20 test -S "$XDG_RUNTIME_DIR/oxhost" || { echo "FAILED: no KWin"; tail -20 fake/host.log; exit 1; }

nova-oxide; ok "nova-oxide makes the shell" $?
nova-oxide > /dev/null; ok "and again, as after an update" $?
grep -nF -e 'command: [' -e c084fc "$HOME/.config/oxide/shells/nova/"{AIClient,Theme}.qml
printf '[own]\nshell = true\n[shell]\nactive = "nova"\n' > "$HOME/.config/oxide/oxide.toml"

export XDG_CURRENT_DESKTOP=oxide
WAYLAND_DISPLAY=oxhost OXIDE_NORMAL=1 OXIDE_SIZE=2560x1080 OXIDE_OUTPUTS=2 oxide --winit > fake/desk.log 2>&1 &
until_ 30 oxide-ctl state; ok "Oxide runs" $?
WAYLAND_DISPLAY=$(sed 's/\x1b\[[0-9;]*m//g' fake/desk.log | grep -o 'wayland-[0-9]*' | head -1); export WAYLAND_DISPLAY
echo "=== Oxide on $WAYLAND_DISPLAY"; oxide-ctl state | head -c 1500; echo
sleep 5

echo "=== the panel"
oxide-ctl ipc ai open; sleep 4
picture off                                         # Nova is not there yet
fake/serve serve > fake/serve.log 2>&1 &
until_ 15 test -S "$XDG_RUNTIME_DIR/nova-oxide.sock"; ok "Nova listens" $?
[ "$(stat -c %a "$XDG_RUNTIME_DIR/nova-oxide.sock")" = 600 ]; ok "only for this user" $?
sleep 3
oxide-ctl input type xhallo; oxide-ctl input key Return
until_ 15 says 'say: Antwoord op xhallo'; ok "typed in the panel, and an answer" $?
sleep 1; oxide-ctl input type xkoop; oxide-ctl input key Return
until_ 15 says 'asks: Mag ik kopen'; ok "a question" $?
sleep 1; picture panel; press Allow
until_ 10 says 'say: gekocht'; ok "the button Allow" $?
sleep 1; oxide-ctl input type xkoop; oxide-ctl input key Return; sleep 3; press Deny
until_ 10 says 'say: niet gekocht'; ok "the button Deny" $?
sleep 1; picture answers
oxide-ctl ipc ai toggle; sleep 2

echo "=== her own window"
nova chat > fake/chat.log 2>&1 & chat=$!
window() { oxide-ctl state | grep -q '"Nova chat'; }
until_ 30 window; ok "nova chat opens a window" $?
sleep 4; oxide-ctl input type 'xvenster'; oxide-ctl input key Return
until_ 15 says 'say: Antwoord op xvenster'; ok "typed in the window, and an answer" $?
sleep 1; oxide-ctl input type xkoop; oxide-ctl input key Return; sleep 2; picture chat
was=$(count 'say: gekocht'); press Toestaan; sleep 2; [ "$(count 'say: gekocht')" -gt "$was" ]; ok "the button Toestaan" $?
timeout 10 nova chat; ok "a second one ends" $?
[ "$(oxide-ctl state | grep -o '"Nova chat' | wc -l)" = 1 ]; ok "and there is one window" $?
oxide-ctl window "$(oxide-ctl state | python -c 'import json, sys
s = json.load(sys.stdin); print(next(w["uid"] for w in s.get("state", s)["windows"] if w["title"].startswith("Nova chat")))')" close
gone() { ! kill -0 $chat; }
until_ 20 gone; ok "it ends with its window" $?
cat fake/chat.log
echo "=== what Nova heard"; cat fake/serve.log

echo "=== her hands"
cp test/wayland.ratel fake/src/test/
for f in *.ratel; do awk '/^test "/ { skip = 1 } !skip { print } /^}/ { skip = 0 }' "$f" > "fake/src/$f"; done
timeout -s QUIT -k 5 200 ratel test fake/src/test/wayland.ratel > fake/checks.log 2>&1; hands=$?
grep -v 'no leak check' fake/checks.log | uniq | cut -c1-400 | head -120
echo "ended with $hands"; [ $hands = 0 ] || bad=1
echo; echo "=== Oxide itself"; sed 's/\x1b\[[0-9;]*m//g' fake/desk.log | uniq | cut -c1-250 | tail -40
echo "=== its shell"; tail -n 25 "$HOME"/.cache/oxide/{shell,assistant}.log | cut -c1-250
exit $bad
