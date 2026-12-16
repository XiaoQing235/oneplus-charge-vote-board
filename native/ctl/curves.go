package main

import (
	"encoding/binary"
	"io/fs"
	"os"
	"path/filepath"
	"strings"
)

// Device trees can put the PHY under an I2C bus or a product-specific child of soc.
// Enumerate only directories and only read known charging properties, without following links.
func (d device) chargeCurves() (any, error) {
	root, _, err := d.resolve(dtBaseRoot)
	if err != nil {
		return nil, err
	}
	tables := []object{}
	skipped := 0
	err = filepath.WalkDir(root, func(dir string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			if dir == root {
				return walkErr
			}
			skipped++
			return nil
		}
		if !entry.IsDir() {
			return nil
		}
		switch entry.Name() {
		case "ufcs_charge_oplus_strategy", "ufcs_charge_third_strategy", "pps_charge_oplus_strategy",
			"pps_charge_third_strategy", "vooc_charge_strategy", "svooc_charge_strategy":
		default:
			return nil
		}
		if len(tables) >= 32 {
			return fault("invalid", "充电策略数量超出范围")
		}
		rel, err := filepath.Rel(root, dir)
		if err != nil {
			return err
		}
		fields := object{}
		base := dtBaseRoot + "/" + filepath.ToSlash(rel)
		read := func(path, key string) {
			p, info, e := d.resolve(path)
			if e != nil || !info.Mode().IsRegular() {
				return
			}
			raw, e := readBytes(p, 2048)
			if e != nil || len(raw) == 0 || len(raw)%4 != 0 {
				skipped++
				return
			}
			cells := make([]int32, len(raw)/4)
			for i := range cells {
				cells[i] = int32(binary.BigEndian.Uint32([]byte(raw[i*4 : i*4+4])))
			}
			fields[key] = cells
		}
		for _, k := range []string{"oplus,soc_range", "oplus,temp_range", "oplus,temp_type"} {
			read(base+"/"+k, k)
		}
		if strings.Contains(entry.Name(), "vooc") {
			read(dtBaseRoot+"/"+filepath.ToSlash(filepath.Dir(rel))+"/oplus_spec,soc_range", "oplus_spec,soc_range")
		}
		soc, err := os.ReadDir(dir)
		if err != nil {
			return err
		}
		for _, s := range soc {
			if !s.IsDir() || !strings.HasPrefix(s.Name(), "strategy_soc_") {
				continue
			}
			temps, err := os.ReadDir(filepath.Join(dir, s.Name()))
			if err != nil {
				skipped++
				continue
			}
			for _, t := range temps {
				if t.Type().IsRegular() && strings.HasPrefix(t.Name(), "strategy_temp_") {
					if len(fields) >= 128 {
						return fault("invalid", "温区数量超出范围")
					}
					key := s.Name() + "/" + t.Name()
					read(base+"/"+key, key)
				}
			}
		}
		tables = append(tables, object{"path": filepath.ToSlash(rel), "fields": fields})
		return filepath.SkipDir
	})
	if err != nil {
		return nil, err
	}
	return object{"tables": tables, "skipped": skipped}, nil
}
