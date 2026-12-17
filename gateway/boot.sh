#!/system/bin/sh
set -eu
dir=${0%/*}
# Do not replay settings from the previous firmware after an OTA.
[ "$(getprop ro.product.model)" = PLR110 ] || exit 0
[ "$(getprop ro.build.display.id)" = 'PLR110_16.0.5.705(CN01)' ] || exit 0
base=/data/adb/plr_charge
umask 077
mkdir -p "$base/boot" "$base/profiles"
chmod 0700 "$base" "$base/boot" "$base/profiles"
"$dir/bin/gateway" boot_sync_mode >/dev/null || true
for slot in thermal cfg; do
 if ! /system/bin/sh "$dir/apply-slot.sh" "$slot"; then
  log -t ChargeBoard "slot $slot skipped; stock file preserved"
 fi
done
for record in "$base"/boot/resources/*.json; do
 [ -f "$record" ] || continue
 id=${record##*/}; id=${id%.json}
 /system/bin/sh "$dir/apply-slot.sh" "res-$id" || log -t ChargeBoard "resource $id skipped"
done
