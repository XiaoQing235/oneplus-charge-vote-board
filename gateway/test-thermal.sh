#!/system/bin/sh
set -eu
dir=${0%/*}
src=$1
chcon u:object_r:vendor_configs_file:s0 "$src"
chmod 0444 "$src"
exec /data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh "$dir/policy-mount.sh" test thermal "$src"
