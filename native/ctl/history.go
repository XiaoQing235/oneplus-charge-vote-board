package main

import (
	"encoding/csv"
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

// The vendor timestamps are local wall time, with no UTC offset.
type batteryFrame struct {
	Time                                                  string
	Voltage, Current, SOC, Shell, Battery, Type, CoolDown int
}

func (d device) batteryHistory() (any, error) {
	dir := d.path("/data/vendor/battery")
	files, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	var logs []string
	for _, entry := range files {
		if entry.Type().IsRegular() && strings.HasPrefix(entry.Name(), "battery-log-") && strings.HasSuffix(entry.Name(), ".csv") {
			logs = append(logs, filepath.Join(dir, entry.Name()))
		}
	}
	if len(logs) == 0 {
		return nil, fault("unavailable", "未找到厂商电池日志")
	}
	if len(logs) > 3 {
		logs = logs[len(logs)-3:]
	}
	sessions := [][]batteryFrame{}
	var last time.Time
	skipped := 0
	for _, path := range logs {
		f, err := os.Open(path)
		if err != nil {
			return nil, err
		}
		defer f.Close()
		st, err := f.Stat()
		if err != nil {
			return nil, err
		}
		if st.Size() > 16<<20 {
			return nil, fault("invalid", "电池日志超过 16 MiB")
		}
		r := csv.NewReader(io.LimitReader(f, st.Size()))
		header, err := r.Read()
		if err != nil {
			return nil, err
		}
		idx := []int{}
		for _, name := range []string{"time", "wired_online", "vbat_mv", "ibat_ma", "ui_soc", "shell_temp", "batt_temp", "charge_type", "cool_down"} {
			pos := -1
			for i, h := range header {
				if strings.TrimSpace(h) == name {
					pos = i
					break
				}
			}
			if pos < 0 {
				return nil, fault("invalid", "电池日志缺少 "+name)
			}
			idx = append(idx, pos)
		}
		r.ReuseRecord = true
		for {
			row, err := r.Read()
			if err == io.EOF {
				break
			}
			if err != nil {
				if _, ok := err.(*csv.ParseError); !ok {
					return nil, err
				}
				skipped++
				continue
			}
			if row[idx[1]] == "0" {
				last = time.Time{}
				continue
			}
			stamp := row[idx[0]]
			t, err := time.Parse("2006-01-02-15-04-05", stamp)
			if err != nil || row[idx[1]] != "1" {
				skipped++
				continue
			}
			var values [7]int
			for j, p := range idx[2:] {
				values[j], err = strconv.Atoi(strings.TrimSpace(row[p]))
				if err != nil {
					break
				}
			}
			if err != nil || values[2] < 0 || values[2] > 100 {
				skipped++
				continue
			}
			if last.IsZero() || t.Before(last) || t.Sub(last) > time.Minute {
				sessions = append(sessions, nil)
			}
			last = t
			i := len(sessions) - 1
			sessions[i] = append(sessions[i], batteryFrame{stamp, values[0], values[1], values[2], values[3], values[4], values[5], values[6]})
		}
	}
	recent := [][]batteryFrame{}
	left := 7200
	for i := len(sessions) - 1; i >= 0 && len(recent) < 20 && left > 0; i-- {
		part := sessions[i]
		if len(part) > left {
			part = part[len(part)-left:]
		}
		recent = append(recent, part)
		left -= len(part)
	}
	return object{"sessions": recent, "skipped": skipped}, nil
}
