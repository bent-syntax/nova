#!/bin/bash
# Nova's hands on a Wayland desktop that nobody sees: bash arch/wayland.sh sway|kde|gnome [live]. Needs ratel and nova in PATH. For .github/workflows/arch.yml.
# live: in a real login on a console, where the desktop has a (made-up) graphics card and reads the mouse and the keyboard. Without it KDE and GNOME run without those.
set -uo pipefail
cd "$(dirname "$0")/.."
desk=$1 live=${2:-} shots=$PWD/fake
unset DISPLAY WAYLAND_DISPLAY SWAYSOCK
export XDG_SESSION_TYPE=wayland LIBGL_ALWAYS_SOFTWARE=1 GSK_RENDERER=cairo NOVA_SHOTS=$shots
mkdir -p fake/src/test "$HOME"/{Downloads,Documents}; rm -f fake/env
trap 'kill $(jobs -p) 2> /dev/null' EXIT
if [ -z "$live" ]; then
    export XDG_RUNTIME_DIR=/tmp/run-$(id -u); mkdir -p -m 700 "$XDG_RUNTIME_DIR"
    eval "$(dbus-launch --sh-syntax)"
    [ "$desk" = sway ] || export NOVA_NO_INPUT=1
fi
printf '#!/bin/sh\nenv > %s/env\n' "$shots" > fake/env.sh; chmod +x fake/env.sh
there() { for i in $(seq 40); do [ -s fake/env ] && return; kill -0 $! 2> /dev/null || return 1; sleep 0.5; done; false; }
case $desk in
sway)
    export XDG_CURRENT_DESKTOP=sway
    printf '%s\n' 'output HEADLESS-1 resolution 1600x900 position 0 0' 'output HEADLESS-2 resolution 1280x720 position 1600 0' "exec $shots/env.sh" > fake/sway.conf
    WLR_BACKENDS=headless,libinput WLR_HEADLESS_OUTPUTS=2 WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1 LIBSEAT_BACKEND=seatd sway -c fake/sway.conf > fake/desk.log 2>&1 &
    there
    ;;
kde)
    export XDG_CURRENT_DESKTOP=KDE KDE_FULL_SESSION=true KDE_SESSION_VERSION=6 QT_FORCE_STDERR_LOGGING=1 QT_LOGGING_RULES='kwin_scripting.debug=true;js.debug=true;kwin_core.warning=false'
    how=(--virtual --width 1600 --height 900 --output-count 2)
    see=(gdb -batch -ex 'handle all nostop noprint pass' -ex 'handle SIGSEGV SIGABRT stop print' -ex run -ex bt --args)      # says where KWin falls over
    [ -z "$live" ] || { how=(--drm); see=(); unset LIBGL_ALWAYS_SOFTWARE; export QT_LOGGING_RULES='kwin_*.debug=true'; }
    for with in DRAW=any KWIN_DRM_DEVICES=/dev/dri/$(basename /sys/devices/*/vkms/drm/card?) KWIN_COMPOSE=Q KWIN_DRM_NO_AMS=1 LIBGL_ALWAYS_SOFTWARE=1; do      # a made-up card does not like every way
        rm -f fake/env
        env -u XDG_CURRENT_DESKTOP -u KDE_FULL_SESSION "$with" "${see[@]}" kwin_wayland "${how[@]}" --xwayland --no-lockscreen --socket nova-0 "$shots/env.sh" >> fake/desk.log 2>&1 &
        there && sleep 1 && ! gdbus call --session --timeout 5 --dest org.kde.KWin --object-path /KWin --method org.kde.KWin.supportInformation | grep -q Placeholder && break
        echo "KWin: no screen with $with"; kill $! 2> /dev/null; sleep 2
    done
    ;;
gnome)
    export XDG_CURRENT_DESKTOP=GNOME
    gsettings set org.gnome.shell enabled-extensions "['nova@bent-syntax.github.io']"
    gsettings set org.gnome.shell welcome-dialog-last-shown-version 999
    how=(--headless --virtual-monitor 1600x900 --virtual-monitor 1280x720)
    [ -z "$live" ] || how=()
    gnome-shell "${how[@]}" --wayland-display=nova-0 > fake/desk.log 2>&1 &
    for i in $(seq 30); do gdbus wait --session --timeout 1 be.nova.Desk 2> /dev/null && break; kill -0 $! 2> /dev/null || break; done
    printf 'WAYLAND_DISPLAY=nova-0\nDISPLAY=:0\nXAUTHORITY=%s\n' "$(ls "$XDG_RUNTIME_DIR"/.mutter-Xwaylandauth.* 2> /dev/null | head -1)" > fake/env
    ;;
esac
sleep 2
if kill -0 $! 2> /dev/null; then
    while IFS= read -r line; do export "$line"; done < <(grep -E '^(WAYLAND_DISPLAY|DISPLAY|XAUTHORITY|SWAYSOCK)=' fake/env)
    echo "=== $desk $live: ${WAYLAND_DISPLAY:-no Wayland} ${DISPLAY:-no X11}"
    dbus-update-activation-environment --all 2> /dev/null
    [ -n "$live" ] || (cd ../ratel && CGO_ENABLED=0 go test -count=1 -run TestFont ./addon/glass 2>&1 | cut -c1-250 | head -40)
    cp test/wayland.ratel fake/src/test/
    for f in *.ratel; do awk '/^test "/ { skip = 1 } !skip { print } /^}/ { skip = 0 }' "$f" > "fake/src/$f"; done
    timeout -s QUIT -k 5 240 ratel test fake/src/test/wayland.ratel > fake/checks.log 2>&1; bad=$?
    grep -v 'no leak check' fake/checks.log | uniq | cut -c1-400 | head -150
    echo "ended with $bad"
else
    echo "FAILED: $desk does not run here"; bad=1
fi
echo; echo "=== the desktop itself"; grep -v '^\[New\|^\[Thread\|debuginfod\|^Signal  \|^SIG' fake/desk.log | uniq | cut -c1-250 | tail -60
exit $bad
