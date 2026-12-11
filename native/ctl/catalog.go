package main

import (
	"path/filepath"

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

var forceRules = map[string]rule{
	"FV_MAX":         {"int", 4080, 4130, "mV；仅允许降低当前有效值"},
	"FV_MIN":         {"int", 4080, 4130, "mV；仅允许降低当前有效值"},
	"PLC_FORCE_BUCK": {"int", 1, 1, "保持 buck 请求，释放以恢复仲裁"},
	"UFCS_CURR":      {"int", 1, 9100, "mA"}, "PPS_CURR": {"int", 1, 5000, "mA"}, "VOOC_CURR": {"int", 1, 9500, "mA"},
	"WIRED_FCC": {"int", 1, 4400, "mA；保守网关界限"}, "WIRED_ICL": {"int", 1, 3000, "mA；保守网关界限"}, "COOL_DOWN": {"int", 0, 27, "档位"},
}

func init() {
	for _, g := range strings.Fields("CHG_DISABLE CHG_SUSPEND WIRED_CHARGE_SUSPEND WIRED_CHARGING_DISABLE UFCS_DISABLE PPS_DISABLE VOOC_DISABLE PD_BOOST_DISABLE SC8547D_DISABLE:0 SC8547D_DISABLE:1") {
		forceRules[g] = rule{"int", 1, 1, "仅提交禁止/暂停请求"}
	}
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
	groups, _ := d.groups()
	gs := object{}
	for _, g := range groups {
		_, _, val := d.resolve(votesDir + "/" + g + "/force_val")
		_, _, active := d.resolve(votesDir + "/" + g + "/force_active")
		r := object{"force": val == nil && active == nil, "release": val == nil && active == nil, "vote": d.canWrite(votesDir+"/"+g+"/vote") || g == "PLC_FORCE_BUCK" && d.canWrite(class+"common/plc")}
		if hint, ok := forceRules[g]; ok {
			r["suggested"] = hint
		}
		gs[g] = r
	}
	m, _ := d.run("getprop", "ro.product.model")
	f, _ := d.run("getprop", "ro.build.display.id")
	return object{"gatewayVersion": "0.8.0", "protocolVersion": 2, "matched": m == "PLR110" && f == fw, "model": m, "firmware": f, "domains": domains, "groups": gs, "commands": commands, "slots": object{"thermal.xml": "next_boot", "driver_mode": "next_preinit", "charge.cfg": "experimental_mount_only", "resources": "temperature_profile_xml_cfg"}}
}
