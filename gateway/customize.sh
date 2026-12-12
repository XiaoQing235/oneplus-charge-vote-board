[ "$(getprop ro.product.model)" = PLR110 ] && [ "$(getprop ro.build.display.id)" = 'PLR110_16.0.5.705(CN01)' ] || abort '仅适配 PLR110_16.0.5.705(CN01)'
[ "$KSU" = true ] && [ "${KSU_LATE_LOAD:-0}" != 1 ] && /data/adb/ksud module preinit status >/dev/null 2>&1 || abort '需要当前内核支持 KernelSU preinit'
driver=/vendor_dlkm/lib/modules/oplus_chg_v2.ko
stock=c628a9a42ee82c13678daa96c551eab2d1ea685d18c270aa4bf8701fd4f16f82
digest=$(sha256sum "$driver") || abort '读取当前驱动失败'
case ${digest%% *} in
  "$stock"|6dfb13b8852c22fae417f1545f91325d07b28f715c1660910d18b578cd16e581) ;;
  *) abort '当前驱动与适配的固件不匹配' ;;
esac
ls -Z "$driver" | grep -q '^u:object_r:vendor_file:s0 ' || abort '当前驱动安全标签不匹配'
image=$(sha256sum "$MODPATH/driver.erofs") || abort '读取驱动镜像失败'
[ "${image%% *}" = d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc ] || abort '驱动镜像校验失败'
tmp=$(mktemp /metadata/.plr-led.XXXXXXXX) || abort 'metadata 不可写'
if ! cat "$MODPATH/driver.erofs" > "$tmp" || ! chmod 0600 "$tmp" || ! mv -f "$tmp" /metadata/plr_charge.led.erofs; then rm -f "$tmp"; abort '镜像同步失败'; fi
set_perm "$MODPATH/preinit/bin/plr705-led" 0 0 0755
set_perm "$MODPATH/bin/gateway" 0 0 0755
set_perm "$MODPATH/bin/gateway.sh" 0 0 0755
for script in boot-completed.sh apply-slot.sh policy-mount.sh test-thermal.sh; do set_perm "$MODPATH/$script" 0 0 0755; done
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
umask 077
base=/data/adb/plr_charge
mkdir -p "$base/boot" "$base/profiles" || abort '创建持久目录失败'
chmod 0700 "$base" "$base/boot" "$base/profiles" || abort '设置持久目录权限失败'
if [ "${digest%% *}" = "$stock" ]; then
 (cd "$MODPATH/preinit" && /data/adb/ksu/bin/busybox unshare -m --propagation private ./bin/plr705-led --test-private) || abort '驱动隔离挂载自检失败'
fi
shash=$(sha256sum "$MODPATH/stock.xml")
[ "${shash%% *}" = 378bdb3aedd39817c0ae1c91880073eb3d137c95919593621eb41af84e25ffdc ] || abort '包内热控基线摘要不符'
/data/adb/ksu/bin/busybox unshare -m --propagation private /system/bin/sh "$MODPATH/policy-mount.sh" test-stock || abort '隔离视图中的原厂热控摘要不符'
if [ -e "$base/boot/driver_mode" ]; then
 "$MODPATH/bin/gateway" boot_sync_mode >/dev/null || abort '同步开机驱动选择失败'
else
 printf '%s\n' '{"value":"led"}' | "$MODPATH/bin/gateway" stage_driver >/dev/null || abort '初始化驱动模式失败'
fi
ui_print '网关已暂存，重启后从充电投票板 App 操作。'
