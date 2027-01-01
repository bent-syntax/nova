#!/bin/bash
# The test of arch/wayland.sh in a small Arch that really starts, with a login on console 1: bash arch/live.sh kde|gnome packages...
# Only for a machine of GitHub that is thrown away: it takes the console and loads drivers. For .github/workflows/arch.yml.
desk=$1; shift
cd "$(dirname "$0")/../.." || exit 1
sudo apt-get install -y "linux-modules-extra-$(uname -r)" > /dev/null 2>&1
sudo modprobe uinput; sudo modprobe vkms; sudo modprobe vgem; sudo systemctl stop getty@tty1
docker run -d --name arch --privileged --network host --cgroupns=private --tmpfs /run --tmpfs /tmp:exec -v /dev:/dev -v "$PWD:/w" archlinux:latest /usr/lib/systemd/systemd > /dev/null
in_arch() { timeout 420 docker exec arch bash -c "$1" < /dev/null; }
in_arch "systemctl mask --now systemd-udev-trigger systemd-networkd systemd-resolved systemd-sysctl" > /dev/null 2>&1
in_arch "pacman -Syu --noconfirm --needed git go dbus foot zenity at-spi2-core ttf-dejavu xorg-xwayland wl-clipboard wtype grim ffmpeg mesa tesseract tesseract-data-eng tesseract-data-nld $* > /dev/null
    useradd -m tester; chmod 666 /dev/uinput; cd /w
    (cd ratel && go build -buildvcs=false -trimpath -o /usr/local/bin/ratel .)
    install -Dm644 -t /usr/share/gnome-shell/extensions/nova@bent-syntax.github.io nova/arch/gnome/*
    chown -R tester nova; cd nova && ratel build nova.ratel -o /usr/local/bin/nova
    sed -i /vkms/d /usr/lib/udev/rules.d/*mutter* 2> /dev/null
    echo '[ \$(tty) != /dev/tty1 ] || [ -e /w/nova/begun ] || { touch /w/nova/begun; bash /w/nova/arch/wayland.sh $desk live > /w/nova/hands.log 2>&1; touch /w/nova/ended; }' > /home/tester/.bash_profile
    mkdir -p /etc/systemd/system/getty@tty1.service.d
    printf '[Service]\nExecStart=\nExecStart=-/usr/bin/agetty --autologin tester --noclear %%I linux\n' > /etc/systemd/system/getty@tty1.service.d/login.conf
    systemctl daemon-reload; systemctl restart systemd-udevd systemd-logind
    udevadm trigger --subsystem-match=input --subsystem-match=drm --subsystem-match=misc --subsystem-match=graphics; udevadm settle
    systemctl restart getty@tty1; timeout 10 chvt 1"
for i in $(seq 66); do [ -e nova/ended ] && break; [ "$i" -lt 12 ] || [ -e nova/begun ] || { echo "FAILED: nobody logged in"; break; }; sleep 5; done
cat nova/hands.log 2> /dev/null
echo; echo "=== the login"; in_arch "loginctl list-sessions; loginctl seat-status seat0 | head -30; ls -l /dev/dri /dev/tty1 /dev/uinput; systemctl status getty@tty1 --no-pager | tail -12; journalctl -b -p warning --no-pager | tail -25"
grep -q '^ended with 0$' nova/hands.log
