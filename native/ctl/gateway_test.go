package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func fixture(t *testing.T) device {
	t.Helper()
	d := device{t.TempDir(), t.TempDir(), func(n string, a ...string) (string, error) {
		switch n {
		case "getprop":
			if a[0] == "ro.product.model" {
				return "PLR110", nil
			}
			return fw, nil
		case "settings":
			return "0", nil
		}
		return "", nil
	}}
	add := func(k, v string) {
		p := d.path(k)
		if e := os.MkdirAll(filepath.Dir(p), 0700); e != nil {
			t.Fatal(e)
		}
		if e := os.WriteFile(p, []byte(v), 0600); e != nil {
			t.Fatal(e)
		}
	}
	add("/proc/sys/kernel/random/boot_id", "test-boot")
	add(class+"battery/cool_down", "0")
	add(class+"battery/rechg_soc", "0,80")
	for _, k := range []string{"UFCS_CURR", "CHG_DISABLE", "FV_MAX"} {
		for n, v := range map[string]string{"status": k + ": effective=TEST type=Min v=1000", "force_val": "7", "force_active": "0"} {
			add(votesDir+"/"+k+"/"+n, v)
		}
	}
	return d
}
func TestJournal(t *testing.T) {
	d := fixture(t)
	key := class + "battery/cool_down"
	call := func(cmd string, r request) any {
		v, e := d.api(cmd, r)
		if e != nil {
			t.Fatal(e)
		}
		return v
	}
	for _, s := range []string{"2", "4"} {
		call("write", request{Key: key, Value: s})
	}
	call("force", request{Group: "UFCS_CURR", Value: "1363"})
	if got, _ := d.current("force:UFCS_CURR"); got != "1,1363" {
		t.Fatal(got)
	}
	if _, e := d.api("force", request{Group: "CHG_DISABLE", Value: "0"}); e == nil {
		t.Fatal("unsafe enable accepted")
	}
	if _, e := d.api("force", request{Group: "FV_MAX", Value: "5000"}); e == nil {
		t.Fatal("FV force accepted")
	}
	// An external writer owns the new state. Other entries must still restore.
	if e := os.WriteFile(d.path(key), []byte("9"), 0600); e != nil {
		t.Fatal(e)
	}
	out := call("restore_all", request{}).(object)
	if out["complete"] != false {
		t.Fatal(out)
	}
	if v, _ := d.current("force:UFCS_CURR"); v != "0,7" {
		t.Fatal(v)
	}
	if v, _ := d.current(key); v != "9" {
		t.Fatal(v)
	}
	if _, e := d.api("write", request{Key: key, Value: "../8"}); e == nil {
		t.Fatal("invalid")
	}
	if _, e := d.api("write", request{Key: class + "battery/rechg_soc", Value: "1,100"}); e == nil {
		t.Fatal("invalid recharge")
	}
}
func TestFiles(t *testing.T) {
	d := fixture(t)
	key := class + "battery/cool_down"
	out, e := d.api("read_batch", request{Keys: []string{key, "/sys/class/oplus_chg/../../../etc/passwd"}})
	if e != nil {
		t.Fatal(e)
	}
	if strings.Contains(fmt.Sprint(out), "root:x:") || !strings.Contains(fmt.Sprint(out), "unavailable") {
		t.Fatal(out)
	}
	if _, e = d.api("save_profile", request{Name: "../x", Value: "{}"}); e == nil {
		t.Fatal("traversal")
	}
	if _, e = d.api("save_profile", request{Name: "test", Value: "{}"}); e != nil {
		t.Fatal(e)
	}
	if _, e = d.api("delete_profile", request{Name: "test"}); e != nil {
		t.Fatal(e)
	}
	stock, e := os.ReadFile("../../reference/thermal-stock.xml")
	if e != nil {
		t.Fatal(e)
	}
	if e = os.WriteFile(filepath.Join(d.module, "stock.xml"), stock, 0600); e != nil {
		t.Fatal(e)
	}
	if e = d.validateXML(stock); e != nil {
		t.Fatal(e)
	}
	old := "<gear_config tempGear=\"2\" speedChargeAdd=\"2\"/>"
	next := strings.Replace(string(stock), old, "<gear_config tempGear=\"2\" charge=\"0\" speedChargeAdd=\"0\"/>", 1)
	if next == string(stock) {
		t.Fatal("missing test row")
	}
	if e = d.validateXML([]byte(next)); e != nil {
		t.Fatal(e)
	}
	if e = d.validateXML([]byte(strings.Replace(next, "charge=\"0\" speedChargeAdd=\"0\"", "charge=\"999\" speedChargeAdd=\"0\"", 1))); e == nil {
		t.Fatal("unsafe XML")
	}
	if e = d.validateXML([]byte("<bad/>")); e == nil {
		t.Fatal("bad XML")
	}
}
