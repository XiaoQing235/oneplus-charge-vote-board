// Hardware gateway binary. Supports both one-shot JSON invocation and persistent NDJSON "serve" mode.
package main

import (
	"context"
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

const gatewayVersion = "1.4.0"
const votesDir = "/proc/oplus-votable"
const class = "/sys/class/oplus_chg/"
const supply = "/sys/class/power_supply/"
const target = "/odm/etc/temperature_profile/sys_thermal_control_config.xml"
const fw = "PLR110_16.0.5.705(CN01)"

var watched = []string{"UFCS_CURR", "VOOC_CURR", "PPS_CURR", "WIRED_FCC", "WIRED_ICL", "COOL_DOWN", "PLC_FORCE_BUCK"}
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
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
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
	o := object{
		"effective":    eff,
		"force_active": d.number(p + "force_active"),
		"force_val":    d.number(p + "force_val"),
		"can_vote":     d.canWrite(p+"vote") || (g == "PLC_FORCE_BUCK" && d.canWrite(class+"common/plc")),
	}
	if detail {
		o["status"] = s
	}
	return o
}

func (d device) votables(subset []string, detail bool) (any, error) {
	names, err := d.groups()
	if err != nil {
		return nil, err
	}
	if len(subset) > 0 {
		allowed := map[string]bool{}
		for _, n := range names {
			allowed[n] = true
		}
		filtered := make([]string, 0, len(subset))
		for _, s := range subset {
			if allowed[s] {
				filtered = append(filtered, s)
			}
		}
		names = filtered
	}
	out := object{}
	for _, g := range names {
		out[g] = d.group(g, detail)
	}
	return out, nil
}

func (d device) identity() (model, build string, matched bool) {
	model, modelErr := d.run("getprop", "ro.product.model")
	build, buildErr := d.run("getprop", "ro.build.display.id")
	if modelErr != nil {
		model = ""
	}
	if buildErr != nil {
		build = ""
	}
	return model, build, model == "PLR110" && build == fw
}

func capture(r *regexp.Regexp, s string) *string {
	m := r.FindStringSubmatch(s)
	if m == nil {
		return nil
	}
	return &m[1]
}

// snapshot retains full v2/v3 compatibility while optimizing settings reads into a single subprocess.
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
	for _, p := range strings.Fields("usb/otg_switch battery/battery_notify_code common/chg_up_limit battery/mmi_charging_enable battery/slow_chg_en battery/cool_down common/plc common/protocol_type common/adapter_power common/cpa_power common/device_power common/ui_power usb/usbtemp_volt_l usb/usbtemp_volt_r usb/typec_cc_orientation usb/usbtemp_l usb/usbtemp_r battery/voocchg_ing battery/ppschg_ing") {
		control[filepath.Base(p)] = d.read(class + p)
	}
	groups := map[string]object{}
	for _, g := range watched {
		groups[g] = d.group(g, false)
	}
	forced := object{}
	names, groupErr := d.groups()
	for _, g := range names {
		if group, ok := groups[g]; ok {
			if active, _ := group["force_active"].(*int); active != nil && *active != 0 {
				forced[g] = group["force_val"]
			}
		} else if a := d.number(votesDir + "/" + g + "/force_active"); a != nil && *a != 0 {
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
		v := digestBytes(buf)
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
	mounts := d.read("/proc/self/mountinfo")
	if mounts != nil {
		flag := false
		for _, l := range strings.Split(*mounts, "\n") {
			f := strings.Fields(l)
			if len(f) > 5 && f[4] == target {
				flag = member(strings.Split(f[5], ","), "ro")
			}
		}
		readonly = &flag
	}
	policy, _ := d.value("dump:thermal")
	conf := object{}
	if sysMap, err := d.listSettingsMap("system"); err == nil && len(sysMap) > 0 {
		for _, k := range settingsKeys {
			if value, ok := sysMap[k]; ok && value != "null" && value != "" {
				conf[k] = value
			} else {
				conf[k] = nil
			}
		}
	} else {
		for _, k := range settingsKeys {
			value, err := d.readSetting(k)
			if err != nil || value == "null" || value == "" {
				conf[k] = nil
			} else {
				conf[k] = value
			}
		}
	}
	slots := d.slotStatus(mounts)
	return object{
		"slots":           slots,
		"ok":              true,
		"time":            start.UnixMilli(),
		"duration_ms":     time.Since(start).Milliseconds(),
		"battery":         b,
		"usb":             u,
		"control":         control,
		"settings":        conf,
		"groups":          groups,
		"forced":          forced,
		"groups_readable": groupErr == nil,
		"shell_mC":        d.number("/proc/shell-temp"),
		"driver_id":       id,
		"xml_hash":        hash,
		"active_preset":   active,
		"staged_thermal":  slots["thermalStaged"],
		"readonly_bind":   readonly,
		"policy": object{
			"category": capture(categoryRE, policy),
			"gear":     numeric(capture(gearRE, policy)),
			"charge":   numeric(capture(chargeRE, policy)),
		},
	}
}
