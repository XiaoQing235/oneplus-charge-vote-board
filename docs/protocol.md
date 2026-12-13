# Charge Vote Board 硬件网关协议 v4

底座版本 `1.0.0`，协议版本 `4`（`compatibleProtocols: [2, 3, 4]`），向下兼容 v2/v3 单次调用接口。

## 传输模式

1. **常驻 NDJSON 管道模式（推荐，v4 新增）**：
   客户端通过 `su -c "exec /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh serve"` 建立持久进程管道。每行发送一条 UTF-8 JSON：
   ```json
   {"id": 1, "cmd": "read_batch", "data": {"keys": ["/sys/class/power_supply/battery/capacity"]}}
   ```
   网关逐行返回：
   ```json
   {"id": 1, "ok": true, "data": {"/sys/class/power_supply/battery/capacity": {"value": "82"}}}
   ```
   所有写命令在网关内部自动获取同一把排他 `flock` 文件锁（`/data/adb/plr_charge/gateway.lock`，等待上限 2 秒）。关闭 stdin 即自然退出，无系统后台常驻进程。
2. **单次调用模式（v2/v3 兼容）**：
   `/system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh COMMAND`，stdin 传入 JSON，stdout 返回 `{"ok":true,"data":...}` 或 `{"ok":false,"code":"...","error":"..."}`。

## 权限与安全边界

- **不再锁死单一固件号**：通用读写、投票器、Settings、Prop、Dumpsys、日志、Profile 与通用资源槽位在任何已授权 root 的设备及 OTA 版本上均可使用；`capabilities.matched` 仅标识是否匹配内置 `.705` LED 驱动基线。
- **开放的内核路径域**：允许访问规范路径下的 `/sys`（支持保持在 `/sys` 内的合法设备符号链接）、`/proc` 与完整只读 `/sys/firmware/devicetree/base`；显式禁止高危内核内存与核心转储路径（如 `/proc/kcore`、`/proc/*/mem`、`/proc/sysrq-trigger`、设备树写入及越域符号链接）。
- **无关键词白名单限制**：`settings`（`system` / `global` / `secure`）与 `getprop` / `setprop` 支持任意合法键名；`list_dir` 传入 `settings:*` 或 `props` 时支持可选 `filter` 子串过滤。

## 命令清单

| 命令 | 请求字段 | 说明 |
|---|---|---|
| `ping` | `{}`（仅 `serve` 模式） | 返回 `"pong"`，用于管道握手与保活 |
| `capabilities` | `{}` | 返回网关版本、协议版本、机型、固件、内核、常用域、开放根域、资源目录、投票组入口与命令集 |
| `snapshot` | `{}` | 兼容聚合快照（电池/USB/控制节点/核心投票组/热控策略/槽位与隔离状态），优化为单次 `settings list` |
| `votables` | 可选 `keys`、`detail` | 一次纯文件读取全部（或指定）`/proc/oplus-votable/*` 投票组状态，零子进程开销 |
| `votable_detail` | `group` | 返回指定投票组完整 `status`、生效值与强制状态 |
| `list_dir` | `key`、可选 `filter` | 浏览 `/sys`、`/proc`、设备树、`settings`、`settings:system|global|secure`、`props` |
| `inspect` | `key` | 查询节点/设置/属性/投票组的可读可写权限与类型 |
| `read_batch` | `keys`（1..256） | 混合批量读取：支持 `/sys/*`、`/proc/*`、`setting:*`、`prop:*`、`dt:*`、`votable:*`、`dump:*` |
| `read_dt` | `key` | 读取 `/sys/firmware/devicetree/base/*` 属性，返回 `hex`、`bytes`、对齐 `u32` 与可读 `text` |
| `getprop` / `setprop` | `key`、`value`、可选 `filter` | 读取单个或全部系统属性 / 设置系统属性 |
| `dumpsys` | `service`、可选 `args`、`maxBytes` | 执行通用只读 `dumpsys` 查询（默认上限 256 KiB，最高 1 MiB） |
| `log` | `source`（`dmesg`/`logcat`）、`filter`（逗号分隔关键词）、`lines`、`maxBytes` | 通用内核/系统日志检索（保留 `dmesg_charge` 兼容别名） |
| `write_raw` / `write` | `key`、`value`、可选 `opaque`、`track`、`forceWrite`、`noVerify` | 写入 sysfs/proc/Settings/Prop；支持非追踪直写（`track=false`）及外部改写覆盖（`forceWrite=true`） |
| `force` / `release` / `release_all` | `group`、`value`、可选 `track`、`forceWrite` | 操纵投票组调试强制值或交还原厂仲裁 |
| `vote` | `group`、`value`、可选 `opaque`、`track`、`forceWrite` | `PLC_FORCE_BUCK` 经 `common/plc` 提交 `USER_VOTER`；其他组透传可写 `vote` 叶子 |
| `batch` | `ops`（1..64）、可选 `track`、`forceWrite` | 事务批次写入，中途失败自动反序回滚已执行步骤 |
| `journal` / `clear_journal` / `restore_all` | `key` / `forceWrite` | 查看事务记录、按 key 或全量清除日志（彻底杜绝外部改写锁死）、恢复初始值 |
| `profiles` / `save_profile` / `get_profile` / `delete_profile` | `name`、`value`（JSON，上限 512 KiB） | Root 侧 JSON 配置持久化存储（用于同步 App 控件面板与自动化规则） |

## 开机只读槽位与驱动保护

支持 `/odm/etc`、`/vendor/etc`、`/my_product/etc`、`/system_ext/etc`、`/product/etc` 下的 `.xml`、`.cfg`、`.conf`、`.json`、`.txt` 文件，所有槽位统一采用私有命名空间挂载预检 + `pending`/`quarantine` 开机自动隔离保护（若未走到 `BOOT_COMPLETED`，下次启动自动隔离并保留原厂文件）。

| 命令 | 请求字段 | 说明 |
|---|---|---|
| `read_thermal` / `stage_thermal` / `clear_thermal` | `name`（`stock`/`active`/`staged`）或 `value`（XML） | 管理 `/odm/etc/temperature_profile/sys_thermal_control_config.xml`；首次未挂载暂存时自动记录本机原厂摘要 `thermal.origin` |
| `stage_cfg` / `clear_cfg` | `value`（base64） | 管理 `/odm/etc/charge.cfg` 覆盖 |
| `resources` / `read_resource` / `stage_resource` / `clear_resource` | `key`、`name`（`active`/`staged`）、`value`（base64）、`filter` | 枚举、在线读取原件/暂存件、暂存或清除任意扩展配置文件覆盖 |
| `stage_driver` | `value`（`stock`/`led`/`custom`） | 切换下次 `preinit` 驱动模式；内置 `led` 仅在已同步 `.705` 原厂匹配镜像时可用 |
| `stage_driver_file` | `value`（base64 EROFS）或 `path`、可选 `activate` | 直接导入自定义 EROFS 镜像，在私有命名空间检验 `oplus_chg_v2.ko` 的 ELF64 AArch64 与本机 `vermagic` 并自动生成清单 |
| `clear_quarantine` | `name`（`all`/`thermal`/`cfg`/`custom`/`res-<id>`） | 清除指定或全部槽位的开机隔离与残留 pending 标记 |
