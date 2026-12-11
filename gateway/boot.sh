#!/system/bin/sh
set -eu
dir=${0%/*}
base=/data/adb/plr_charge
[ "$(getprop ro.product.model)" = PLR110 ] && [ "$(getprop ro.build.display.id)" = 'PLR110_16.0.5.705(CN01)' ] || exit 1
umask 077
mkdir -p "$base/boot" "$base/profiles" "$base/ui"
chmod 0700 "$base" "$base/boot" "$base/profiles" "$base/ui"
"$dir/bin/gateway" boot_sync_mode >/dev/null
[ -f "$base/boot/thermal.xml" ] || exit 0
"$dir/bin/gateway" boot_prepare >/dev/null
trap 'rm -f "$dir/.thermal.stage"' EXIT
chcon u:object_r:vendor_configs_file:s0 "$dir/.thermal.stage"
chmod 0444 "$dir/.thermal.stage"
/data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh "$dir/policy-mount.sh" test
/system/bin/sh "$dir/policy-mount.sh"

