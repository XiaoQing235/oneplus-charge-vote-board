package main

import (
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strings"
)

const dtRoot = "/sys/firmware/devicetree/base/soc"
const paramRoot = "/sys/module/oplus_chg_v2/parameters"

func settingParts(k string) (string, string, bool) {
	ns, name, split := strings.Cut(k, ":")
	if !split {
		name = k
		ns = "system"
	}
	return ns, name, (ns == "system" || ns == "global" || ns == "secure") && chargeSetting(name)
}
func canonical(k string) string { return strings.Replace(k, "setting:system:", "setting:", 1) }
func (d device) diagnostic(cmd string, q request) (any, error) {
	switch cmd {
	case "read_dt":
		if !strings.HasPrefix(q.Key, dtRoot+"/") {
			return nil, fault("invalid", "需要设备树属性")
		}
		p, st, e := d.resolve(q.Key)
		if e != nil {
			return nil, e
		}
		if !st.Mode().IsRegular() {
			return nil, fault("invalid", "需要属性")
		}
		s, e := readBytes(p, 65536)
		if e != nil {
			return nil, e
		}
		b := []byte(s)
		o := object{"hex": hex.EncodeToString(b), "bytes": len(b)}
		if len(b)%4 == 0 {
			cells := make([]uint32, 0, len(b)/4)
			for i := 0; i < len(b); i += 4 {
				cells = append(cells, binary.BigEndian.Uint32(b[i:]))
			}
			o["u32"] = cells
		}
		return o, nil
	case "getprop":
		if !settingName.MatchString(q.Key) || !(chargeSetting(q.Key) || q.Key == "ro.hardware" || q.Key == "ro.board.platform" || q.Key == "ro.product.model" || q.Key == "ro.boot.hardware") {
			return nil, fault("invalid", "未开放的属性")
		}
		return d.run("getprop", q.Key)
	case "dmesg_charge":
		log, e := d.run("dmesg")
		if e != nil {
			return nil, e
		}
		lines := strings.Split(log, "\n")
		out := []string{}
		size := 0
		for i := len(lines) - 1; i >= 0 && len(out) < 200; i-- {
			s := strings.ToLower(lines[i])
			if strings.Contains(s, "oplus_chg") || strings.Contains(s, "ufcs") || strings.Contains(s, "vooc") || strings.Contains(s, "pps") || strings.Contains(s, "votable") {
				if len(lines[i]) > 2048 {
					lines[i] = lines[i][:2048]
				}
				if size+len(lines[i])+1 > 32768 {
					break
				}
				size += len(lines[i]) + 1
				out = append(out, lines[i])
			}
		}
		for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
			out[i], out[j] = out[j], out[i]
		}
		return strings.Join(out, "\n"), nil
	}
	return nil, fmt.Errorf("unknown diagnostic")
}
