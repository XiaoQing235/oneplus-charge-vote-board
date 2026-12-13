#!/system/bin/sh
umask 077
dir=${0%/*}
fail() { printf '{"ok":false,"code":"%s","error":"%s"}\n' "$1" "$2"; exit 1; }
[ "$#" -eq 1 ] || fail invalid '需要一个命令'
[ -x "$dir/gateway" ] || fail unavailable '缺少 ARM64 后端'
case "$1" in
 serve)
  [ "$(id -u)" = 0 ] || fail unavailable '需要 root'
  mkdir -p /data/adb/plr_charge
  exec "$dir/gateway" serve ;;
 dmesg_charge|log|dumpsys|getprop|read_dt|votables|resources|read_resource|read_thermal|list_dir|capabilities|snapshot|read_batch|inspect|votable_detail|journal|profiles|get_profile)
  exec "$dir/gateway" "$1" ;;
 setprop|clear_journal|clear_quarantine|stage_driver_file|stage_resource|clear_resource|stage_cfg|clear_cfg|batch|write_raw|vote|write|force|release|release_all|restore_all|save_profile|delete_profile|stage_thermal|clear_thermal|stage_driver)
  [ "$(id -u)" = 0 ] || fail unavailable '需要 root'
  mkdir -p /data/adb/plr_charge
  out=$(/data/adb/ksu/bin/busybox flock -w 2 /data/adb/plr_charge/gateway.lock "$dir/gateway" "$1")
  rc=$?
  [ -n "$out" ] || fail busy '控制锁忙或执行失败'
  printf '%s\n' "$out"
  exit "$rc" ;;
 *) fail invalid '未知命令' ;;
esac
