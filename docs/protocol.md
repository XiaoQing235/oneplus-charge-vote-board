# PLR110 充电网关协议 v1

目标固件 PLR110_16.0.5.705(CN01)。一次性进程，无后台采样器。客户端拥有 UI、预设和组合策略。网关拥有输入验证、固件适配和硬件原语。加入新的原语或支持新的固件仍需更新网关。

## 第一阶段证据

本次 ADB 离线。依据是 .705 设备树、内核模块、充电 HAL、系统 APK、旧会话实机权限与 .702 同平台公开源码。这里的“候选”需在连接后的设备上核实可用性。
- /odm/etc/charge.cfg 是 1067 字节二进制，开头 1d 1c 3b 7e。充电 HAL 含 /vendor/odm/etc/charge.cfg 路径字符串。内核有 oplus_ufcs_update_config，引用策略参数解析器。尚未证实该文件的完整序列化格式、签名要求、PPS 动态消费者及热加载触发路径。网关报告 charge.cfg 不受支持。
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

能力表只对有证据的写方向开放。禁止/暂停型组仅接受值 1，释放或恢复原状态有单独命令；新增电流组采用经核对的界限。FV_MAX / FV_MIN 的产品安全区间、部分芯片状态和专用工厂动作缺乏可验证的通用数值合同，按只读公布。protocol_type 的写函数调整上报字段；读取到的显示变化不能验收为协议重新握手。PLC、BCC、EIS、无线控制等会区分回读值与原请求语义，可读不可逆推出请求的条目列为不可事务写。
