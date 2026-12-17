package main

import (
	"encoding/json"
	"errors"
	"testing"
)

func TestColorOSObservationBoundary(t *testing.T) {
	for _, tc := range []struct {
		model, build string
		failed       bool
	}{
		{"PLR110", "PLR110_16.0.5.999(CN01)", false},
		{"OTHER", fw, false},
		{"PLR110", fw, true},
	} {
		d := fixture(t)
		d.run = func(cmd string, args ...string) (string, error) {
			if cmd != "getprop" {
				return "", nil
			}
			if args[0] == "ro.product.model" {
				return tc.model, nil
			}
			if tc.failed {
				return tc.build, errors.New("property unavailable")
			}
			return tc.build, nil
		}
		key := class + "battery/cool_down"
		for _, cmd := range append(append([]string{}, writes...), "dumpsys", "battery_history") {
			raw, _ := json.Marshal(object{"cmd": cmd, "data": object{"forceWrite": true, "key": key, "value": "3", "ops": []object{{"op": "write", "key": key, "value": "3"}}}})
			if got := d.handleServeLine(raw); got["code"] != "unverified" {
				t.Fatalf("%s: %v", cmd, got)
			}
		}
		if *d.read(key) != "0" {
			t.Fatal("unexpected write")
		}
		cap := d.capabilities()
		probes := cap["interfaces"].(map[string]bool)
		if cap["matched"] != false || !probes["cool_down"] || probes["limit"] || member(cap["commands"].([]string), "batch") || cap["groups"].(object)["UFCS_CURR"].(object)["force"] != false {
			t.Fatal(cap)
		}
		if got := d.handleServeLine([]byte(`{"cmd":"read_batch","data":{"keys":["/sys/class/oplus_chg/battery/cool_down"]}}`)); got["ok"] != true {
			t.Fatal(got)
		}
		if got := d.handleServeLine([]byte(`{"cmd":"stage_driver","data":{"value":"stock"}}`)); got["ok"] != true {
			t.Fatal(got)
		}
	}
}
