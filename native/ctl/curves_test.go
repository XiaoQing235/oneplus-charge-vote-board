package main

import (
	"encoding/binary"
	"os"
	"path/filepath"
	"testing"
)

func TestChargeCurveDiscovery(t *testing.T) {
	d := fixture(t)
	sub := "/soc/i2c@400/phy/svooc_charge_strategy"
	cell := "strategy_soc_0_to_50/strategy_temp_normal_low"
	put := func(k string, values ...int32) {
		file := d.path(dtBaseRoot + k)
		if err := os.MkdirAll(filepath.Dir(file), 0700); err != nil {
			t.Fatal(err)
		}
		b := make([]byte, len(values)*4)
		for i, n := range values {
			binary.BigEndian.PutUint32(b[i*4:], uint32(n))
		}
		if err := os.WriteFile(file, b, 0600); err != nil {
			t.Fatal(err)
		}
	}
	put(sub+"/"+cell, 4200, 65, 1, 120, 0)
	put(sub+"/oplus,temp_range", -20, 340)
	put(sub+"/unrelated", 88)
	put("/soc/others/"+cell, 1, 2)
	got, err := d.api("charge_curves", request{})
	if err != nil {
		t.Fatal(err)
	}
	tables := got.(object)["tables"].([]object)
	if len(tables) != 1 {
		t.Fatal(tables)
	}
	m := tables[0]["fields"].(object)
	if len(m) != 2 || m[cell].([]int32)[1] != 65 || m["oplus,temp_range"].([]int32)[0] != -20 {
		t.Fatal(m)
	}
}
