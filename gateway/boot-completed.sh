#!/system/bin/sh
# KernelSU invokes this once after Android reaches BOOT_COMPLETED.
rm -f /data/adb/plr_charge/boot/thermal.pending /data/adb/plr_charge/boot/cfg.pending
rm -f /data/adb/plr_charge/boot/res-*.pending
rm -f /metadata/plr_charge.custom.pending
