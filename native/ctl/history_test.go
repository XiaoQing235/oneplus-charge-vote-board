package main

import (
	"os"
	"path/filepath"
	"testing"
)

func TestBatteryHistory(t *testing.T) {
	d := fixture(t)
	dir := d.path("/data/vendor/battery")
	if err := os.MkdirAll(dir, 0700); err != nil {
		t.Fatal(err)
	}
	path := filepath.Join(dir, "battery-log-1.csv")
	csv := "time,batt_temp,shell_temp,vbat_mv,ibat_ma,ui_soc,wired_online,charge_type,cool_down\r\r\n" +
		"2026-01-01-07-02-38,325,326,4164,-18093,36,1,15,9\r\r\n" +
		"invalid,row\n" +
		"2026-01-01-07-02-43,325,326,4164,0,36,0,0,0\n" +
		"2026-01-01-07-02-48,395,413,4240,-12259,58,1,15,2\n"
	if err := os.WriteFile(path, []byte(csv), 0600); err != nil {
		t.Fatal(err)
	}
	v, err := d.api("battery_history", request{})
	if err != nil {
		t.Fatal(err)
	}
	rows := v.(object)["sessions"].([][]batteryFrame)
	if len(rows) != 2 || rows[0][0].Type != 15 || rows[0][0].SOC != 58 || rows[1][0].Current != -18093 || v.(object)["skipped"] != 1 {
		t.Fatal(v)
	}
	if err := os.WriteFile(path, []byte("time,wrong\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, err = d.batteryHistory(); err == nil {
		t.Fatal("missing columns accepted")
	}
}
