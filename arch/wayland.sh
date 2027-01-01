#!/bin/bash
# Nova's hands on a Wayland desktop without a screen: bash arch/wayland.sh sway|kde|gnome. Needs ratel and nova in PATH. For .github/workflows/arch.yml.
set -uo pipefail
cd "$(dirname "$0")/.."
desk=$1 shots=$PWD/fake
unset DISPLAY WAYLAND_DISPLAY SWAYSOCK
export XDG_RUNTIME_DIR=/tmp/run-$(id -u) XDG_SESSION_TYPE=wayland LIBGL_ALWAYS_SOFTWARE=1 GSK_RENDERER=cairo NOVA_SHOTS=$shots
mkdir -p -m 700 "$XDG_RUNTIME_DIR"; mkdir -p fake/src/test "$HOME"/{Downloads,Documents}
trap 'kill $(jobs -p) 2> /dev/null' EXIT
eval "$(dbus-launch --sh-syntax)"
case $desk in
sway)
    export XDG_CURRENT_DESKTOP=sway
    printf '%s\n' 'output HEADLESS-1 resolution 1600x900 position 0 0' 'output HEADLESS-2 resolution 1280x720 position 1600 0' "exec env > $shots/env" > fake/sway.conf
    WLR_BACKENDS=headless,libinput WLR_HEADLESS_OUTPUTS=2 WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1 LIBSEAT_BACKEND=seatd sway -c fake/sway.conf > fake/desk.log 2>&1 &
    ;;
kde)
    export XDG_CURRENT_DESKTOP=KDE KDE_FULL_SESSION=true KDE_SESSION_VERSION=6 NOVA_NO_INPUT=1
    printf '#!/bin/sh\nenv > %s/env\n' "$shots" > fake/env.sh; chmod +x fake/env.sh
    kwin_wayland --virtual --width 1600 --height 900 --output-count 2 --xwayland --no-lockscreen --socket nova-0 "$shots/env.sh" > fake/desk.log 2>&1 &
    ;;
gnome)
    export XDG_CURRENT_DESKTOP=GNOME NOVA_NO_INPUT=1
    gsettings set org.gnome.shell enabled-extensions "['nova@bent-syntax.github.io']"
    gsettings set org.gnome.shell welcome-dialog-last-shown-version 999
    gnome-shell --headless --wayland-display=nova-0 --virtual-monitor 1600x900 --virtual-monitor 1280x720 > fake/desk.log 2>&1 &
    for i in $(seq 40); do gdbus wait --session --timeout 1 be.nova.Desk 2> /dev/null && break; done
    printf 'WAYLAND_DISPLAY=nova-0\nDISPLAY=:0\nXAUTHORITY=%s\n' "$(ls "$XDG_RUNTIME_DIR"/.mutter-Xwaylandauth.* 2> /dev/null | head -1)" > fake/env
    ;;
esac
for i in $(seq 40); do [ -s fake/env ] && break; sleep 0.5; done; sleep 2
while IFS= read -r line; do export "$line"; done < <(grep -E '^(WAYLAND_DISPLAY|DISPLAY|XAUTHORITY|SWAYSOCK)=' fake/env)
echo "=== $desk: ${WAYLAND_DISPLAY:-no Wayland} ${DISPLAY:-no X11}"
dbus-update-activation-environment --all 2> /dev/null

cp test/wayland.ratel fake/src/test/
for f in *.ratel; do awk '/^test "/ { skip = 1 } !skip { print } /^}/ { skip = 0 }' "$f" > "fake/src/$f"; done
timeout -s QUIT -k 5 240 ratel test fake/src/test/wayland.ratel > fake/checks.log 2>&1; bad=$?
grep -v 'no leak check' fake/checks.log | cut -c1-400 | head -150
echo; echo "=== the desktop itself"; cut -c1-250 fake/desk.log | tail -60
exit $bad
