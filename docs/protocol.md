# PLR110 充电网关协议 v3

固件 PLR110_16.0.5.705(CN01)，底座 0.9.0。独立 APK 通过 su 启动固定的 /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh COMMAND，从标准输入传入 UTF-8 JSON。参数不拼入 Shell。协议版本从 capabilities.protocolVersion（响应的 data 字段内）读取。

## 域和数据交换

所有请求最多 2 MiB。成功返回 {"ok":true,"data":...}，失败返回 {"ok":false,"code":"...","error":"..."} 并以非零状态退出。数值载荷用字符串传递。写操作要求机型、固件匹配并取得同一把排他锁。网关只在调用期间运行。

| 命令 | 请求字段 | 结果 |
|---|---|---|
| capabilities | {} | 机型、固件、协议、域、指令、当前存在的投票组及可选 suggested 范围 |
| list_dir | key | 直接子项，含 key、directory、Unix mode、read、write。key=settings 枚举已有充电设置键。按需下钻 |
| inspect | key | 单项能力与权限。读写标记主要来自文件模式，驱动回调、SELinux 和当前协议仍可拒绝 |
| read_batch | keys 数组 | 1..128 项。每项分别返回 value 或错误。普通节点文本读取上限 64 KiB |
| snapshot | {} | 电池及 USB、当前协议、热场景和档位、build-id、XML 摘要与只读挂载、强制票及槽位 |
| votable_detail | group | 完整 status，当前 effective、force_active 和 force_val |
| write_raw | key、value，可选 opaque | 对称读写时保存旧值、写后核对。命令型节点见下节。write 也是此原语的别名 |
| force / release | group，force 另传 value | 根据实际存在的组操作。force_val 为驱动 u32。建议电流、电压及热档范围只作为 App 元数据 |
| vote | group、value，可选 opaque | PLC_FORCE_BUCK 经 common/plc 的 buck 请求核对 USER_VOTER。其他组若实际导出可写 vote 叶子，直接透传该驱动 ABI。没有入口时返回 unsupported |
| batch | ops 数组 | 最多 64 个带 op 的可恢复动作。支持 write_raw、force、release 和 PLC vote。某一步失败时反序补偿已执行步骤 |
| journal / restore_all / release_all | {} | 查看记录、恢复网关触及的初始状态、释放在场组的调试强制。检查批量响应的 complete 和逐项 results |
| profiles / save_profile / get_profile / delete_profile | name，保存另传 value | 可选的 root 侧 JSON 存储。名称限 1..48 位字母、数字、下划线或短横线。单个 JSON 上限 256 KiB |

v2 兼容目录域为 /sys/class/oplus_chg、/sys/class/power_supply、/sys/class/oplus_mms、/sys/class/typec、/proc/oplus-votable、/proc/charger，另有 /proc/shell-temp。目录按实际内容枚举，可发现新 topic、新电源和新驱动属性。只允许常规文件和目录。拒绝路径穿越、非规范路径和向域外的符号链接。sysfs class 的第一层设备链接允许指向 /sys/devices 内的设备，后续层级不再跟随链接。

Settings 支持 system、global、secure，用户 0。setting:KEY 和 setting:system:KEY 共用同一事务记录，另两个命名空间使用 setting:global:KEY / setting:secure:KEY。包含 power、usb、charg、batt、thermal、temperature、cool_down、endurance、bypass、ufcs、vooc、pps_ 的配置键可按协议访问。支持恢复原来不存在的设置键。dump:battery、dump:thermal 与 dump:temperature 对应固定查询。新 dumpsys 服务和新的根域需要更新网关。

示例请求可直接作为 stdin 发送给命令 batch。示例值中的驱动调用者字段应取自本机当前读数。

```json
{"ops":[{"op":"write_raw","key":"setting:regular_charge_protection_open_power_level","value":"85"},{"op":"write_raw","key":"setting:regular_charge_protection_switch_state","value":"1"},{"op":"write_raw","key":"/sys/class/oplus_chg/common/chg_up_limit","value":"1,85,1,80,10"}]}
```

## 回滚语义

每次修改先持久化 Initial、Before、Target 和 Pending。写后回读并更新日志。恢复按修改顺序反向执行。检测到其他工具改值时保留记录并返回 conflict。进程在两字段 force 的中途退出时，restore_all 能辨认两种中间组合。跨开机只延续持久化 Settings 的快照。批次遇进程死亡时通过 journal 和 restore_all 恢复。

写入 publish、clean_overwrite 等命令接口，或 show 格式与 store 不对称的 plc、eis_current、bcc_current 时，可显式传 opaque=true。网关先记录可获得的原读数，再下发命令，并报告 accepted、observed、verified=false、restorable=false。缺少逆命令时保留人工处理记录。MMS 的 item_id 为共享选择器。覆盖须满足厂商原有认证和载荷格式。普通 vote、整组 force、写协议显示字段三者在固件里有不同作用。

invalid 表示参数或结构错误，unsupported 表示缺少操作入口，unavailable 表示节点、固件或权限不匹配，busy 表示写锁被占用，conflict 表示外部改写或中断状态不能判定，io 表示输入输出或回读失败，rollback 表示自动恢复失败。

## 开机槽位

| 命令 | 请求 | 时机与校验 |
|---|---|---|
| read_thermal | name=stock、active 或 staged | 读取包内基线、当前挂载或下次开机内容 |
| stage_thermal / clear_thermal | value 为完整 XML / {} | 最多 512 KiB，UTF-8，单根 XML。暂存前私有挂载测试，开机再次校验。同一固件原始摘要、SELinux 上下文与只读绑定继续生效 |
| stage_driver | value=stock、led 或 custom | /data 保存选择，受限 /metadata 标记供下一次 preinit 提前读取。校验原厂驱动和 EROFS 摘要 |
| stage_cfg / clear_cfg | value 为 base64 / {} | 原文件最多 256 KiB。下次开机独立启用或关闭 /odm/etc/charge.cfg 覆盖，核对归档原厂摘要。consumerVerified=false |
| resources | {} | 枚举 /odm/etc、/vendor/etc、/my_product/etc 下其余常规 .xml、.cfg、.conf，显示 staged、mounted、隔离摘要 |
| stage_resource / clear_resource | key 为枚举目标，暂存另传 base64 的 value | 单项最多 512 KiB。首次从未被覆盖的目标记录原始摘要。分别启用、停用或替换，XML 使用相同语法校验 |

配置保存在 /data/adb/plr_charge/boot。App 可添加包名、category、场景、任何热等级及配置节点。网关不校验 charge/speedChargeAdd 的业务区间。XML 语法通过不能证明 Horae 支持某个新标签。App 的“请求当前场景档位”只对当前场景和热等级查到的唯一显式 charge 发一次 cool_down。开机 XML 与 .ko 切换依然需要重启。尚未找到经实证可让电池服务重新解析 ODM XML 的运行时命令。

每个槽位使用私有命名空间验证原厂文件和只读 bind，再对系统命名空间绑定。绑定后核对摘要，失败尝试撤销。挂载前记录待验摘要。KernelSU 在 boot-completed.sh 中清除本次待验标记。如果未走到开机完成，下次启动隔离相同摘要并保留原厂文件。隔离无法判定故障的根因，也不能验证系统启动后才暴露的策略错误。禁用模块并重启可撤掉 systemless 覆盖；持久化设置应先执行 restore_all。KernelSU 钩子的定义见 [模块指南](https://kernelsu.org/guide/module.html)。

## 固件实证边界

.705 的 charge.cfg 有 1067 字节。充电 HAL 的 ChargeLogRegister 回调引用此文件，内核有 UFCS 更新函数。尚缺连接该文件与 UFCS/PPS 曲线更新器的证据。历史索引有 36 个投票组，原厂参考实现通常仅创建 status、force_val、force_active。新普通客户端票需要内核实际提供入口。底座不把 force 伪装成普通票。

PLR110 的电池 current_now 为 mA，充电时为负，电压为 µV，净充入功率为 −I × V / 10⁹ W。USB 两项为 µA 和 µV，乘积除以 10¹²。曲线库按 SOC 与壳温估计，USB 母线功率和电池净功率分别显示。

## v3 新增接口与兼容性

capabilities 返回 protocolVersion=3、compatibleProtocols=[2,3]。v2 命令、请求字段和事务格式继续可用。旧客户端若将版本号硬编码为 2，需要一起更新 APK。

| 命令 | 请求 | 返回或约束 |
|---|---|---|
| read_dt | key 为 /sys/firmware/devicetree/base/soc 内的实际属性 | 最多 64 KiB，可读的原始 hex、字节数，以及按 4 字节对齐时的大端 u32 数组。list_dir 可逐层枚举，禁止写设备树 |
| list_dir / read_batch / write_raw | /sys/module/oplus_chg_v2/parameters 下的叶子 | 根据节点模式和驱动行为读写，写前保存初始状态 |
| dmesg_charge | {} | 匹配 OPLUS_CHG、ufcs、vooc、pps、votable，最多 200 行和 32 KiB 的近期日志 |
| getprop | key 为充电、温控、电源相关属性，或 ro.hardware、ro.board.platform、ro.product.model、ro.boot.hardware | 只读，未匹配的属性拒绝 |
| list_dir | key=settings、settings:system、settings:global 或 settings:secure | 按命名空间枚举。恢复能区分原来不存在的键，以及不同命名空间的同名键 |
| read_batch | keys 包含 dump:power、dump:thermalservice、dump:thermal_config 等 | 固定的只读 dumpsys，延续 dump:battery、dump:thermal 和 dump:temperature |

### 自定义驱动

将 custom_driver.erofs 与 custom_driver.json 放入 /data/adb/plr_charge/boot。镜像根需要包含常规文件 oplus_chg_v2.ko。清单为 {"imageSha256":"64位小写十六进制","moduleSha256":"64位小写十六进制"}。两个摘要应来自准备安装的镜像和内核模块。App 的热控页可选择自定义 EROFS，也可用 stage_driver 提交 {"value":"custom"}。

暂存会核对镜像摘要，在私有命名空间测试只读 loop/EROFS 挂载、模块摘要、AArch64 ELF 和原厂 vermagic。验证通过后发布镜像选择。preinit 在 /data 解锁前工作，所以使用 /metadata 的内容寻址镜像副本。0.9.0 的内置 LED 镜像也在安装时复制到 /metadata，使用原有固定摘要进行校验，早期开机包仍小于 4 MiB。替换 /data 中的自定义镜像后，需要重新执行 stage_driver 以发布新版本。

preinit 在实际绑定前记录该自定义镜像的 pending 摘要。开机完成钩子清除标记。上次尝试未完成开机时，下次隔离相同摘要，保留原厂驱动。错误发生在只读 bind 前时，原厂驱动继续可见。驱动自身的运行正确性和自定义镜像来源需单独验收。配置文件的 pending 和 quarantine 仍按槽位独立处理。
