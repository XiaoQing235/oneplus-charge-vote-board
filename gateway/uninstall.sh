#!/system/bin/sh
# External profiles and the XML are user-owned. Drop the early boot mirror.
rm -f /metadata/plr_charge.driver_mode
rm -f /metadata/plr_charge.custom.pending /metadata/plr_charge.custom.quarantine /metadata/plr_charge.custom.erofs.*
rm -f /metadata/plr_charge.led.erofs
