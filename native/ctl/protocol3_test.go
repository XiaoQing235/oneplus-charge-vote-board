package main

import (
	"os"
	"strings"
	"testing"
)

func TestDeviceTreeBinaryAndBoundaries(t *testing.T) {
	d := fixture(t)
	k := dtRoot + "/oplus,ufcs_charge/oplus,temp_range"
	if e := atomicFile(d.path(k), []byte{0, 0, 0, 10, 0, 1, 0, 0}); e != nil {
		t.Fatal(e)
	}
	r, e := d.api("read_dt", request{Key: k})
	if e != nil {
		t.Fatal(e)
	}
	o := r.(object)
	a := o["u32"].([]uint32)
	if a[1] != 65536 || o["hex"] != "0000000a00010000" {
		t.Fatal(o)
	}
	if _, e = d.api("write_raw", request{Key: k, Value: "17"}); e == nil {
		t.Fatal("device tree write")
	}
	if _, e = d.api("read_dt", request{Key: dtRoot + "/../outside"}); e == nil {
		t.Fatal("traversal")
	}
	k = paramRoot + "/debug"
	if e = atomicFile(d.path(k), []byte("1")); e != nil {
		t.Fatal(e)
	}
	if _, e = d.api("write_raw", request{Key: k, Value: "2"}); e != nil {
		t.Fatal(e)
	}
	out, e := d.restore(false)
	if e != nil || out.(object)["complete"] != true {
		t.Fatal(out, e)
	}
}

func TestSnapshotForceAndSlots(t *testing.T) {
	d := fixture(t)
	for _, group := range []string{"UFCS_CURR", "CHG_DISABLE"} {
		if err := d.put(votesDir+"/"+group+"/force_active", "1"); err != nil {
			t.Fatal(err)
		}
	}
	if err := atomicFile(d.path(stateDir+"/boot/thermal.xml"), []byte("<custom/>")); err != nil {
		t.Fatal(err)
	}
	if err := atomicFile(d.path("/proc/self/mountinfo"), []byte("1 0 8:1 / "+target+" ro\n2 0 8:1 / /odm/etc/charge.cfg ro")); err != nil {
		t.Fatal(err)
	}
	s := d.snapshot()
	forced := s["forced"].(object)
	if len(forced) != 2 || *forced["UFCS_CURR"].(*int) != 7 || *forced["CHG_DISABLE"].(*int) != 7 {
		t.Fatal(forced)
	}
	slots := s["slots"].(object)
	if slots["thermalStaged"] != true || s["staged_thermal"] != true || slots["cfgMounted"] != true || !*s["readonly_bind"].(*bool) {
		t.Fatal(s)
	}
}
func simulateSettings(d *device) map[string]string {
	old := d.run
	values := map[string]string{}
	d.run = func(n string, a ...string) (string, error) {
		if n != "settings" {
			return old(n, a...)
		}
		k := a[3] + ":" + a[4]
		switch a[2] {
		case "put":
			values[k] = a[5]
		case "get":
			if v, ok := values[k]; ok {
				return v, nil
			}
			return "null", nil
		case "delete":
			delete(values, k)
		}
		return "", nil
	}
	return values
}

func TestSettingNamespacesAndV2Alias(t *testing.T) {
	d := fixture(t)
	values := simulateSettings(&d)
	for _, key := range []string{"setting:system:usb_charge_mode", "setting:global:usb_charge_mode", "setting:secure:usb_charge_mode", "setting:usb_charge_mode"} {
		if _, e := d.api("write_raw", request{Key: key, Value: "1"}); e != nil {
			t.Fatal(e)
		}
	}
	j, _ := d.book()
	if len(j.Entries) != 3 || len(values) != 3 {
		t.Fatal(j)
	}
	if _, e := d.api("write_raw", request{Key: "setting:secure:unrelated", Value: "1"}); e != nil {
		t.Fatal("v4 gateway must allow general setting keys:", e)
	}
	if _, e := d.api("write_raw", request{Key: "setting:badns:key", Value: "1"}); e == nil {
		t.Fatal("invalid namespace allowed")
	}
	if _, e := d.restore(false); e != nil || len(values) != 0 {
		t.Fatal(e, values)
	}
}
func TestFilteredLogAndResources(t *testing.T) {
	d := fixture(t)
	d.run = func(n string, a ...string) (string, error) {
		return strings.Repeat("noise\nUFCS charging\n", 5000), nil
	}
	r, e := d.diagnostic("dmesg_charge", request{})
	s := r.(string)
	if e != nil || len(s) > 32768 || strings.Contains(s, "noise") || len(strings.Split(s, "\n")) != 200 {
		t.Fatal("log bound")
	}
	for _, root := range overlayRoots {
		k := root + "/example.conf"
		if e := atomicFile(d.path(k), []byte("x")); e != nil {
			t.Fatal(e)
		}
		if _, e := d.resourcePath(k); e != nil {
			t.Fatal(e)
		}
	}
	if e := d.driverMode("custom"); e == nil {
		t.Fatal("missing custom driver accepted")
	}
	if _, e := os.Stat(d.path(modeMirror)); !os.IsNotExist(e) {
		t.Fatal("selector was published")
	}
}
