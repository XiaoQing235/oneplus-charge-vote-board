# OnePlus Charge Vote Board

一加 Ace 6T（PLR110）及 ColorOS 充电投票板 v1.1.0，面向 ARM64 设备。

## 安装与验收

1. 安装 `dist/charge-vote-board-1.1.0.apk`，授予 Root 权限。监控、投票和规则使用 APK 内置网关，无需安装模块。协议规则按当前协议名或完整协议编号匹配，升级前请核对已有 UFCS 和 PPS 规则。
2. 需要开机驱动或只读挂载时，在「策略」安装或更新 KernelSU 开机组件并重启。旧版组件沿用原 ID，保留既有选择与预设。首次安装默认原厂。切换驱动后重启，通过当前 Build ID 核验。.705 补丁仅覆盖普通有线与 PPS 的亮屏投票，不解除 UFCS 限流。卸载前在「策略」卸载组件并重启，单独删除 APK 不会删除组件。
3. 在「仪表盘」检查网关协议版本（P4）、净充入功率、USB 母线、转化率、SOC、双温、实时双轴功率/温升曲线与点击投票归因抽屉。
4. 在「控制」验证充电上限联动、慢充、旁路供电、协议/电荷泵开关、自动匹配范围的投票强控以及事务日志查看/清冲突锁。
5. 在「策略」查看驱动与各开机槽位状态（含自动隔离检测与一键解除）、切换驱动或导入自定义 `.erofs` 镜像、编辑热控预设（支持搜索场景与区间批量设档）以及在线编辑系统配置文件。
6. 在「工坊」配置自定义“条件 → 动作”规则（支持电量滞回、壳温滞回、定时慢充、协议匹配、亮/息屏与插线释放）、开启可拖动悬浮功率胶囊、编排多步宏以及使用面包屑硬件浏览器与日志/Dumpsys 阅读器。

```powershell
adb install -r dist/charge-vote-board-1.1.0.apk
adb shell am start -n dev.chargeboard/.BoardActivity
```

## 五大页面功能

| 页 | 核心功能 |
|---|---|
| 仪表盘 | 状态告警条、Hero Bento 功率/SOC/转化率、可展开的电池与母线电参、双轴交互趋势图（净功率+USB+壳温）、可点击功率归因投票行、固定快捷面板、亮/息屏对照与限时采样 |
| 控制 | 语义化充电上限与回充、慢充控制、旁路/MMI/OTG/CoolDown、2 列清晰协议与电荷泵开关矩阵、动态范围联动投票强控、事务日志查看与清冲突锁、释放并恢复全部 |
| 策略 | 开机槽位与隔离状态总览、原厂/`.705` LED/自定义 `.erofs` 一键导入切换、热控快速模板、可搜索场景与 1–21 级紧凑表格编辑器（含区间批量设档）、通用系统配置在线读写与只读覆盖 |
| 工坊 | 3 分段视图：① 自定义“条件 → 动作”自动化规则与可拖动悬浮胶囊；② 首页快捷控件排序与可视化多步事务宏编排器；③ 全量投票器检索、面包屑硬件/Settings/Prop/设备树浏览器、可筛选 `dmesg`/`logcat`/`dumpsys` 阅读器 |
| 档案 | 电量计健康 Bento 进度卡（循环/SOH/满充与设计容量比/双电芯/Type-C 双温与 ADC/故障码诊断）、42 格 UFCS 电流热力矩阵、结构化五元组表与本机设备树逐项校验 |

## 源码与构建

- `native/ctl/`：Go 实现的协议 v4 硬件网关（APK 内置 `serve` NDJSON 管道，开机组件单独编译）。
- `native/main.go`：KernelSU `preinit` 驱动挂载与 `--inspect-custom` 镜像自检程序。
- `gateway/`：KernelSU 模块安装、开机槽位挂载与自动隔离（Quarantine）脚本。
- `android-app/`：Jetpack Compose + Material Design 3 独立应用（JDK 21 / Gradle 8.9 / Android SDK 34）。
- `reference/`：`.705` 原厂热控 XML 基线与 84 条 UFCS 曲线数据。

```powershell
./tools/build-android.ps1 -Jdk $env:JAVA_HOME -Gradle $env:GRADLE_HOME -Sdk $env:ANDROID_HOME
```

详细接口规范、权限域与回滚语义见 [网关协议 v4](docs/protocol.md)。
