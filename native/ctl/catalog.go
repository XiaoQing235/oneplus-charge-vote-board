package main

import (
	"path/filepath"
	"strings"
)

// Legacy dumpsys aliases retained for v2/v3 compatibility.
// Protocol v4 clients can also invoke the generic "dumpsys" command directly.
var dumpArgs = map[string][]string{
	"dump:power":          {"power"},
	"dump:thermalservice": {"thermalservice"},
	"dump:thermal_config": {"activity", "service", "com.oplus.battery/.OplusBatteryService", "getThermalConfig"},
	"dump:thermal":        {"activity", "service", "com.oplus.battery/.OplusBatteryService", "getCurThermalPolicy"},
	"dump:battery":        {"battery"},
	"dump:temperature":    {"activity", "service", "com.oplus.battery/.OplusBatteryService", "getThermalStatus"},
}

func (d device) value(k string) (string, error) {
	if strings.HasPrefix(k, "setting:") {
		v, e := d.settingState(strings.TrimPrefix(k, "setting:"))
		if e != nil {
			return "", e
		}
		if v == absentSetting {
			return "", fault("unavailable", "设置缺失")
		}
		return v, nil
	}
	if p, ok := strings.CutPrefix(k, "prop:"); ok {
		if !propName.MatchString(p) {
			return "", fault("invalid", "属性名无效")
		}
		return d.run("getprop", p)
	}
	if a, ok := dumpArgs[k]; ok {
		return d.run("dumpsys", a...)
	}
	resolved, st, e := d.resolve(k)
	if e != nil {
		return "", e
	}
	if st.IsDir() {
		return "", fault("invalid", "目标是目录")
	}
	// Ensure resolved leaf file stays within its allowed open root.
	for _, root := range openRoots {
		if strings.HasPrefix(k, root+"/") {
			rootReal, err := filepath.EvalSymlinks(d.path(root))
			if err != nil {
				rootReal = d.path(root)
			}
			full, err := filepath.EvalSymlinks(resolved)
			if err != nil {
				return "", err
			}
			if !insideBase(rootReal, full) {
				return "", fault("invalid", "路径越出设备域")
			}
			return smallRead(full, 65536)
		}
	}
	return "", fault("invalid", "路径越出设备域")
}

func (d device) capabilities() object {
	groups, _ := d.groups()
	gs := object{}
	for _, g := range groups {
		_, _, val := d.resolve(votesDir + "/" + g + "/force_val")
		_, _, active := d.resolve(votesDir + "/" + g + "/force_active")
		gs[g] = object{
			"force":   val == nil && active == nil,
			"release": val == nil && active == nil,
			"vote":    d.canWrite(votesDir+"/"+g+"/vote") || g == "PLC_FORCE_BUCK" && d.canWrite(class+"common/plc"),
		}
	}
	m, f, matched := d.identity()
	available := commands
	if !matched {
		available = observations
		for _, g := range groups {
			gs[g] = object{"force": false, "release": false, "vote": false}
		}
	}
	kernel := d.read("/proc/version")
	return object{
		"gatewayVersion":      gatewayVersion,
		"protocolVersion":     4,
		"compatibleProtocols": []int{2, 3, 4},
		"matched":             matched,
		"model":               m,
		"firmware":            f,
		"kernel":              kernel,
		"domains":             domains,
		"openRoots":           openRoots,
		"overlayRoots":        overlayRoots,
		"groups":              gs,
		"commands":            available,
		"interfaces":          d.interfaces(),
		"readOnly":            !matched,
		"persistentServe":     true,
		"slots": object{
			"thermal.xml": "next_boot",
			"driver_mode": "next_preinit",
			"charge.cfg":  "experimental_mount_only",
			"resources":   "etc_xml_cfg_conf_json_txt",
			"driverModes": []string{"stock", "led", "custom"},
		},
	}
}
