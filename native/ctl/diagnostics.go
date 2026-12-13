package main

import (
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"strings"
	"unicode/utf8"
)

const dtBaseRoot = "/sys/firmware/devicetree/base"
const dtRoot = "/sys/firmware/devicetree/base/soc"
const paramRoot = "/sys/module/oplus_chg_v2/parameters"

func parsePropLine(line string) (string, string, bool) {
	line = strings.TrimSpace(line)
	if !strings.HasPrefix(line, "[") {
		return "", "", false
	}
	mid := strings.Index(line, "]: [")
	if mid <= 1 || !strings.HasSuffix(line, "]") {
		return "", "", false
	}
	name := line[1:mid]
	val := line[mid+4 : len(line)-1]
	if !propName.MatchString(name) {
		return "", "", false
	}
	return name, val, true
}

func (d device) readDeviceTree(key string) (object, error) {
	if !strings.HasPrefix(key, dtBaseRoot+"/") {
		return nil, fault("invalid", "需要设备树属性路径")
	}
	p, st, e := d.resolve(key)
	if e != nil {
		return nil, e
	}
	if !st.Mode().IsRegular() {
		return nil, fault("invalid", "需要属性节点")
	}
	s, e := readBytes(p, 65536)
	if e != nil {
		return nil, e
	}
	b := []byte(s)
	o := object{"hex": hex.EncodeToString(b), "bytes": len(b)}
	if len(b)%4 == 0 && len(b) > 0 {
		cells := make([]uint32, 0, len(b)/4)
		for i := 0; i < len(b); i += 4 {
			cells = append(cells, binary.BigEndian.Uint32(b[i:]))
		}
		o["u32"] = cells
	}
	trimmed := strings.TrimRight(s, "\x00")
	if trimmed != "" && utf8.ValidString(trimmed) {
		printable := true
		for _, r := range trimmed {
			if r != 0 && r < 0x20 && r != '\n' && r != '\t' {
				printable = false
				break
			}
		}
		if printable {
			o["text"] = strings.ReplaceAll(trimmed, "\x00", ", ")
		}
	}
	return o, nil
}

func filterLog(raw string, keywords []string, maxLines, maxBytes int) string {
	lines := strings.Split(raw, "\n")
	out := make([]string, 0, min(maxLines, len(lines)))
	size := 0
	for i := len(lines) - 1; i >= 0 && len(out) < maxLines; i-- {
		line := strings.TrimRight(lines[i], "\r")
		if line == "" {
			continue
		}
		if len(keywords) > 0 {
			lower := strings.ToLower(line)
			matched := false
			for _, kw := range keywords {
				if strings.Contains(lower, kw) {
					matched = true
					break
				}
			}
			if !matched {
				continue
			}
		}
		if len(line) > 2048 {
			line = line[:2048]
		}
		if size+len(line)+1 > maxBytes {
			break
		}
		size += len(line) + 1
		out = append(out, line)
	}
	for i, j := 0, len(out)-1; i < j; i, j = i+1, j-1 {
		out[i], out[j] = out[j], out[i]
	}
	return strings.Join(out, "\n")
}

func (d device) diagnostic(cmd string, q request) (any, error) {
	switch cmd {
	case "read_dt":
		return d.readDeviceTree(q.Key)
	case "getprop":
		if q.Key == "" {
			raw, e := d.run("getprop")
			if e != nil {
				return nil, e
			}
			needle := strings.ToLower(strings.TrimSpace(q.Filter))
			props := object{}
			for _, l := range strings.Split(raw, "\n") {
				name, val, ok := parsePropLine(l)
				if !ok {
					continue
				}
				if needle != "" && !strings.Contains(strings.ToLower(name), needle) && !strings.Contains(strings.ToLower(val), needle) {
					continue
				}
				props[name] = val
			}
			return props, nil
		}
		if !propName.MatchString(q.Key) {
			return nil, fault("invalid", "属性名无效")
		}
		return d.run("getprop", q.Key)
	case "setprop":
		if !propName.MatchString(q.Key) || len(q.Value) > 4096 || strings.ContainsRune(q.Value, 0) {
			return nil, fault("invalid", "属性名或值无效")
		}
		if _, e := d.run("setprop", q.Key, q.Value); e != nil {
			return nil, e
		}
		actual, _ := d.run("getprop", q.Key)
		return object{"key": q.Key, "value": actual}, nil
	case "dumpsys":
		service := strings.TrimSpace(q.Service)
		if service == "" {
			service = strings.TrimSpace(q.Name)
		}
		if service == "" || !settingName.MatchString(service) {
			return nil, fault("invalid", "需要有效的 dumpsys 服务名")
		}
		args := make([]string, 0, 1+len(q.Args))
		args = append(args, service)
		for _, a := range q.Args {
			if strings.ContainsRune(a, 0) || len(a) > 256 {
				return nil, fault("invalid", "dumpsys 参数无效")
			}
			args = append(args, a)
		}
		out, e := d.run("dumpsys", args...)
		if e != nil {
			return nil, e
		}
		limit := q.MaxBytes
		if limit <= 0 || limit > 1024*1024 {
			limit = 262144
		}
		if len(out) > limit {
			out = out[:limit]
		}
		return out, nil
	case "dmesg_charge":
		raw, e := d.run("dmesg")
		if e != nil {
			return nil, e
		}
		return filterLog(raw, []string{"oplus_chg", "ufcs", "vooc", "pps", "votable"}, 200, 32768), nil
	case "log":
		source := strings.ToLower(strings.TrimSpace(q.Source))
		if source == "" {
			source = "dmesg"
		}
		lines := q.Lines
		if lines <= 0 {
			lines = 250
		}
		if lines > 1000 {
			lines = 1000
		}
		maxBytes := q.MaxBytes
		if maxBytes <= 0 {
			maxBytes = 65536
		}
		if maxBytes > 262144 {
			maxBytes = 262144
		}
		var raw string
		var e error
		switch source {
		case "dmesg":
			raw, e = d.run("dmesg")
		case "logcat":
			raw, e = d.run("logcat", "-d", "-v", "time", "-t", fmt.Sprintf("%d", lines*3))
		default:
			return nil, fault("invalid", "仅支持 dmesg 或 logcat")
		}
		if e != nil {
			return nil, e
		}
		var keywords []string
		for _, part := range strings.Split(q.Filter, ",") {
			kw := strings.ToLower(strings.TrimSpace(part))
			if kw != "" {
				keywords = append(keywords, kw)
			}
		}
		return filterLog(raw, keywords, lines, maxBytes), nil
	}
	return nil, fmt.Errorf("unknown diagnostic")
}
