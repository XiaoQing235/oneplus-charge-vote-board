package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestNewNodeAndGroupDiscovered(t *testing.T) {
	d := fixture(t)
	for k, v := range map[string]string{"/proc/charger/plc/ufcs/future": "4", votesDir + "/NEXT_CURR/force_val": "1200", votesDir + "/NEXT_CURR/force_active": "0"} {
		if e := atomicFile(d.path(k), []byte(v)); e != nil {
			t.Fatal(e)
		}
	}
	list, e := d.listDir("/proc/charger/plc/ufcs", "")
	if e != nil || len(list.([]object)) != 1 {
		t.Fatal(list, e)
	}
	if _, e = d.api("force", request{Group: "NEXT_CURR", Value: "16000"}); e != nil {
		t.Fatal(e)
	}
	if _, e = d.api("write_raw", request{Key: "/proc/charger/plc/ufcs/future", Value: "19"}); e != nil {
		t.Fatal(e)
	}
	if _, e = d.api("release_all", request{}); e != nil {
		t.Fatal(e)
	}
	if _, e = d.restore(false); e != nil {
		t.Fatal(e)
	}
	if got, _ := d.current("/proc/charger/plc/ufcs/future"); got != "4" {
		t.Fatal(got)
	}
	if got, _ := d.current("force:NEXT_CURR"); got != "0,1200" {
		t.Fatal(got)
	}
}
func TestDomainEscape(t *testing.T) {
	d := fixture(t)
	if _, _, e := d.resolve("/proc/charger/../../etc/passwd"); e == nil {
		t.Fatal("traversal allowed")
	}
	dir := d.path(class + "battery")
	ext := filepath.Join(t.TempDir(), "other")
	if e := os.WriteFile(ext, []byte("5"), 0600); e != nil {
		t.Fatal(e)
	}
	if e := os.Symlink(ext, filepath.Join(dir, "link")); e != nil {
		t.Skip("host symlink privilege unavailable")
	}
	if _, _, e := d.resolve(class + "battery/link"); e == nil {
		t.Fatal("followed leaf link")
	}
}
func TestBatchRejectsOpaqueBeforeWriting(t *testing.T) {
	d := fixture(t)
	key := class + "battery/cool_down"
	ops := []request{{Op: "write_raw", Key: key, Value: "5"}, {Op: "write_raw", Key: key, Value: "6", Opaque: true}}
	if _, err := d.api("batch", request{Ops: ops}); err == nil {
		t.Fatal("opaque action accepted")
	}
	if _, err := os.Stat(d.path(stateDir + "/journal.json")); !os.IsNotExist(err) {
		t.Fatal("batch must reject all actions before opening the journal")
	}
}

func TestBatchCompensation(t *testing.T) {
	d := fixture(t)
	key := class + "battery/cool_down"
	_, e := d.batch(request{Ops: []request{{Op: "write_raw", Key: key, Value: "5"}, {Op: "force", Group: "missing", Value: "14"}}})
	if e == nil {
		t.Fatal("missing node accepted")
	}
	if got, _ := d.current(key); got != "0" {
		t.Fatal("batch left changes", got)
	}
	j, _ := d.book()
	if len(j.Entries) != 0 {
		t.Fatal(j)
	}
}
func TestSettingsAndDriverTogether(t *testing.T) {
	d := fixture(t)
	settings := simulateSettings(&d)
	k := class + "common/chg_up_limit"
	if e := atomicFile(d.path(k), []byte("0,95,1,90,10")); e != nil {
		t.Fatal(e)
	}
	_, e := d.batch(request{Ops: []request{{Op: "write_raw", Key: "setting:" + settingsKeys[0], Value: "1"}, {Op: "write_raw", Key: "setting:" + settingsKeys[1], Value: "85"}, {Op: "write_raw", Key: k, Value: "1,85,1,80,10"}}})
	if e != nil || settings["system:"+settingsKeys[0]] != "1" || settings["system:"+settingsKeys[1]] != "85" {
		t.Fatal(e, settings)
	}
	res, e := d.restore(false)
	if e != nil || res.(object)["complete"] != true || len(settings) != 0 {
		t.Fatal(res, e, settings)
	}
	if val, _ := d.current(k); val != "0,95,1,90,10" {
		t.Fatal(val)
	}
}
func TestOpenXMLAndCfg(t *testing.T) {
	d := fixture(t)
	for _, xml := range []string{"<custom><game tempGear='21' charge='0'/></custom>", "<rules><category_42/></rules>"} {
		if _, e := d.api("stage_thermal", request{Value: xml}); e != nil {
			t.Fatal(e)
		}
	}
	for _, xml := range []string{"<a/><b/>", "<a x='1' x='2'/>", "<bad>", string([]byte{255}), strings.Repeat("x", 524289)} {
		if e := d.validateXML([]byte(xml)); e == nil {
			t.Fatal("bad XML accepted")
		}
	}
	if _, e := d.api("stage_cfg", request{Value: "AQID"}); e != nil {
		t.Fatal(e)
	}
	b, _ := os.ReadFile(d.path(stateDir + "/boot/charge.cfg"))
	if len(b) != 3 {
		t.Fatal(b)
	}
	if _, e := d.api("clear_cfg", request{}); e != nil {
		t.Fatal(e)
	}
}

func TestResourceSlotIdentity(t *testing.T) {
	d := fixture(t)
	const profileRoot = "/odm/etc/temperature_profile"
	k := profileRoot + "/apps/game.xml"
	stock := []byte("<stock/>")
	if e := atomicFile(d.path(k), stock); e != nil {
		t.Fatal(e)
	}
	if e := atomicFile(d.path("/proc/self/mountinfo"), []byte("fixture")); e != nil {
		t.Fatal(e)
	}
	if _, e := d.api("stage_resource", request{Key: k, Value: "PG5ldy8+"}); e != nil {
		t.Fatal(e)
	}
	id := digestBytes([]byte(k))
	if e := d.prepareResource(id); e != nil {
		t.Fatal(e)
	}
	meta, _ := os.ReadFile(filepath.Join(d.module, ".res-"+id+".meta"))
	if string(meta) != k+"\n"+digestBytes(stock)+"\n" {
		t.Fatal(string(meta))
	}
	if _, e := d.api("stage_resource", request{Key: profileRoot + "/../config", Value: "QQ=="}); e == nil {
		t.Fatal("unsafe target accepted")
	}
	if _, e := d.api("clear_resource", request{Key: k}); e != nil {
		t.Fatal(e)
	}
}
func TestRejectedMountKeepsPreviousXML(t *testing.T) {
	d := fixture(t)
	p := d.path(stateDir + "/boot/thermal.xml")
	if e := atomicFile(p, []byte("<old/>")); e != nil {
		t.Fatal(e)
	}
	original := d.run
	d.run = func(n string, args ...string) (string, error) {
		if n == "sh" {
			return "", os.ErrPermission
		}
		return original(n, args...)
	}
	if _, e := d.api("stage_thermal", request{Value: "<new/>"}); e == nil {
		t.Fatal("private mount rejection ignored")
	}
	b, _ := os.ReadFile(p)
	if string(b) != "<old/>" {
		t.Fatal(string(b))
	}
}
