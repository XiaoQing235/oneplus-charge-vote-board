package dev.chargeboard.ui

enum class BoardPage(val title: String, val description: String = "", private val terms: String = "") {
    Overview("概览"),
    Controls("控制"),
    Tools("工具"),
    Archive("档案"),

    Path("供电路径", "线材识别、协议协商与旁路状态", "E-Marker 阻抗 温度 热敏 PLC 握手 降速"),
    Votes("功率归因", "查看限制电流的投票来源", "Voter 降速 投票器 仲裁"),
    Capture("会话与采样", "后台记录、充满提醒与定时导出", "充电完成通知 限时 台阶 自定义 通道 JSON"),
    Limit("上限与回充", "充电上限和恢复充电门限", "保护 rechg_soc chg_up_limit"),
    Slow("慢充", "目标功率和生效电量", "限速 slow_chg_en"),
    Supply("供电与温控", "旁路、充电开关、反向供电和温控档", "bypass PLC OTG MMI cool_down"),
    Protocol("协议与电荷泵", "管理快充协议与电荷泵开关", "PPS UFCS VOOC PD QC CP"),
    Force("电流与电压强控", "按投票组设置或释放强制值", "force FV FCC ICL"),
    Restore("恢复与事务日志", "撤销改动、释放强控或检查记录", "journal 安全 原厂"),
    Rules("自动化规则", "条件、动作、模拟运行与悬浮窗", "优先级 自动化守护 预演 胶囊"),
    Pins("快捷面板与宏", "管理概览上的控件和组合操作", "固定 仪表盘 事务"),
    Thermal("热控策略", "预设、场景温区与档位编辑", "XML 导入 导出 温控 模板"),
    Boot("启动与驱动", "开机组件与驱动镜像", "KernelSU EROFS 隔离"),
    Resources("配置资源", "扫描、编辑与管理资源槽位", "charge.cfg 挂载 导入"),
    Nodes("硬件浏览器", "节点、系统设置与自定义通道", "sysfs 属性 settings props 采样"),
    Groups("全部投票器", "查找投票组和仲裁明细", "votable 强制 固定"),
    Logs("系统诊断", "筛选系统日志与服务状态", "dmesg logcat dumpsys"),
    Replay("会话回放", "时间轴、异常事件与双会话对比", "记录 历史投票 协商 能量 回退"),
    Vendor("厂商充电历史", "读取系统已有的有线充电记录", "日志 CSV 厂商电池"),
    Trends("健康趋势", "电量计、系统值与每日变化", "SOC SOH UI FCC 循环 温度 容量"),
    Battery("电池与接口", "健康指标与硬件信息", "电量计 设计容量 电池健康"),
    Curves("充电曲线", "热力矩阵、离线编辑与预演", "UFCS PPS VOOC SuperVOOC 台阶 设备树 对照"),
    Compatibility("设备兼容性", "查看可读接口和导出适配报告", "ColorOS OxygenOS OTA 机型 固件 只读"),
    Settings("设置", "外观、采样、直控、桌面和通知", "刷新 磁贴 小组件 深色 主题 快捷模式"),
    Search("搜索");

    val needsVerifiedFirmware get() = when (this) {
        Limit, Slow, Supply, Protocol, Force, Restore, Thermal, Resources, Vendor, Battery, Trends, Pins -> true
        else -> false
    }

    fun matches(query: String): Boolean {
        val text = "$title $description $terms"
        return query.trim().split(Regex("\\s+")).all { text.contains(it, ignoreCase = true) }
    }

    companion object {
        val tabs = listOf(Overview, Controls, Tools, Archive)
        val destinations = entries.filter { it !in tabs && it != Search }
    }
}
