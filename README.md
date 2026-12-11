# OnePlus Charge Vote Board

一加 Ace 6T（PLR110）ColorOS 16.0.5.705(CN01) 的充电网关和独立 Android App。底座提供按需调用的协议 v2，Kotlin / Material 3 客户端负责诊断、策略、预设与面板。无后台采样服务。

## 安装与验收

1. 在支持 preinit 的 KernelSU 安装 dist/charge-vote-board-gateway-0.8.0.zip 并重启一次。旧模块 ID 沿用 plr_screen_charge。
2. 安装 dist/charge-vote-board-0.8.0.apk，启动“充电投票板”，在 KernelSU 为 dev.chargeboard 授予 root。USB ADB 已授权时可在项目根运行下面两条命令。
3. 诊断页检查固件、驱动 build-id、挂载摘要、壳温场景和实际票。控制页用当前可接受的上限做一次写入，在工坊查看驱动五字段和两个 regular_charge_protection 设置；执行恢复后再核对原值。
4. 在工坊选一个设备实际导出的节点或投票组，添加到面板，调整并保存为宏。关闭 App 后重新打开验证控件与排序。在相同包名和签名下覆盖安装新 APK，模块与设备均无须重启。
5. 对热控预设分别验收当前请求和开机基线。当前档请求观察 cool_down 和 effective。开机配置在下次正常重启后检查 XML 摘要和实际场景档。手机在高 SOC 时的净充入功率不能代表低 SOC 的峰值。

```powershell
adb install -r dist/charge-vote-board-0.8.0.apk
adb shell am start -n dev.chargeboard/.BoardActivity
```

## 功能

| 页 | 可用操作 |
|---|---|
| 诊断 | 净功率、趋势、母线读数、场景与热档、有效票、强制告警、限时采样与文件导出 |
| 控制 | 上限驱动与 Settings 联动、回充、慢充、协议和充电泵禁用、旁路 PLC 用户票、MMI、OTG、浮充电压和电流 |
| 热控 | 从原厂或当前文件创建预设，复制、删除、编辑场景和温区，暂存开机配置、立即请求当前档，管理独立配置槽 |
| 工坊 | 按实际目录浏览 sysfs/proc/Settings 和全部投票组，读写测试，自建开关、滑块、宏，排序及删除 |
| 档案 | 电量计健康记录、容量、双电芯、接口遥测、故障位翻译、原厂和第三方各 42 条 UFCS 曲线 |

## 源码与构建

android-app/ 是独立应用，native/ctl/ 实现协议和事务，native/main.go 与 gateway/preinit/ 管理驱动，gateway/ 提供安装与挂载。reference/ 保存 .705 热控基线。client/ 保留历史 WebUI 源码和复用的曲线数据。KernelSU 的内嵌页只显示健康状态。

使用 Python、Go 和 BetterLeaks 构建底座。App 使用 JDK 21、Gradle 8.9、Android SDK 34 和 build-tools 34.0.0。向脚本传入本机目录，无需提交 local.properties。可选环境变量 BOARD_MAVEN_CACHE 指向本机 Maven 布局的依赖镜像。Android 构建生成可安装的开发签名 APK，后续覆盖安装需沿用同一签名。构建脚本执行 BetterLeaks 工作树脱敏扫描。

```powershell
python tools/build.py gateway
./tools/build-android.ps1 -Jdk $env:JAVA_HOME -Gradle $env:GRADLE_HOME -Sdk $env:ANDROID_HOME
```

参数、写入回执、权限边界和开机恢复详见 [网关协议](docs/protocol.md)。
