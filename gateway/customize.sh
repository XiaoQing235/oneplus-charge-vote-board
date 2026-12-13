[ "$KSU" = true ] || abort '需要 KernelSU 环境'
set_perm "$MODPATH/preinit/bin/plr705-led" 0 0 0755
set_perm "$MODPATH/bin/gateway" 0 0 0755
set_perm "$MODPATH/bin/gateway.sh" 0 0 0755
for script in boot.sh boot-completed.sh apply-slot.sh policy-mount.sh test-thermal.sh test-driver.sh post-fs-data.sh uninstall.sh; do
 set_perm "$MODPATH/$script" 0 0 0755
done
umask 077
base=/data/adb/plr_charge
mkdir -p "$base/boot" "$base/profiles" || abort '创建持久目录失败'
chmod 0700 "$base" "$base/boot" "$base/profiles" || abort '设置持久目录权限失败'

model=$(getprop ro.product.model)
build=$(getprop ro.build.display.id)
driver=/vendor_dlkm/lib/modules/oplus_chg_v2.ko
stock=c628a9a42ee82c13678daa96c551eab2d1ea685d18c270aa4bf8701fd4f16f82

if [ "$model" = PLR110 ] && [ "$build" = 'PLR110_16.0.5.705(CN01)' ] && [ "${KSU_LATE_LOAD:-0}" != 1 ] && /data/adb/ksud module preinit status >/dev/null 2>&1; then
 digest=$(sha256sum "$driver" 2>/dev/null || true)
 case ${digest%% *} in
  "$stock"|6dfb13b8852c22fae417f1545f91325d07b28f715c1660910d18b578cd16e581)
   image=$(sha256sum "$MODPATH/driver.erofs") || abort '读取内置驱动镜像失败'
   [ "${image%% *}" = d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc ] || abort '驱动镜像校验失败'
   tmp=$(mktemp /metadata/.plr-led.XXXXXXXX) || abort 'metadata 不可写'
   if ! cat "$MODPATH/driver.erofs" > "$tmp" || ! chmod 0600 "$tmp" || ! mv -f "$tmp" /metadata/plr_charge.led.erofs; then
    rm -f "$tmp"
    abort '镜像同步失败'
   fi
   if [ "${digest%% *}" = "$stock" ]; then
    (cd "$MODPATH/preinit" && /data/adb/ksu/bin/busybox unshare -m --propagation private ./bin/plr705-led --test-private) || abort '驱动隔离挂载自检失败'
   fi
   ui_print '已同步 .705 内置去亮屏限流驱动镜像（可在 App 内按需切换）。'
   ;;
  *)
   ui_print '当前驱动与 .705 原厂哈希不同，跳过内置 LED 镜像同步（通用网关及自定义驱动仍可用）。'
   ;;
 esac
else
 ui_print "当前系统 ($model / $build) 非 .705 基线或未开启 preinit，已启用通用硬件网关。"
fi

shash=$(sha256sum "$MODPATH/stock.xml")
[ "${shash%% *}" = 378bdb3aedd39817c0ae1c91880073eb3d137c95919593621eb41af84e25ffdc ] || abort '包内热控基线摘要不符'

if [ -e "$base/boot/driver_mode" ]; then
 "$MODPATH/bin/gateway" boot_sync_mode >/dev/null || ui_print '同步既有开机驱动模式失败，将保持原厂驱动'
else
 printf '%s\n' '{"value":"stock"}' | "$MODPATH/bin/gateway" stage_driver >/dev/null || abort '初始化驱动模式失败'
fi
ui_print '充电硬件网关 v1.0.0（协议 v4）安装完成，重启后通过充电投票板 App 控制。'
