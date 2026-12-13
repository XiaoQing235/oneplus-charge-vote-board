#!/system/bin/sh
set -eu
dir=${0%/*}
p=/odm/etc/temperature_profile/sys_thermal_control_config.xml
stock=ad3ae0caa06c28267d3c3f711dd7835300616d92050de98cc3e364efe995d0dd
src=$dir/.thermal.stage
if [ "${1:-}" = test ] && [ -n "${3:-}" ]; then src=$3; fi
if [ "${2:-thermal}" = cfg ]; then
 p=/odm/etc/charge.cfg
 stock=1ea846b456db2313857fb17e5d777f30fb38c7e4a490428f74799e10fe556bd8
 src=$dir/.cfg.stage
fi
case "${2:-}" in res-*)
 [ -f "$dir/.$2.meta" ] || exit 1
 p=$(sed -n '1p' "$dir/.$2.meta")
 stock=$(sed -n '2p' "$dir/.$2.meta")
 src="$dir/.$2.stage" ;;
esac
bb=/data/adb/ksu/bin/busybox
digest() { local x; x=$(sha256sum "$1") || return 1; printf '%s\n' "${x%% *}"; }
case "${1:-}" in test|test-stock)
 [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ] || exit 1
 if grep -qE ' (shared|master):[0-9]+' /proc/self/mountinfo; then exit 1; fi
 if grep -Fq " $p " /proc/self/mountinfo; then umount "$p"; fi
;; esac
[ -f "$p" ] || exit 1
if [ "${2:-thermal}" = thermal ] && [ -f /data/adb/plr_charge/boot/thermal.origin ]; then
 stock=$(cat /data/adb/plr_charge/boot/thermal.origin)
fi
[ "$(digest "$p")" = "$stock" ] || exit 1
[ "${1:-}" != test-stock ] || exit 0
[ -f "$src" ] && [ ! -L "$src" ] || exit 1
label=$(ls -Zd "$p"); actual=$(ls -Zd "$src"); [ "${label%% *}" = "${actual%% *}" ] || exit 1
"$bb" mount -i -t none -o bind "$src" "$p"
if ! "$bb" mount -i -t none -o remount,bind,ro "$src" "$p" || [ "$(digest "$p")" != "$(digest "$src")" ]; then umount "$p"; exit 1; fi
