package main

import (
	"encoding/base64"
	"os"
	"strconv"
	"strings"
)

const absentSetting = "<setting-absent>"

func (d device) writeRaw(q request) (any, error) {
	if len(q.Value) > 65536 || strings.ContainsRune(q.Value, 0) || q.Value == absentSetting {
		return nil, fault("invalid", "无效的文本载荷")
	}
	if !d.canWrite(q.Key) {
		return nil, fault("unavailable", "节点不存在或未开放写权限")
	}
	opts := defaultWriteOpts(q)
	if !q.Opaque {
		return d.mutateWithOpts(q.Key, q.Value, opts)
	}
	if strings.HasPrefix(q.Key, "setting:") {
		return nil, fault("invalid", "Settings 使用可恢复写入")
	}
	before, e := d.value(q.Key)
	if e != nil {
		before = "<unreadable>"
	}
	if opts.Track {
		j, e := d.book()
		if e != nil {
			return nil, e
		}
		key := "command:" + strconv.Itoa(len(j.Order)) + ":" + q.Key
		j.Order = append(j.Order, key)
		j.Entries[key] = entry{Initial: before, Before: before, Target: q.Value, Pending: true}
		if e = d.save(j); e != nil {
			return nil, e
		}
		if e = d.put(q.Key, q.Value); e != nil {
			return nil, e
		}
		row := j.Entries[key]
		row.Pending = false
		j.Entries[key] = row
		if e = d.save(j); e != nil {
			return nil, e
		}
	} else if e = d.put(q.Key, q.Value); e != nil {
		return nil, e
	}
	after, _ := d.value(q.Key)
	return object{"accepted": true, "before": before, "observed": after, "verified": false, "restorable": false}, nil
}

// Preserve earlier independent changes when one action in a combination fails.
func (d device) batch(q request) (any, error) {
	ops := q.Ops
	if len(ops) == 0 || len(ops) > 64 {
		return nil, fault("invalid", "批次须有 1..64 项")
	}
	type change struct{ key, before, target string }
	keys := make([]string, len(ops))
	for i, op := range ops {
		switch {
		case op.Opaque:
			return nil, fault("invalid", "不支持的批次动作")
		case op.Op == "write_raw" || op.Op == "write":
			keys[i] = canonical(op.Key)
		case op.Op == "force" || op.Op == "release":
			keys[i] = "force:" + op.Group
		case op.Op == "vote" && op.Group == "PLC_FORCE_BUCK":
			keys[i] = plcVote
		default:
			return nil, fault("invalid", "不支持的批次动作")
		}
	}
	applied := []change{}
	prior, e := d.book()
	if e != nil {
		return nil, e
	}
	for index, op := range ops {
		if q.ForceWrite {
			op.ForceWrite = true
		}
		if q.Track != nil && op.Track == nil {
			op.Track = q.Track
		}
		k := keys[index]
		before, err := d.current(k)
		if err == nil {
			var result any
			result, err = d.api(op.Op, op)
			if err == nil {
				if row, ok := result.(object); ok && row["changed"] == true {
					applied = append(applied, change{k, before, row["actual"].(string)})
				}
				continue
			}
		}
		j, se := d.book()
		if se != nil {
			return nil, se
		}
		for i := len(applied) - 1; i >= 0; i-- {
			c := applied[i]
			cur, re := d.current(c.key)
			if re != nil || !readbackMatches(c.key, cur, c.target) {
				return nil, fault("conflict", "外部修改，保留恢复记录")
			}
			if re = d.apply(c.key, c.before, true); re != nil {
				return nil, fault("rollback", re.Error())
			}
			if old, ok := prior.Entries[c.key]; ok {
				j.Entries[c.key] = old
			} else {
				drop(&j, c.key)
			}
			if re = d.save(j); re != nil {
				return nil, re
			}
		}
		return nil, err
	}
	return object{"applied": len(ops)}, nil
}

func (d device) readBatch(keys []string) (any, error) {
	if len(keys) == 0 || len(keys) > 256 {
		return nil, fault("invalid", "批次长度须为 1..256")
	}
	// Group setting keys by namespace to reduce subprocess spawns when >= 3 keys share a namespace.
	nsCounts := map[string]int{}
	for _, k := range keys {
		if s, ok := strings.CutPrefix(k, "setting:"); ok {
			if ns, _, valid := settingParts(s); valid {
				nsCounts[ns]++
			}
		}
	}
	nsCache := map[string]map[string]string{}
	for ns, count := range nsCounts {
		if count >= 3 {
			if listed, err := d.listSettingsMap(ns); err == nil && len(listed) > 0 {
				nsCache[ns] = listed
			}
		}
	}

	m := object{}
	for _, k := range keys {
		if g, ok := strings.CutPrefix(k, "votable:"); ok {
			if !d.groupExists(g) {
				m[k] = object{"code": "unavailable"}
			} else {
				m[k] = object{"value": d.group(g, false)}
			}
			continue
		}
		if dt, ok := strings.CutPrefix(k, "dt:"); ok {
			v, e := d.readDeviceTree(dt)
			if e != nil {
				m[k] = object{"code": "unavailable", "error": e.Error()}
			} else {
				m[k] = object{"value": v}
			}
			continue
		}
		if s, ok := strings.CutPrefix(k, "setting:"); ok {
			ns, name, valid := settingParts(s)
			if !valid {
				m[k] = object{"code": "unavailable"}
				continue
			}
			if cache, cached := nsCache[ns]; cached {
				if val, exists := cache[name]; exists {
					m[k] = object{"value": val}
				} else {
					m[k] = object{"code": "unavailable"}
				}
				continue
			}
		}
		if r, e := d.describe(k); e != nil || r["read"] != true || r["directory"] == true {
			m[k] = object{"code": "unavailable"}
			continue
		}
		s, e := d.value(k)
		if e != nil {
			m[k] = object{"code": "io", "error": e.Error()}
		} else {
			m[k] = object{"value": s}
		}
	}
	return m, nil
}

func (d device) listSettingsMap(ns string) (map[string]string, error) {
	s, e := d.run("settings", "--user", "0", "list", ns)
	if e != nil {
		return nil, e
	}
	out := map[string]string{}
	for _, line := range strings.Split(s, "\n") {
		name, val, found := strings.Cut(line, "=")
		if found {
			out[name] = val
		}
	}
	return out, nil
}

func (d device) cfg(cmd string, q request) (any, error) {
	p := d.path(stateDir + "/boot/charge.cfg")
	if cmd == "clear_cfg" {
		return "disabled_next_boot", removeIfPresent(p)
	}
	b, e := base64.StdEncoding.DecodeString(q.Value)
	if e != nil || len(b) == 0 || len(b) > 262144 {
		return nil, fault("invalid", "需要不超过 256 KiB 的 base64 配置")
	}
	return object{"mode": "next_boot", "consumerVerified": false}, atomicFile(p, b)
}

func (d device) readSetting(k string) (string, error) {
	ns, name, valid := settingParts(k)
	if !valid {
		return "", fault("invalid", "设置名无效")
	}
	return d.run("settings", "--user", "0", "get", ns, name)
}

func (d device) settingState(k string) (string, error) {
	v, e := d.readSetting(k)
	if e != nil {
		return "", e
	}
	if v == "null" {
		return absentSetting, nil
	}
	return v, nil
}

func (d device) slotStatus(mounts *string) object {
	staged := func(p string) bool {
		_, e := os.Stat(d.path(stateDir + "/boot/" + p))
		return e == nil
	}
	customReady := staged("custom_driver.erofs") && staged("custom_driver.json")
	return object{
		"thermalStaged":      staged("thermal.xml"),
		"cfgStaged":          staged("charge.cfg"),
		"cfgConsumerVerified": false,
		"cfgMounted":         mounts != nil && strings.Contains(*mounts, " /odm/etc/charge.cfg "),
		"driverRequested":    d.read(stateDir + "/boot/driver_mode"),
		"customReady":        customReady,
		"customPending":      d.read("/metadata/plr_charge.custom.pending"),
		"customQuarantined":  d.read("/metadata/plr_charge.custom.quarantine"),
		"thermalPending":     d.read(stateDir + "/boot/thermal.pending"),
		"thermalQuarantined": d.read(stateDir + "/boot/thermal.quarantine"),
		"cfgPending":         d.read(stateDir + "/boot/cfg.pending"),
		"cfgQuarantined":     d.read(stateDir + "/boot/cfg.quarantine"),
	}
}
