package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestProtocolV4OpenDomainsAndDiagnostics(t *testing.T) {
	d := fixture(t)
	// General writes must work even on a newer OTA build (no global firmware lock).
	origRun := d.run
	props := map[string]string{"ro.product.model": "PLR110", "ro.build.display.id": "PLR110_16.0.5.999(CN01)", "persist.test.flag": "0"}
	d.run = func(name string, args ...string) (string, error) {
		switch name {
		case "getprop":
			if len(args) == 0 {
				var lines []string
				for k, v := range props {
					lines = append(lines, "["+k+"]: ["+v+"]")
				}
				return strings.Join(lines, "\n"), nil
			}
			return props[args[0]], nil
		case "setprop":
			props[args[0]] = args[1]
			return "", nil
		case "dumpsys":
			return "DUMP:" + strings.Join(args, " "), nil
		case "dmesg":
			return "line1 thermal ok\nline2 horae gear=4\nline3 noise", nil
		case "logcat":
			return "01-01 00:00:00 OplusBattery: hello\n01-01 00:00:01 other", nil
		}
		return origRun(name, args...)
	}

	// Open /sys/class/thermal access.
	therm := "/sys/class/thermal/thermal_zone0/temp"
	if err := atomicFile(d.path(therm), []byte("37200")); err != nil {
		t.Fatal(err)
	}
	if _, err := d.api("write_raw", request{Key: therm, Value: "38000"}); err != nil {
		t.Fatal("open sysfs write on newer OTA failed:", err)
	}
	// Blocked sensitive kernel path.
	if _, _, err := d.resolve("/proc/kcore"); err == nil {
		t.Fatal("/proc/kcore must be blocked")
	}

	// setprop / getprop without keyword restriction.
	if _, err := d.api("setprop", request{Key: "persist.test.flag", Value: "42"}); err != nil {
		t.Fatal(err)
	}
	if v, err := d.api("getprop", request{Key: "persist.test.flag"}); err != nil || v != "42" {
		t.Fatal(v, err)
	}

	// Generic dumpsys and log.
	if v, err := d.api("dumpsys", request{Service: "battery", Args: []string{"--unplugged"}}); err != nil || v != "DUMP:battery --unplugged" {
		t.Fatal(v, err)
	}
	if v, err := d.api("log", request{Source: "dmesg", Filter: "horae", Lines: 10}); err != nil || v != "line2 horae gear=4" {
		t.Fatal(v, err)
	}
	if v, err := d.api("log", request{Source: "logcat", Filter: "OplusBattery", Lines: 10}); err != nil || !strings.Contains(v.(string), "OplusBattery") {
		t.Fatal(v, err)
	}

	// Votables bulk API + mixed read_batch.
	vots, err := d.api("votables", request{})
	if err != nil || len(vots.(object)) < 3 {
		t.Fatal(vots, err)
	}
	rb, err := d.api("read_batch", request{Keys: []string{therm, "prop:persist.test.flag", "votable:UFCS_CURR"}})
	if err != nil {
		t.Fatal(err)
	}
	m := rb.(object)
	if m[therm].(object)["value"] != "38000" || m["prop:persist.test.flag"].(object)["value"] != "42" {
		t.Fatal(m)
	}
	if m["votable:UFCS_CURR"].(object)["value"].(object)["effective"].(object)["client"] != "TEST" {
		t.Fatal(m["votable:UFCS_CURR"])
	}
}

func TestProtocolV4DeadlockFreeJournalAndServe(t *testing.T) {
	d := fixture(t)
	key := class + "battery/cool_down"

	// Write tracked, then simulate external OS modification.
	if _, err := d.api("write_raw", request{Key: key, Value: "3"}); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(d.path(key), []byte("9"), 0600); err != nil {
		t.Fatal(err)
	}
	// Default tracked write still flags conflict for strict callers.
	if _, err := d.api("write_raw", request{Key: key, Value: "5"}); err == nil {
		t.Fatal("expected conflict without forceWrite")
	}
	// forceWrite=true cleanly overcomes external modification without deadlock.
	if _, err := d.api("write_raw", request{Key: key, Value: "5", ForceWrite: true}); err != nil {
		t.Fatal("forceWrite failed:", err)
	}
	// clear_journal removes entry cleanly.
	if _, err := d.api("clear_journal", request{Key: key}); err != nil {
		t.Fatal(err)
	}
	j, _ := d.book()
	if len(j.Entries) != 0 {
		t.Fatal("journal not cleared:", j)
	}
	// track=false performs stateless write without polluting journal.
	tr := false
	if _, err := d.api("write_raw", request{Key: key, Value: "2", Track: &tr}); err != nil {
		t.Fatal(err)
	}
	j, _ = d.book()
	if len(j.Entries) != 0 {
		t.Fatal("untracked write polluted journal:", j)
	}

	// Test persistent NDJSON serve loop.
	input := strings.Join([]string{
		`{"id":1,"cmd":"ping"}`,
		`{"id":2,"cmd":"read_batch","data":{"keys":["` + key + `"]}}`,
		`{"id":3,"cmd":"write_raw","data":{"key":"` + key + `","value":"4","track":false}}`,
		`{"id":4,"cmd":"unknown_cmd"}`,
	}, "\n") + "\n"
	var out bytes.Buffer
	if err := d.serve(strings.NewReader(input), &out); err != nil {
		t.Fatal(err)
	}
	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	if len(lines) != 4 {
		t.Fatalf("expected 4 responses, got %d: %s", len(lines), out.String())
	}
	var resp1, resp2, resp3, resp4 map[string]any
	_ = json.Unmarshal([]byte(lines[0]), &resp1)
	_ = json.Unmarshal([]byte(lines[1]), &resp2)
	_ = json.Unmarshal([]byte(lines[2]), &resp3)
	_ = json.Unmarshal([]byte(lines[3]), &resp4)
	if resp1["data"] != "pong" || resp2["ok"] != true || resp3["ok"] != true || resp4["ok"] != false {
		t.Fatal(resp1, resp2, resp3, resp4)
	}
	if cur, _ := d.current(key); cur != "4" {
		t.Fatal("serve write did not apply:", cur)
	}
}

func TestProtocolV4ReadResourceQuarantineAndDriverImport(t *testing.T) {
	d := fixture(t)
	cfg := "/odm/etc/power_custom.json"
	if err := atomicFile(d.path(cfg), []byte(`{"limit":80}`)); err != nil {
		t.Fatal(err)
	}
	if err := atomicFile(d.path("/proc/self/mountinfo"), []byte("fixture")); err != nil {
		t.Fatal(err)
	}
	// read_resource active
	r, err := d.api("read_resource", request{Key: cfg})
	if err != nil || r.(object)["text"] != `{"limit":80}` {
		t.Fatal(r, err)
	}
	// stage & read staged
	b64 := base64.StdEncoding.EncodeToString([]byte(`{"limit":90}`))
	if _, err := d.api("stage_resource", request{Key: cfg, Value: b64}); err != nil {
		t.Fatal(err)
	}
	r2, err := d.api("read_resource", request{Key: cfg, Name: "staged"})
	if err != nil || r2.(object)["text"] != `{"limit":90}` {
		t.Fatal(r2, err)
	}

	// Quarantine clear
	_ = atomicFile(d.path(stateDir+"/boot/thermal.quarantine"), []byte("deadbeef"))
	_ = atomicFile(d.path("/metadata/plr_charge.custom.quarantine"), []byte("cafebabe"))
	if _, err := d.api("clear_quarantine", request{Name: "all"}); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(d.path(stateDir + "/boot/thermal.quarantine")); !os.IsNotExist(err) {
		t.Fatal("thermal quarantine remained")
	}
	if _, err := os.Stat(d.path("/metadata/plr_charge.custom.quarantine")); !os.IsNotExist(err) {
		t.Fatal("custom quarantine remained")
	}

	// stage_driver_file with mocked test-driver.sh --inspect
	fakeModHash := strings.Repeat("a", 64)
	d.run = func(name string, args ...string) (string, error) {
		if name == "sh" && len(args) >= 2 && strings.HasSuffix(args[0], "test-driver.sh") {
			if args[1] == "--inspect" {
				return fakeModHash, nil
			}
			return "", nil
		}
		return "", nil
	}
	imgBytes := []byte("fake-erofs-image-bytes")
	res, err := d.api("stage_driver_file", request{
		Value:    base64.StdEncoding.EncodeToString(imgBytes),
		Activate: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	ro := res.(object)
	if ro["moduleSha256"] != fakeModHash || ro["imageSha256"] != digestBytes(imgBytes) || ro["activated"] != true {
		t.Fatal(ro)
	}
	modeData, _ := os.ReadFile(d.path(filepath.Join(stateDir, "boot", "driver_mode")))
	if strings.TrimSpace(string(modeData)) != "custom" {
		t.Fatal(string(modeData))
	}
}
