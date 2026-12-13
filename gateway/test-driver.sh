#!/system/bin/sh
set -eu
dir=${0%/*}
if [ "${1:-}" = "--inspect" ]; then
 /data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh -c '
 target=/vendor_dlkm/lib/modules/oplus_chg_v2.ko
 if grep -Fq " $target " /proc/self/mountinfo; then umount "$target" || exit 1; fi
 exec "$1" --inspect-custom "$2"
 ' sh "$dir/preinit/bin/plr705-led" "$2"
else
 /data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh -c '
 target=/vendor_dlkm/lib/modules/oplus_chg_v2.ko
 if grep -Fq " $target " /proc/self/mountinfo; then umount "$target" || exit 1; fi
 exec "$1" --test-custom "$2" "$3" "$4"
 ' sh "$dir/preinit/bin/plr705-led" "$1" "$2" "$3"
fi
