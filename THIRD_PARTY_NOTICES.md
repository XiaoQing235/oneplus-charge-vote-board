# 第三方来源与许可

本项目的 Apache-2.0 授权仅覆盖项目有权许可的原创部分。以下材料及其随包副本保留原权利人的权利和适用条款。文件转换、重命名和打包不改变其许可。

## 一加 Ace 6T（PLR110）固件材料

| 仓库文件 | 来源及许可状态 |
| --- | --- |
| `gateway/preinit/driver.erofs` | 基于 PLR110_16.0.5.705(CN01) 的 Oplus 充电内核模块制作的修改镜像，涉及有线和 PPS 亮屏投票。模块包含 `license=GPL v2` 标记。确切授权范围须核对对应内核源码及文件声明。 |
| `reference/thermal-stock.xml` | 原厂热控配置，开机组件内另名为 `stock.xml`。尚未核实独立再分发许可。 |
| `reference/curves.json` | 从原厂设备树整理的两套 UFCS 参考数据。原始数据的再分发条件尚未核实。 |

这些材料未纳入项目主许可。发布含上述材料的源码包、APK 或开机组件前，应核实分发权及适用条款。对受 GPLv2 约束的二进制，还须按其要求处理与实际修改版本相对应的完整源码、修改及构建脚本。本声明本身不提供这些授权或源码。

## 软件依赖

- AndroidX（含 Jetpack Compose）、Kotlin 和 kotlinx.coroutines 沿用各自的 Apache-2.0 许可及上游声明。
- suqi8/coui 2.1.0 的 UI、偏好设置、图标、模糊及配套模块按上游声明使用 Apache-2.0。界面截图中的第三方图标等素材保留其原有权利。
- Go 运行时和 golang.org/x/sys v0.33.0 使用 BSD-3-Clause。两者的相同许可文本见 `licenses/Go-BSD.txt`。

使用 KernelSU 提供的模块管理接口不改变 KernelSU 自身的许可。
