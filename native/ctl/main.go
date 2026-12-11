// One invocation produces one JSON response. No service or polling loop.
package main

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"

	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

type object = map[string]any

const votesDir = "/proc/oplus-votable"
const class = "/sys/class/oplus_chg/"
const supply = "/sys/class/power_supply/"
const target = "/odm/etc/temperature_profile/sys_thermal_control_config.xml"
const fw = "PLR110_16.0.5.705(CN01)"
const packagedXML = "378bdb3aedd39817c0ae1c91880073eb3d137c95919593621eb41af84e25ffdc"

var watched = []string{"UFCS_CURR", "VOOC_CURR", "PPS_CURR", "WIRED_FCC", "WIRED_ICL", "COOL_DOWN"}
var knownGroups = strings.Fields("CHG_DISABLE CHG_SUSPEND COOL_DOWN CPA_REQ_LOCK FLASH_MODE FV_MAX FV_MIN GAUGE_SHUTDOWN_VOLTAGE GAUGE_TERM_VOLTAGE GAUGE_UPDATE OTG_DISABLE PD_BOOST_DISABLE PD_SVOOC PLC_FORCE_BUCK PPS_BOOT PPS_CURR PPS_DISABLE PPS_NOT_ALLOW SC8547D_DISABLE:0 SC8547D_DISABLE:1 TARGET_SHUTDOWN_VOLTAGE TARGET_TERM_VOLTAGE UFCS_BOOT UFCS_CURR UFCS_DISABLE UFCS_NOT_ALLOW VOOC_BOOT VOOC_CHG_AUTO_MODE VOOC_CURR VOOC_DISABLE VOOC_NOT_ALLOW VOOC_VAC2V2X_UVP WIRED_CHARGE_SUSPEND WIRED_CHARGING_DISABLE WIRED_FCC WIRED_ICL")
var settingsKeys = []string{"regular_charge_protection_switch_state", "regular_charge_protection_open_power_level", "smart_charge_protection_switch_state", "bypass_charge_state"}
var groupName = regexp.MustCompile("^[A-Za-z0-9_][A-Za-z0-9_.:+-]*$")
var effectiveRE = regexp.MustCompile("(?m)^\\S+: effective=(\\S+) type=(\\S+) v=(-?[0-9]+)")
var categoryRE = regexp.MustCompile("categoryName:\\s*([^\\s,]+)")
var gearRE = regexp.MustCompile("gearVal:\\s*(-?[0-9]+)")
var chargeRE = regexp.MustCompile("chargeVal:\\s*(-?[0-9]+)")

type device struct {
	base, module string
	run          func(string, ...string) (string, error)
}

func run(name string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	b, e := exec.CommandContext(ctx, "/system/bin/"+name, args...).CombinedOutput()
	if e != nil {
		return "", fmt.Errorf("%s: %w %s", name, e, strings.TrimSpace(string(b)))
	}
	return strings.TrimSpace(string(b)), nil
}
func (d device) path(p string) string {
	return filepath.Join(d.base, filepath.FromSlash(strings.TrimPrefix(p, "/")))
}
func (d device) read(p string) *string {
	b, e := os.ReadFile(d.path(p))
	if e != nil {
		return nil
	}
	s := strings.TrimSpace(string(b))
	return &s
}
func numeric(s *string) *int {
	if s == nil {
		return nil
	}
	n, e := strconv.Atoi(*s)
	if e != nil {
		return nil
	}
	return &n
}
func (d device) number(p string) *int { return numeric(d.read(p)) }
func (d device) groups() ([]string, error) {
	es, e := os.ReadDir(d.path(votesDir))
	if e != nil {
		return nil, e
	}
	names := []string{}
	for _, x := range es {
		if x.IsDir() && groupName.MatchString(x.Name()) {
			names = append(names, x.Name())
		}
	}
	return names, nil
}
func member(list []string, s string) bool {
	for _, v := range list {
		if v == s {
			return true
		}
	}
	return false
}
func (d device) group(g string, detail bool) object {
	p := votesDir + "/" + g + "/"
	s := d.read(p + "status")
	var eff any
	if s != nil {
		if m := effectiveRE.FindStringSubmatch(*s); m != nil {
			v, _ := strconv.Atoi(m[3])
			eff = object{"client": m[1], "type": m[2], "value": v}
		}
	}
	o := object{"effective": eff, "force_active": d.number(p + "force_active"), "force_val": d.number(p + "force_val")}
	if detail {
		o["status"] = s
	}
	return o
}
func (d device) setting(k string) *string {
	s, e := d.run("settings", "--user", "0", "get", "system", k)
	if e != nil || s == "null" || s == "" {
		return nil
	}
	return &s
}
func capture(r *regexp.Regexp, s string) *string {
	m := r.FindStringSubmatch(s)
	if m == nil {
		return nil
	}
	return &m[1]
}
func (d device) snapshot() object {
	start := time.Now()
	b := object{}
	u := object{}
	for _, n := range strings.Fields("voltage_now current_now capacity temp") {
		b[n] = d.number(supply + "battery/" + n)
	}
	b["status"] = d.read(supply + "battery/status")
	for _, n := range strings.Fields("online voltage_now current_now current_max") {
		u[n] = d.number(supply + "usb/" + n)
	}
	u["usb_type"] = d.read(supply + "usb/usb_type")
	control := object{}
	for _, p := range strings.Fields("usb/otg_switch battery/battery_notify_code common/chg_up_limit battery/mmi_charging_enable battery/slow_chg_en battery/cool_down common/plc common/protocol_type common/adapter_power common/cpa_power battery/voocchg_ing battery/ppschg_ing") {
		control[filepath.Base(p)] = d.read(class + p)
	}
	groups := object{}
	for _, g := range append(append([]string{}, watched...), "PLC_FORCE_BUCK") {
		groups[g] = d.group(g, false)
	}
	forced := object{}
	names, groupErr := d.groups()
	for _, g := range names {
		if a := d.number(votesDir + "/" + g + "/force_active"); a != nil && *a != 0 {
			forced[g] = d.number(votesDir + "/" + g + "/force_val")
		}
	}
	var id, hash, active *string
	note, e := os.ReadFile(d.path("/sys/module/oplus_chg_v2/notes/.note.gnu.build-id"))
	if e == nil && len(note) >= 36 && binary.LittleEndian.Uint32(note[4:8]) == 20 && string(note[12:16]) == "GNU\x00" {
		v := hex.EncodeToString(note[16:36])
		id = &v
	}
	if buf, e := os.ReadFile(d.path(target)); e == nil {
		v := fmt.Sprintf("%x", sha256.Sum256(buf))
		hash = &v
		if v == originalXML {
			x := "stock"
			active = &x
		} else {
			x := "custom"
			active = &x
		}
	}
	var readonly *bool
	if m := d.read("/proc/self/mountinfo"); m != nil {
		flag := false
		for _, l := range strings.Split(*m, "\n") {
			f := strings.Fields(l)
			if len(f) > 5 && f[4] == target {
				flag = member(strings.Split(f[5], ","), "ro")
			}
		}
		readonly = &flag
	}
	policy, _ := d.run("dumpsys", "activity", "service", "com.oplus.battery/.OplusBatteryService", "getCurThermalPolicy")
	conf := object{}
	for _, k := range settingsKeys {
		conf[k] = d.setting(k)
	}
	_, stagedErr := os.Stat(d.path(stateDir + "/boot/thermal.xml"))
	return object{"slots": d.slotStatus(), "ok": true, "time": start.UnixMilli(), "duration_ms": time.Since(start).Milliseconds(), "battery": b, "usb": u, "control": control, "settings": conf, "groups": groups, "forced": forced, "groups_readable": groupErr == nil, "shell_mC": d.number("/proc/shell-temp"), "driver_id": id, "xml_hash": hash, "active_preset": active, "staged_thermal": stagedErr == nil, "readonly_bind": readonly, "policy": object{"category": capture(categoryRE, policy), "gear": numeric(capture(gearRE, policy)), "charge": numeric(capture(chargeRE, policy))}}
}
