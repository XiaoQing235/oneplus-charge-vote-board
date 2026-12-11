# OnePlus Charge Vote Board

面向一加 Ace 6T（PLR110），固件 PLR110_16.0.5.705(CN01)。KernelSU 底座提供按需调用的 root 命令。独立控制台保存预设、读取诊断并组合原语。关闭面板即停止采样。手机上没有常驻守护进程。

## 安装与热更新

1. 使用支持 preinit 的 KernelSU 安装构建产物 `dist/charge-vote-board-gateway-0.7.0.zip`，重启一次。模块沿用 0.6.0 的 ID。首次安装初始化去亮屏票模式。已有外置驱动选择优先。来自 0.6.0 的已知热控预设按旧摘要迁移，启动时再次检查 XML。新安装默认使用原厂热控 XML。
2. 解压 `dist/charge-vote-board-client-0.7.0.zip`，在电脑通过 USB ADB 连接已授权 root 的目标手机，运行 `python deploy_client.py`。在源码目录也可直接运行 `python tools/deploy_client.py dist/client.html`。脚本在设备上核对 SHA-256 后原子替换单个 HTML。
3. 从 KernelSU 模块条目打开 WebUI。电脑直接打开 `dist/client.html` 可离线预览模拟设备。更新控制台时重复第 2 步并重新打开面板即可。
4. 在“网关能力”读取本机资源和每组边界。可先读取一项、将改动加入预设、保存、载入并按顺序执行。事务记录显示初始值和上一次请求。恢复遇到外部改写时逐项提示冲突。客户端和网关分别构建，客户端命令需兼容协议版本 1。

外置目录位于 `/data/adb/plr_charge/`。其中 `ui/client.html` 是可调用 root 接口的受信任控制台，仅部署自己审阅过的包。`profiles/` 保存动作组合，`boot/` 保存热控 XML 和驱动选择。卸载模块会移除早期驱动标记，保留用户的外置文件。对持久化 Settings 的改动应在卸载前用“恢复网关修改”还原。

## 何时生效

| 操作 | 生效时机 | 验收依据 |
|---|---|---|
| 面板更新、预设增删改 | 更新后重新打开或载入 | 能力版本和预设列表 |
| 节点、Settings、可写组的 force/release、PLC 用户票 | 当前启动立即请求 | 请求回读、投票 effective 与外部强制字段 |
| 暂存 XML 后请求当前档 | 查询普通应用场景和当前热等级，有显式 charge 字段时提交一次 cool_down | 事务结果与之后的有效票。场景变化后系统可重新决策 |
| 替换开机 XML | 下次开机、电池服务启动之前 | 挂载摘要、只读标记和服务报告的实际档位 |
| 切换去亮屏票驱动 | 下次 KernelSU preinit | 已加载模块的 build-id |
| 查看 UFCS 曲线 | 打开控制台即用 | 两个分支共 84 格。高亮由当前 SOC 和温度估算 |

接口、实际权限证据、错误处理、外部强制和恢复的区别见 [协议文档](docs/protocol.md)。

## 源码和构建

| 路径 | 内容 |
|---|---|
| `native/ctl/` | 自描述接口、路径和参数校验、事务、热控槽位 |
| `native/main.go`、`gateway/preinit/` | 驱动镜像预检和早期只读挂载 |
| `gateway/` | 安装、开机与卸载脚本及 WebUI 加载入口 |
| `client/` | 网关客户端、诊断、投票、UFCS 数据、预设编辑与离线模拟 |
| `reference/` | .705 热控基线，以 LF 存储。构建时恢复 OEM 换行并核对原厂摘要 |
| `tools/prepare_driver.py` | 用自行提取的精确原厂 .ko 离线复现亮屏票改动，校验输入和输出摘要 |
| `tools/` | 分包构建、工作树 BetterLeaks 扫描、控制台部署与浏览器验收 |

构建需要 Python、Go、BetterLeaks 和 go.mod 指定的依赖。浏览器用例面向装有 Edge 与 Python websockets 的 Windows 开发机。单独构建时可将 all 替换为 client 或 gateway。

```powershell
python tools/build.py all
python tools/verify_client.py
```

## 设备验收

在真实设备上先比较 capabilities 的机型、固件、资源权限和组名，再读 snapshot 的 build-id、热控摘要及挂载状态。在当前协议下对一个原值可恢复的项目做一次写入、回读、恢复，保留操作前后的 journal 与 status。测试热控时需要对齐同一次充电中的 SOC、温度、充电协议与场景。电池净充入功率与充电头输入功率分别记录。
