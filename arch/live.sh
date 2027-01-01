#!/bin/bash
# The test of arch/wayland.sh in a small Arch that really starts, with a login on console 1: bash arch/live.sh kde|gnome packages...
# Only for a machine of GitHub that is thrown away: it takes the console and loads drivers. For .github/workflows/arch.yml.
if [ "$1" = inside ]; then                  # in the small Arch, before its systemd starts
    desk=$2; shift 2; cd /w || exit 1
    pacman -Syu --noconfirm --needed git go dbus foot zenity at-spi2-core ttf-dejavu xorg-xwayland wl-clipboard wtype grim ffmpeg mesa tesseract tesseract-data-eng tesseract-data-nld "$@" > /dev/null
    useradd -m tester
    (cd ratel && go build -buildvcs=false -trimpath -o /usr/local/bin/ratel .)
    install -Dm644 -t /usr/share/gnome-shell/extensions/nova@bent-syntax.github.io nova/arch/gnome/*
    (cd nova && ratel build nova.ratel -o /usr/local/bin/nova); chown -R tester nova
    sed -i /vkms/d /usr/lib/udev/rules.d/*mutter* 2> /dev/null         # GNOME leaves a made-up card alone
    cat > /home/tester/.bash_profile <<END
if [ "\$(tty)" = /dev/tty1 ] && [ ! -e /w/nova/begun ]; then
    touch /w/nova/begun; sleep 3
    bash /w/nova/arch/wayland.sh $desk live > /w/nova/hands.log 2>&1
    touch /w/nova/ended
fi
END
    at=/etc/systemd/system; mkdir -p $at/getty@tty1.service.d $at/multi-user.target.wants
    printf '[Service]\nExecStart=\nExecStart=-/usr/bin/agetty --autologin tester --noclear %%I linux\n' > $at/getty@tty1.service.d/login.conf
    printf '[Unit]\nAfter=systemd-udevd.service\nBefore=systemd-logind.service getty@tty1.service\n[Service]\nType=oneshot\nExecStart=/usr/bin/udevadm trigger --settle --subsystem-match=input --subsystem-match=drm --subsystem-match=misc --subsystem-match=graphics\nExecStart=/usr/bin/chmod 666 /dev/uinput\nTimeoutStartSec=20\n' > $at/devices.service
    ln -sf $at/devices.service $at/multi-user.target.wants/
    ln -sf /usr/lib/systemd/system/getty@.service $at/multi-user.target.wants/getty@tty1.service
    for u in console-getty systemd-firstboot systemd-homed-firstboot systemd-udev-trigger systemd-networkd systemd-networkd-wait-online systemd-resolved systemd-sysctl systemd-timesyncd; do ln -sf /dev/null $at/$u.service; done
    systemd-machine-id-setup; ln -sf multi-user.target /usr/lib/systemd/system/default.target
    echo prepared; touch /w/nova/prepared
    exec /usr/lib/systemd/systemd
fi
desk=$1
cd "$(dirname "$0")/../.." || exit 1
sudo apt-get install -y "linux-modules-extra-$(uname -r)" > /dev/null 2>&1
sudo modprobe uinput; sudo modprobe vkms; sudo modprobe vgem; sudo systemctl stop getty@tty1
docker run -d --name arch --privileged --network host --cgroupns=private --tmpfs /run --tmpfs /tmp:exec -v /dev:/dev -v "$PWD:/w" archlinux:latest bash /w/nova/arch/live.sh inside "$@" > /dev/null 2>&1
until_there() { for i in $(seq "$2"); do [ -e "nova/$1" ] && return; sleep 2; done; echo "FAILED: not $1"; false; }
until_there prepared 210 && until_there begun 30 && until_there ended 160
cat nova/hands.log 2> /dev/null
echo; echo "=== the login"; docker logs arch 2>&1 | tail -15
in_arch() { timeout 20 docker exec arch bash -c "$1" < /dev/null 2>&1 | cut -c1-200; }
in_arch 'systemctl is-system-running; systemctl list-jobs --no-pager | head; loginctl list-sessions; cat /sys/class/tty/tty0/active; ls -l /dev/dri /dev/tty1 /dev/uinput'
in_arch 'loginctl seat-status seat0 --no-pager | head -30; systemctl status getty@tty1 --no-pager | tail -12'
in_arch 'journalctl -b -p warning --no-pager | tail -25'
grep -q '^ended with 0$' nova/hands.log
