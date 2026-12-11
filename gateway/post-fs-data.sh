#!/system/bin/sh
# Run once before the battery service starts and before it caches its policy.
exec /data/adb/ksu/bin/busybox nsenter -t 1 -m -- /system/bin/sh "${0%/*}/boot.sh"
