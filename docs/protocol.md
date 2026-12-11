# PLR110 充电网关协议 v1

目标固件 PLR110_16.0.5.705(CN01)。一次性进程，无后台采样器。客户端拥有 UI、预设和组合策略。网关拥有输入验证、固件适配和硬件原语。加入新的原语或支持新的固件仍需更新网关。

## 第一阶段证据

本次 ADB 离线。依据是 .705 设备树、内核模块、充电 HAL、系统 APK、旧会话实机权限与 .702 同平台公开源码。这里的“候选”需在连接后的设备上核实可用性。
- /odm/etc/charge.cfg 是 1067 字节二进制，开头 1d 1c 3b 7e。充电 HAL 内 0x4f53c 的路径引用位于 ChargeLogRegister 回调。内核有 oplus_ufcs_update_config，引用策略参数解析器。同平台公开源码 config/dynamic_cfg/oplus_ufcs_cfg.h 把 UFCS 调试配置注册给 oplus_cfg。文件布局、签名要求、从文件到内核策略的传递路径及独立 PPS 消费者仍待核实。网关报告 charge.cfg 不受支持。
- 历史 CPA topic 的 overwrite 为 0644，clean_overwrite 为 0200，item_id 为 0644。参考驱动先选 item_id，overwrite 显示 None 或带类型的覆盖值，写入调用厂商调试授权处理；clean 清除选中项。无经授权验证的字段和写入事务，暴露枚举与只读信息，不开放通配覆盖。
- plc 读为 status=N，参考写格式 switch=0|callname=… / switch=1|callname=… 或 buck=N。实际状态可能由保留会话或其他控制者决定，不能从 status 逆推出原始请求。rechg_soc 读写均为 enable,soc，百分比 0..100，启用时禁止 100。两个节点在本次均没有实时 Unix 模式或 SELinux 写入验证。
- 电池服务的 getThermalConfig/getCurThermalPolicy 是查询。未找到确认能重新解析 ODM XML 的公开命令。即时控制使用独立的 cool_down、慢充或当前组票请求，原厂可能重新投票。没有常驻控制循环。开机 XML 在下一次服务启动前绑定；切换内核驱动由下一次 preinit 应用。

## CLI 与能力发现

入口为模块 bin/gateway.sh COMMAND，参数从标准输入读取一个 UTF-8 JSON 对象，最大 512 KiB。固定调用此脚本，通过 stdin 传用户数据。成功输出 {"ok":true,"data":…}，失败输出 {"ok":false,"code":"…","error":"…"} 并用非零状态退出。只读请求无需取得写锁。
- capabilities {} 返回 protocolVersion、gatewayVersion、当前机型/固件、命令、读路径、节点访问权限、参数边界、投票组与不可用原因。枚举以本次运行的设备为准。
- read_batch {"keys":["/proc/shell-temp","setting:bypass_charge_state","dump:thermal"]} 一次最多 128 项。各项单独报告值或错误。只能查询公开目录中枚举出的设备叶子、指定 Settings.System 键和固定 dumpsys。禁止 ..、任意命令、设备调试寄存器及设备序列号读取。
- inspect {"key":"…"} 返回此资源的能力描述。snapshot {} 返回电池、协议、预设/挂载状态与有效票。votable_detail {"group":"UFCS_CURR"} 返回原始 status 与强制字段。
- write {"key":"…","value":"…"} 写有对称回读的节点或设置，数值为严格十进制字符串；具体格式见 capabilities。force {"group":"…","value":"…"} 写整组强制值并启用。release {"group":"…"} 仅撤销指定组强制。这里的 force 不等同于内核客户端 vote()；无用户态逐客户端入口时 vote 返回 unsupported。
- journal {} 查询本次启动内网关持有的初始值与最后提交值。restore_all {} 恢复网关触碰过的项目。release_all {} 释放可写组中当前启用的强制。批量操作逐项回报。恢复前对比最后值，外部改写导致 conflict，保留记录，不用陈旧值覆盖其他来源。
- profiles {} / save_profile {"name":"…","value":"…"} / delete_profile {"name":"…"} / get_profile {"name":"…"} 管理持久化 JSON 配置。名称限 ASCII 字母数字、下划线和短横线。预设由客户端定义并展开成受校验的原语。
- stage_thermal {"value":"完整 XML"} 校验后原子暂存 boot/thermal.xml。clear_thermal {} 删除槽位，下次开机取原厂。stage_driver {"value":"stock 或 led"} 同步开机模式；早期开机无法依赖 /data，使用单独的受限模式标记。缺失或无效时使用 stock。
- 即时命令的成功表示原语已回读，实际功率看当前协议与有效票。实时策略可由客户端在打开时或用户动作时发出。关闭客户端时不持续重申用户请求。

## 事务、启动和故障

写入使用统一排他锁。第一次改动时先写初始快照，随后写硬件、核对回读和更新事务状态。失败时尝试撤销。进程中断后保留未完成记录。运行时快照与 boot_id 绑定。外部配置位于 /data/adb/plr_charge，文件原子重命名。启动前校验 XML 根节点、元素结构、允许改变的充电字段、值域和精确原厂摘要；准备带厂商安全上下文的只读副本，隔离挂载自检，再绑定全局文件。槽位校验失败时保留 OEM 文件，由系统继续启动。内核副本复用原厂驱动摘要和 EROFS 镜像摘要。无法承诺任何硬件条件下绝无启动故障。

错误码 invalid 表示参数或格式不合法，unsupported 表示接口缺少可用合同，unavailable 表示节点或设备不匹配，busy 表示另一事务在运行，conflict 表示外部改写或未完成事务，io 表示读写或回读失败，rollback 表示恢复失败。客户端应显示失败原因并允许查看 journal。

## 电压、禁充与协议门限

以下数值是网关接受的请求范围。当前硬件状态、温区和协议会进一步限制结果。调试 force 在生效期间占据整组仲裁结果，原厂策略后续仍可能变化，应通过 release 交还这一组。

| 组 | 接受的 force 值 | 单位和条件 |
|---|---|---|
| UFCS_CURR / VOOC_CURR / PPS_CURR | 1..9100 / 1..9500 / 1..5000 | 各协议电流档，mA |
| WIRED_FCC / WIRED_ICL | 1..4400 / 1..3000 | 分别为电池充电电流和输入电流，mA |
| COOL_DOWN | 0..27 | 原厂档位 |
| FV_MAX / FV_MIN | 4080..4130 | mV，另要求目标不高于写入前的 effective。范围取自 .705 设备树的 sw-fv-mv 和 fv-mv 表。后续温区变化时仍需重新观察 |
| CHG_DISABLE / CHG_SUSPEND / WIRED_CHARGE_SUSPEND / WIRED_CHARGING_DISABLE / UFCS_DISABLE / PPS_DISABLE / VOOC_DISABLE / PD_BOOST_DISABLE / SC8547D_DISABLE:0 / SC8547D_DISABLE:1 | 1 | 请求禁止或暂停，release 交还仲裁 |
| PLC_FORCE_BUCK | 1 | 整组 force。单独的 vote 接受 0 或 1，经 common/plc 写 buck=N，从 status 的 USER_VOTER 核对并支持恢复 |

已采集索引有 36 个组。所有在场组提供原始 status、force_active 和 force_val。没有独立客户端写入口的组不能指定客户端名。硬件或 SELinux 仍可能拒绝某次操作。

| 节点 | 可提交的值或降级条件 |
|---|---|
| slow_chg_en | 百分比 1..100、瓦数 1..100、使能 0/1。原始三字段无法由 store 接受（如 0,0,0）时拒绝开启事务 |
| rechg_soc / chg_up_limit | 前者为使能,百分比。后者为使能,上限,强制标志,回充,调用者。保留当前调用者 |
| cool_down / normal_cool_down | 十进制 0..27 |
| mmi_charging_enable / otg_switch / super_endurance_mode_status | 0/1。缺少驱动支持、权限或可回读原值时报告失败 |
| wireless/rx_disable | 适配支持的无线 topic，以“标志,原调用者”请求，调用者 2 或 5。驱动 store 格式为 disable=Ncallname=C，show 格式为 callname=C:N |
| common/plc | status=N 可读。buck 使用上表的专用用户票。switch 方向缺少可恢复原始请求 |
| bcc_current / eis_current | 前者以 0.1 A 下发多个依赖协议的 BCC 票，show 读取独立缓存。后者返回测量状态。两者均只读 |
| protocol_type / MMS overwrite 与 clean_overwrite | 可查询发现结果。前者写函数改变上报字段，后者涉及选中 item 和厂商调试授权 |
| Settings.System | regular_charge_protection_switch_state、smart_charge_protection_switch_state、bypass_charge_state 接受 0/1。regular_charge_protection_open_power_level 接受 80..100。仅对有原始值的键建立事务 |

正常 vote 的命令示例为 `vote {"group":"PLC_FORCE_BUCK","value":"1"}`。撤销这张票可传 "0"。批量恢复按写入顺序反向处理。跨启动保留持久化 Settings 的恢复记录，丢弃上一启动的易失内核快照。release_all 会释放其他工具启用且在白名单内的组，restore_all 只处理网关建立快照的项目。两者都需检查返回的 complete 以及逐项 results。

XML 槽只允许在 .705 原始结构的 default/common_config 第 1..7 级改变 charge 与 speedChargeAdd。第 5..7 级禁止显式设置 charge=0，第 7 级另有限幅。任何其他场景、热保护和高温段的修改均拒绝。可添加任意数量符合该合同的客户端预设。预设组合遇错停止，已完成步骤保留在 journal。

安装阶段对照原厂驱动、安全标签和 EROFS 摘要。外置热控 XML 在每次开机重新解析，通过私有挂载命名空间测试、原厂目标摘要和 vendor_configs_file 上下文检查后绑定。开机早期从 /metadata/plr_charge.driver_mode 读取受限镜像标记，App 通过 stage_driver 更新并同步。独立客户端不要直接编辑标记文件。
