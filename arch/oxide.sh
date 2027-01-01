#!/bin/bash
# The real desktop Oxide on a screen that nobody sees, as a window in a Sway without a screen: typing to Nova in its panel and in her own window, and then her hands. Claude is a fake.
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
# Clicks on the button that says yes, or the one next to it that says no. The yes is the only purple thing of that height; what somebody typed is higher, and Stop is at the bottom.
press() {
    local at; at=$(grim -g '0,0 1280x1000' -t ppm - | python -c 'import sys
kind, size, _, px = sys.stdin.buffer.read().split(b"\n", 3)
w, h = map(int, size.split())
purple = lambda x, y: 0 <= x < w and 0 <= y < h and all(abs(a - b) < 8 for a, b in zip(px[(y * w + x) * 3:][:3], (0xc0, 0x84, 0xfc)))
def find():
    for y in range(40, h):
        row = px[y * w * 3:(y + 1) * w * 3]
        if b"\xc0\x84\xfc" * 40 not in row: continue
        for x in range(1, w):
            if not purple(x, y) or purple(x - 1, y): continue
            right = x
            while purple(right, y): right += 1
            if not 40 <= right - x <= 130: continue
            down = y
            while purple(x + 5, down): down += 1
            up = y
            while purple(x + 5, up): up -= 1
            if 30 <= down - up - 1 <= 36: return x, right, (up + down) // 2
yes = find()
if yes: print((yes[0] + yes[1]) // 2 if sys.argv[1] == "yes" else yes[1] + 40, yes[2])' "$1")
    echo "$1 is at ${at:-no place}"; [ -n "$at" ] && oxide-ctl input click $at
}

# how many windows with this at the start of their title; or the number of the first
windows() { oxide-ctl state | python -c 'import json, sys
s = json.load(sys.stdin); w = [w["uid"] for w in s.get("state", s)["windows"] if w["title"].startswith(sys.argv[1])]; print(w[0] if sys.argv[2:] and w else len(w))' "$@"; }

# there is no login here, and no answer counts as locked
mkdir -p fake/bin; echo no > fake/locked
printf '#!/bin/sh\ncase "$*" in *Display*) echo 1;; *LockedHint*) cat %s/locked;; esac\n' "$shots" > fake/bin/loginctl; chmod +x fake/bin/loginctl; export PATH=$shots/bin:$PATH

echo "=== with a made-up panel and an invisible browser"
for t in test_oxide test_chat; do timeout 150 ratel run $t.ratel > fake/$t.log 2>&1; ok $t $?; tail -n 12 fake/$t.log; done

ratel build test_chat.ratel -o fake/serve || exit 1
printf '%s\n' 'output HEADLESS-1 resolution 2560x1080' 'default_border none' "exec echo \$WAYLAND_DISPLAY > $shots/host" > fake/sway.conf; rm -f fake/host
WLR_BACKENDS=headless WLR_RENDERER=pixman sway -c fake/sway.conf > fake/host.log 2>&1 &       # in KWin the picture stands still
until_ 20 test -s fake/host; host=$(cat fake/host)
until_ 20 test -S "$XDG_RUNTIME_DIR/$host" || { echo "FAILED: no desktop to hide it in"; tail -20 fake/host.log; exit 1; }

nova-oxide; ok "nova-oxide makes the shell" $?
nova-oxide > /dev/null; ok "and again, as after an update" $?
grep -nF -e 'command: [' -e c084fc "$HOME/.config/oxide/shells/nova/"{AIClient,Theme}.qml
printf '[own]\nshell = true\n[shell]\nactive = "nova"\n' > "$HOME/.config/oxide/oxide.toml"
mkdir -p "$HOME/.local/state/oxide"; touch "$HOME/.local/state/oxide/welcome-seen"

export XDG_CURRENT_DESKTOP=oxide
WAYLAND_DISPLAY=$host OXIDE_NORMAL=1 OXIDE_SIZE=2560x1080 OXIDE_OUTPUTS=2 oxide --winit > fake/desk.log 2>&1 &
until_ 30 oxide-ctl state; ok "Oxide runs" $?
WAYLAND_DISPLAY=$(sed 's/\x1b\[[0-9;]*m//g' fake/desk.log | grep -o 'name="wayland-[0-9]*' | head -1 | cut -d '"' -f 2); export WAYLAND_DISPLAY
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
sleep 1; picture panel; press yes
until_ 10 says 'say: gekocht'; ok "the button Allow" $?
sleep 1; oxide-ctl input type xkoop; oxide-ctl input key Return; sleep 3; press no
until_ 10 says 'say: niet gekocht'; ok "the button Deny" $?
echo yes > fake/locked; sleep 1.5; oxide-ctl input type xslot; oxide-ctl input key Return
until_ 10 says 'say: De pc is vergrendeld.'; ok "a locked PC refuses" $?; says 'Antwoord op xslot'; [ $? != 0 ]; ok "and Claude does not hear it" $?
echo no > fake/locked; sleep 1.5; picture answers
oxide-ctl ipc ai toggle; sleep 2

echo "=== her own window"
nova chat > fake/chat.log 2>&1 & chat=$!
window() { [ "$(windows 'Nova chat')" = 1 ]; }
until_ 30 window; ok "nova chat opens a window" $?
sleep 4; oxide-ctl input type 'xvenster'; oxide-ctl input key Return
until_ 15 says 'say: Antwoord op xvenster'; ok "typed in the window, and an answer" $?
sleep 1; oxide-ctl input type xkoop; oxide-ctl input key Return; sleep 2; picture chat
was=$(count 'say: gekocht'); press yes; sleep 2; [ "$(count 'say: gekocht')" -gt "$was" ]; ok "the button Toestaan" $?
timeout 10 nova chat; ok "a second one ends" $?
window; ok "and there is one window" $?
oxide-ctl window "$(windows 'Nova chat' first)" close > /dev/null
gone() { ! kill -0 $chat; }
until_ 20 gone; ok "it ends with its window" $?
cat fake/chat.log
echo "=== what Nova heard"; cat fake/serve.log

echo "=== her hands"
DISPLAY=$(grep -o 'XWayland ready on :[0-9]*' fake/desk.log | head -1 | grep -o ':[0-9]*'); export DISPLAY        # for her bar
cp test/wayland.ratel fake/src/test/
for f in *.ratel; do awk '/^test "/ { skip = 1 } !skip { print } /^}/ { skip = 0 }' "$f" > "fake/src/$f"; done
timeout -s QUIT -k 5 200 ratel test fake/src/test/wayland.ratel > fake/checks.log 2>&1; hands=$?
grep -v 'no leak check' fake/checks.log | uniq | cut -c1-400 | head -120
echo "ended with $hands"; [ $hands = 0 ] || bad=1
echo; echo "=== Oxide itself"; sed 's/\x1b\[[0-9;]*m//g' fake/desk.log | uniq | cut -c1-250 | tail -25
echo "=== what it is hidden in"; cut -c1-250 fake/host.log | tail -15
echo "=== its shell"; tail -n 25 "$HOME"/.cache/oxide/{shell,assistant}.log | cut -c1-250
exit $bad
