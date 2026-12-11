#!/system/bin/sh
set -eu
dir=${0%/*}
base=/data/adb/plr_charge/boot
case "$1" in
 thermal) [ -f "$base/thermal.xml" ] || exit 0
   "$dir/bin/gateway" boot_prepare >/dev/null
   src=$dir/.thermal.stage
   target=/odm/etc/temperature_profile/sys_thermal_control_config.xml ;;
 cfg) [ -f "$base/charge.cfg" ] || exit 0
   src=$dir/.cfg.stage; target=/odm/etc/charge.cfg
   size=$(wc -c < "$base/charge.cfg")
   [ "$size" -gt 0 ] && [ "$size" -le 262144 ] || exit 1
   cp "$base/charge.cfg" "$src" ;;
 *) exit 1 ;;
esac
trap 'rm -f "$src"' EXIT
label=$(ls -Zd "$target"); label=${label%% *}
case "$1" in thermal) [ "$label" = u:object_r:vendor_configs_file:s0 ] || exit 1 ;; esac
chcon "$label" "$src"
chmod 0444 "$src"
/data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh "$dir/policy-mount.sh" test "$1"
/system/bin/sh "$dir/policy-mount.sh" apply "$1"
