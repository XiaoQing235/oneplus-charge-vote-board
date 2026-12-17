package main

import "strings"

// Keep new operations disabled on unverified firmware until explicitly reviewed.
// dumpsys accepts arbitrary service arguments, including state-changing ones.
var observations = strings.Fields("capabilities snapshot votables votable_detail journal profiles get_profile read_dt charge_curves read_batch inspect list_dir read_resource resources read_thermal getprop log dmesg_charge")

func observationCommand(cmd string) bool { return member(observations, cmd) }

// Only fixed feature names and availability are exported. No values, directory
// listings, system properties or logs from the device are copied into the probe.
func (d device) interfaces() map[string]bool {
	paths := map[string]string{
		"battery_current": supply + "battery/current_now",
		"battery_voltage": supply + "battery/voltage_now",
		"usb_current":     supply + "usb/current_now",
		"usb_voltage":     supply + "usb/voltage_now",
		"shell_temp":      "/proc/shell-temp",
		"protocol":        class + "common/protocol_type",
		"fast_class":      class + "battery/ppschg_ing",
		"limit":           class + "common/chg_up_limit",
		"slow":            class + "battery/slow_chg_en",
		"plc":             class + "common/plc",
		"cool_down":       class + "battery/cool_down",
		"mmi":             class + "battery/mmi_charging_enable",
		"recharge":        class + "battery/rechg_soc",
		"thermal_xml":     target,
	}
	result := map[string]bool{}
	for name, path := range paths {
		value := d.read(path)
		result[name] = value != nil && *value != ""
	}
	return result
}
