# OnePlus Charge Vote Board

一加 Ace 6T（PLR110）及 ColorOS 充电硬件网关（KernelSU 模块）与独立 Jetpack Compose / Material Design 3 客户端（v1.0.0）。

## 设计分工

- **KSU 硬件网关底座（`gateway/` + `native/`，v1.0.0 / 协议 v4）**：只负责提供稳定、宽泛且安全的底层硬件读写与开机只读槽位 API，不含业务逻辑、不强制绑定单个固件版本号，支持常驻 NDJSON `serve` 管道以消除高频 `su` 冷启动开销。模块一次刷入后长期免重启演进。
- **Android 客户端（`android-app/`，v1.0.0）**：承担全部领域元数据、字段语义解析、热控可视化编辑、自定义“条件 → 动作”自动化规则、悬浮功率胶囊及高密度 MD3 可视化仪表盘。所有界面与策略更新只需覆盖安装 APK，无需重启设备。

## 安装与验收

1. 在 KernelSU 安装 `dist/charge-vote-board-gateway-1.0.0.zip` 并重启一次（模块 ID 沿用 `plr_screen_charge`）。首次安装默认保持原厂 `stock` 驱动，不私自修改系统行为；在 `.705` 基线设备上会自动同步内置去亮屏限流驱动镜像供 App 按需切换，在非 `.705` 或 OTA 后系统上自动平滑启用通用网关与自定义驱动/槽位能力。
2. 安装 `dist/charge-vote-board-1.0.0.apk`，打开「充电投票板」并在 KernelSU 为 `dev.chargeboard` 授予 root 权限。
3. 在「仪表盘」检查网关协议版本（P4）、净充入功率、USB 母线、转化率、SOC、双温、实时双轴功率/温升曲线与点击投票归因抽屉。
4. 在「控制」验证充电上限联动、慢充、旁路供电、协议/电荷泵开关、自动匹配范围的投票强控以及事务日志查看/清冲突锁。
5. 在「策略」查看驱动与各开机槽位状态（含自动隔离检测与一键解除）、切换驱动或导入自定义 `.erofs` 镜像、编辑热控预设（支持搜索场景与区间批量设档）以及在线编辑系统配置文件。
6. 在「工坊」配置自定义“条件 → 动作”规则（支持电量滞回、壳温滞回、定时慢充、协议匹配、亮/息屏与插线释放）、开启可拖动悬浮功率胶囊、编排多步宏以及使用面包屑硬件浏览器与日志/Dumpsys 阅读器。

```powershell
adb install -r dist/charge-vote-board-1.0.0.apk
adb shell am start -n dev.chargeboard/.BoardActivity
```

## 五大页面功能

| 页 | 核心功能 |
|---|---|
| 仪表盘 | 状态告警条、Hero Bento 功率/SOC/转化率、2×2 电池与母线电参、双轴交互趋势图（净功率+USB+壳温）、可点击功率归因投票行、固定快捷面板、亮/息屏对照与限时采样 |
| 控制 | 语义化充电上限与回充、慢充控制、旁路/MMI/OTG/CoolDown、2 列清晰协议与电荷泵开关矩阵、动态范围联动投票强控、事务日志查看与清冲突锁、释放并恢复全部 |
| 策略 | 开机槽位与隔离状态总览、原厂/`.705` LED/自定义 `.erofs` 一键导入切换、热控快速模板、可搜索场景与 1–21 级紧凑表格编辑器（含区间批量设档）、通用系统配置在线读写与只读覆盖 |
| 工坊 | 3 分段视图：① 自定义“条件 → 动作”自动化规则与可拖动悬浮胶囊；② 首页快捷控件排序与可视化多步事务宏编排器；③ 全量投票器检索、面包屑硬件/Settings/Prop/设备树浏览器、可筛选 `dmesg`/`logcat`/`dumpsys` 阅读器 |
| 档案 | 电量计健康 Bento 进度卡（循环/SOH/满充与设计容量比/双电芯/Type-C 双温与 ADC/故障码诊断）、42 格 UFCS 电流热力矩阵、结构化五元组表与本机设备树逐项校验 |

## 源码与构建

- `native/ctl/`：Go 实现的协议 v4 硬件网关（支持 `serve` NDJSON 管道与单次调用，向下兼容 v2/v3）。
- `native/main.go`：KernelSU `preinit` 驱动挂载与 `--inspect-custom` 镜像自检程序。
- `gateway/`：KernelSU 模块安装、开机槽位挂载与自动隔离（Quarantine）脚本。
- `android-app/`：Jetpack Compose + Material Design 3 独立应用（JDK 21 / Gradle 8.9 / Android SDK 34）。
- `reference/`：`.705` 原厂热控 XML 基线与 84 条 UFCS 曲线数据。

```powershell
python tools/build.py gateway
./tools/build-android.ps1 -Jdk $env:JAVA_HOME -Gradle $env:GRADLE_HOME -Sdk $env:ANDROID_HOME
```

详细接口规范、权限域与回滚语义见 [网关协议 v4](docs/protocol.md)。
