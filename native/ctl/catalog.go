package main

import (
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
)

type rule struct {
	Format string `json:"format"`
	Min    int    `json:"min"`
	Max    int    `json:"max"`
	Note   string `json:"note"`
}
type resource struct {
	Key    string `json:"key"`
	Read   bool   `json:"read"`
	Mode   string `json:"mode,omitempty"`
	Write  *rule  `json:"write,omitempty"`
	Reason string `json:"reason,omitempty"`
}

var leaf = regexp.MustCompile("^[a-zA-Z0-9_.,:-]{1,80}$")
var nodes = map[string]rule{
	class + "wireless/rx_disable":         {"rx", 0, 1, "0/1,调用者；只允许保留当前 2 或 5"},
	class + "battery/mmi_charging_enable": {"int", 0, 1, "许可"},
	class + "battery/cool_down":           {"int", 0, 27, "档位"}, class + "battery/normal_cool_down": {"int", 0, 27, "档位"},
	class + "battery/slow_chg_en":                {"slow", 0, 100, "百分比1..100,功率1..100 W,使能0/1；读第四字段不写回"},
	class + "battery/rechg_soc":                  {"recharge", 0, 100, "使能,百分比；启用时上限99"},
	class + "common/chg_up_limit":                {"limit", 0, 100, "使能,上限,强制标志,回充,调用者；保留当前调用者"},
	class + "common/super_endurance_mode_status": {"int", 0, 1, "依赖 deep_support"},
	class + "usb/otg_switch":                     {"int", 0, 1, "电源角色请求"},
}
var blocked = map[string]string{
	class + "battery/bcc_current":  "读缓存与写入多个 BCC_VOTER 的路径不同，不能由该节点重建各组原票",
	class + "common/plc":           "写 switch=0|callname=… 或 switch=1|callname=…；status=N 不能恢复先前请求",
	class + "battery/eis_current":  "读 1/-1 为测量状态，不能回滚原始电流命令",
	class + "common/protocol_type": "写入只覆盖上报值，正常回读混有自动协议值",
}
var forceRules = map[string]rule{
	"FV_MAX":         {"int", 4080, 4130, "mV；仅允许降低当前有效值"},
	"FV_MIN":         {"int", 4080, 4130, "mV；仅允许降低当前有效值"},
	"PLC_FORCE_BUCK": {"int", 1, 1, "保持 buck 请求，释放以恢复仲裁"},
	"UFCS_CURR":      {"int", 1, 9100, "mA"}, "PPS_CURR": {"int", 1, 5000, "mA"}, "VOOC_CURR": {"int", 1, 9500, "mA"},
	"WIRED_FCC": {"int", 1, 4400, "mA；保守网关界限"}, "WIRED_ICL": {"int", 1, 3000, "mA；保守网关界限"}, "COOL_DOWN": {"int", 0, 27, "档位"},
}
var readers = map[string]string{
	"/sys/class/oplus_chg":    "adapter_power cpa_power device_power ui_power protocol_type plc slow_chg_en rechg_soc chg_up_limit mmi_charging_enable cool_down normal_cool_down bcc_current eis_current super_endurance_mode_status rx_disable otg_switch voocchg_ing ppschg_ing fast_chg_type fast_charge gauge_vbat normal_current_now battery_soh battery_fcc usb_status chg_path otg_online typec_cc_orientation usbtemp_volt_l usbtemp_volt_r authenticate battery_cc battery_rm battery_ui_cc battery_ui_soh charge_technology chip_soc design_capacity dual_cells_batt_health gauge_type wireless_mode wireless_type",
	"/sys/class/power_supply": "online present status type usb_type voltage_now voltage_max current_now current_max input_current_limit capacity temp health charge_counter charge_full charge_full_design technology",
	"/sys/class/oplus_mms":    "items data is_str_data item_id overwrite clean_overwrite",
	"/sys/class/typec":        "power_role data_role port_type preferred_role orientation power_operation_mode usb_power_delivery_revision accessory_mode",
}

func init() {
	for _, g := range strings.Fields("CHG_DISABLE CHG_SUSPEND WIRED_CHARGE_SUSPEND WIRED_CHARGING_DISABLE UFCS_DISABLE PPS_DISABLE VOOC_DISABLE PD_BOOST_DISABLE SC8547D_DISABLE:0 SC8547D_DISABLE:1") {
		forceRules[g] = rule{"int", 1, 1, "仅提交禁止/暂停请求"}
	}
}
func settingRule(k string) rule {
	if k == settingsKeys[1] {
		return rule{"int", 80, 100, "充电上限百分比"}
	}
	return rule{"int", 0, 1, "系统开关"}
}
func (d device) catalog() map[string]resource {
	out := map[string]resource{}
	add := func(k string) {
		r := resource{Key: k}
		actual := d.path(k)
		info, e := os.Lstat(actual)
		if e == nil && info.Mode().IsRegular() {
			r.Mode = strconv.FormatUint(uint64(info.Mode().Perm()), 8)
			r.Read = info.Mode().Perm()&0444 != 0
			if spec, ok := nodes[k]; ok && info.Mode().Perm()&0222 != 0 {
				r.Write = &spec
			}
		} else {
			r.Reason = "节点缺失、符号链接或不支持"
		}
		if why, ok := blocked[k]; ok {
			r.Reason = why
		}
		if strings.HasSuffix(k, "/overwrite") || strings.HasSuffix(k, "/clean_overwrite") {
			r.Reason = "共享 item_id 和厂商调试授权，未核实可控项"
		}
		out[k] = r
	}
	for prefix, fields := range readers {
		dirs, _ := os.ReadDir(d.path(prefix))
		for _, dir := range dirs {
			if !leaf.MatchString(dir.Name()) || dir.Name() == "." || dir.Name() == ".." {
				continue
			}
			for _, f := range strings.Fields(fields) {
				k := prefix + "/" + dir.Name() + "/" + f
				if _, e := os.Lstat(d.path(k)); e == nil {
					add(k)
				}
			}
		}
	}
	for k := range nodes {
		add(k)
	}
	for k := range blocked {
		add(k)
	}
	add("/proc/shell-temp")
	for _, f := range strings.Fields("current_protocol buck/ibus buck/vbus buck/ibat") {
		add("/proc/charger/" + f)
	}
	groups, _ := d.groups()
	for _, g := range groups {
		for _, f := range []string{"status", "force_active", "force_val"} {
			add(votesDir + "/" + g + "/" + f)
		}
	}
	for _, k := range settingsKeys {
		s := settingRule(k)
		out["setting:"+k] = resource{Key: "setting:" + k, Read: true, Write: &s}
	}
	for k := range dumpArgs {
		out[k] = resource{Key: k, Read: true}
	}
	return out
}

var dumpArgs = map[string][]string{"dump:thermal": {"activity", "service", "com.oplus.battery/.OplusBatteryService", "getCurThermalPolicy"}, "dump:battery": {"battery"}, "dump:temperature": {"activity", "service", "com.oplus.battery/.OplusBatteryService", "getThermalStatus"}}

func (d device) value(k string) (string, error) {
	if strings.HasPrefix(k, "setting:") {
		if v := d.setting(strings.TrimPrefix(k, "setting:")); v != nil {
			return *v, nil
		}
		return "", fault("unavailable", "系统设置缺失")
	}
	if a, ok := dumpArgs[k]; ok {
		return d.run("dumpsys", a...)
	}
	// Sysfs class directories legitimately link into /sys/devices. A leaf must stay inside that device directory.
	path := d.path(k)
	dir, e := filepath.EvalSymlinks(filepath.Dir(path))
	if e != nil {
		return "", e
	}
	full, e := filepath.EvalSymlinks(path)
	if e != nil {
		return "", e
	}
	if full != filepath.Join(dir, filepath.Base(path)) {
		return "", fault("invalid", "叶子重定向")
	}
	if strings.HasPrefix(k, "/sys/") {
		root, e := filepath.EvalSymlinks(d.path("/sys"))
		if e != nil {
			return "", e
		}
		rel, e := filepath.Rel(root, dir)
		if e != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
			return "", fault("invalid", "越过 sysfs")
		}
	}
	return smallRead(full, 65536)
}
func (d device) capabilities() object {
	names, _ := d.groups()
	resources := d.catalog()
	gs := map[string]object{}
	for _, g := range knownGroups {
		gs[g] = object{"present": false, "force": false, "release": false, "vote": false, "reason": "本次未枚举到该组"}
	}
	for _, g := range names {
		o := object{"present": true, "vote": false, "force": false, "release": false}
		if g == "PLC_FORCE_BUCK" && resources[class+"common/plc"].Mode != "" {
			mode, _ := strconv.ParseUint(resources[class+"common/plc"].Mode, 8, 32)
			_, e := d.current(plcVote)
			o["vote"] = mode&0222 != 0 && e == nil
			o["voteClient"] = "USER_VOTER"
			o["voteBounds"] = rule{"int", 0, 1, "0 撤销，1 提交"}
		}
		if r, ok := forceRules[g]; ok {
			available := true
			for _, name := range []string{"force_val", "force_active"} {
				leaf := resources[votesDir+"/"+g+"/"+name]
				mode, _ := strconv.ParseUint(leaf.Mode, 8, 32)
				available = available && leaf.Read && mode&0222 != 0
			}
			o["force"] = available
			o["release"] = available
			if !available {
				o["reason"] = "强制接口缺失或权限不足"
			}
			o["bounds"] = r
		} else {
			o["reason"] = "无已验证安全写范围或状态语义"
		}
		gs[g] = o
	}
	model, _ := d.run("getprop", "ro.product.model")
	build, _ := d.run("getprop", "ro.build.display.id")
	return object{"protocolVersion": 1, "gatewayVersion": "0.7.0", "model": model, "firmware": build, "matched": model == "PLR110" && build == fw, "resources": resources, "groups": gs, "commands": commands, "slots": object{"thermal.xml": "next_boot", "driver_mode": "next_preinit", "charge.cfg": "unsupported"}}
}
