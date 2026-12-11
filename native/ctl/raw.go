package main

import (
	"encoding/base64"
	"errors"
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
	if !q.Opaque {
		return d.mutate(q.Key, q.Value)
	}
	if strings.HasPrefix(q.Key, "setting:") {
		return nil, fault("invalid", "Settings 使用可恢复写入")
	}
	j, e := d.book()
	if e != nil {
		return nil, e
	}
	before, e := d.value(q.Key)
	if e != nil {
		before = "<unreadable>"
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
	after, _ := d.value(q.Key)
	return object{"accepted": true, "before": before, "observed": after, "verified": false, "restorable": false}, nil
}

// Preserve earlier independent changes when one action in a combination fails.
func (d device) batch(ops []request) (any, error) {
	if len(ops) == 0 || len(ops) > 64 {
		return nil, fault("invalid", "批次须有 1..64 项")
	}
	type change struct{ key, before, target string }
	for _, q := range ops {
		if q.Opaque || !(q.Op == "write_raw" || q.Op == "force" || q.Op == "release" || q.Op == "vote" && q.Group == "PLC_FORCE_BUCK") {
			return nil, fault("invalid", "不支持的批次动作")
		}
	}
	applied := []change{}
	prior, e := d.book()
	if e != nil {
		return nil, e
	}
	for _, q := range ops {
		k := canonical(q.Key)
		switch q.Op {
		case "write_raw":
		case "force", "release":
			k = "force:" + q.Group
		case "vote":
			if q.Group == "PLC_FORCE_BUCK" {
				k = plcVote
			} else {
				return nil, fault("invalid", "普通票缺少逆操作")
			}
		default:
			return nil, fault("invalid", "不支持的批次动作")
		}
		if q.Opaque {
			return nil, fault("invalid", "命令型写入不能加入可恢复事务")
		}
		before, err := d.current(k)
		if err == nil {
			var result any
			result, err = d.api(q.Op, q)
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
			if re != nil || cur != c.target {
				return nil, fault("conflict", "外部修改，保留恢复记录")
			}
			if re = d.apply(c.key, c.before); re != nil {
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
func (d device) settingState(k string) (string, error) {
	ns, name, valid := settingParts(k)
	if !valid {
		return "", fault("invalid", "非充电配置")
	}
	v, e := d.run("settings", "--user", "0", "get", ns, name)
	if e != nil {
		return "", e
	}
	if v == "null" {
		return absentSetting, nil
	}
	return v, nil
}
func (d device) slotStatus() object {
	staged := func(p string) bool {
		_, e := os.Stat(d.path(stateDir + "/boot/" + p))
		return !errors.Is(e, os.ErrNotExist) && e == nil
	}
	return object{"thermalStaged": staged("thermal.xml"), "cfgStaged": staged("charge.cfg"), "cfgConsumerVerified": false, "cfgMounted": d.cfgMounted(), "driverRequested": d.read(stateDir + "/boot/driver_mode"), "customPending": d.read("/metadata/plr_charge.custom.pending"), "customQuarantined": d.read("/metadata/plr_charge.custom.quarantine"), "thermalQuarantined": d.read(stateDir + "/boot/thermal.quarantine"), "cfgQuarantined": d.read(stateDir + "/boot/cfg.quarantine")}
}
func (d device) cfgMounted() bool {
	m := d.read("/proc/self/mountinfo")
	return m != nil && strings.Contains(*m, " /odm/etc/charge.cfg ")
}
