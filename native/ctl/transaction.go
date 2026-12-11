package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

const stateDir = "/data/adb/plr_charge"

type entry struct {
	Initial, Before, Target string
	Pending                 bool
}
type book struct {
	Boot    string
	Entries map[string]entry
	Order   []string
}

func atomicFile(path string, b []byte) error {
	dir := filepath.Dir(path)
	if e := os.MkdirAll(dir, 0700); e != nil {
		return e
	}
	f, e := os.CreateTemp(dir, ".new-")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	if _, e = f.Write(b); e == nil {
		e = f.Sync()
	}
	ce := f.Close()
	if e != nil {
		return e
	}
	if ce != nil {
		return ce
	}
	return os.Rename(f.Name(), path)
}
func (d device) book() (book, error) {
	id, e := d.value("/proc/sys/kernel/random/boot_id")
	if e != nil {
		return book{}, e
	}
	j := book{Boot: id, Entries: map[string]entry{}}
	b, e := os.ReadFile(d.path(stateDir + "/journal.json"))
	if errors.Is(e, os.ErrNotExist) {
		return j, nil
	}
	if e != nil {
		return j, e
	}
	if e = json.Unmarshal(b, &j); e != nil || j.Entries == nil {
		return j, fault("conflict", "无法解析原始快照")
	}
	if j.Boot != id {
		for k := range j.Entries {
			if !strings.HasPrefix(k, "setting:") {
				delete(j.Entries, k)
			}
		}
		order := []string{}
		for _, k := range j.Order {
			if _, ok := j.Entries[k]; ok {
				order = append(order, k)
			}
		}
		j.Order = order
		j.Boot = id
	}
	return j, nil
}
func (d device) save(j book) error {
	b, e := json.Marshal(j)
	if e != nil {
		return e
	}
	return atomicFile(d.path(stateDir+"/journal.json"), b)
}
func integer(s string, a, b int) bool {
	n, e := strconv.Atoi(s)
	return e == nil && strconv.Itoa(n) == s && n >= a && n <= b
}
func valid(r rule, s string) bool {
	v := strings.Split(s, ",")
	switch r.Format {
	case "rx":
		return len(v) == 2 && integer(v[0], 0, 1) && (v[1] == "2" || v[1] == "5")
	case "int":
		return integer(s, r.Min, r.Max)
	case "slow":
		return len(v) == 3 && integer(v[0], 1, 100) && integer(v[1], 1, 100) && integer(v[2], 0, 1)
	case "recharge":
		return len(v) == 2 && integer(v[0], 0, 1) && integer(v[1], 0, 100) && (v[0] == "0" || v[1] != "100")
	case "limit":
		if len(v) != 5 {
			return false
		}
		for i, x := range v {
			if !integer(x, 0, 100) {
				return false
			}
			if (i == 0 || i == 2) && !integer(x, 0, 1) {
				return false
			}
		}
		a, _ := strconv.Atoi(v[1])
		b, _ := strconv.Atoi(v[3])
		return v[0] == "0" || a > 0 && b <= a
	}
	return false
}
func (d device) current(k string) (string, error) {
	if k == plcVote {
		s, e := d.value(votesDir + "/PLC_FORCE_BUCK/status")
		if e != nil {
			return "", e
		}
		return plcState(s)
	}
	if g, ok := strings.CutPrefix(k, "force:"); ok {
		if _, ok := forceRules[g]; !ok {
			return "", fault("unsupported", "无安全写范围")
		}
		p := votesDir + "/" + g + "/"
		a, e := d.value(p + "force_active")
		if e != nil {
			return "", e
		}
		v, e := d.value(p + "force_val")
		if !integer(a, 0, 1) || !integer(v, 0, 2147483647) {
			return "", fault("unavailable", "无有效原始投票快照")
		}
		return a + "," + v, e
	}
	r, ok := d.catalog()[k]
	if !ok || r.Write == nil {
		return "", fault("unsupported", "没有可恢复写合同")
	}
	s, e := d.value(k)
	if e != nil {
		return "", e
	}
	if r.Write.Format == "slow" {
		v := strings.Split(s, ",")
		if len(v) == 4 {
			s = strings.Join(v[:3], ",")
		}
	}
	if r.Write.Format == "rx" {
		body, ok := strings.CutPrefix(s, "callname=")
		caller, flag, sep := strings.Cut(body, ":")
		if !ok || !sep || !valid(*r.Write, flag+","+caller) {
			return "", fault("unavailable", "无线接收状态或调用者不可核对")
		}
		s = flag + "," + caller
	}
	return s, nil
}
func (d device) put(k, v string) error {
	if k == class+"wireless/rx_disable" {
		fields := strings.Split(v, ",")
		if len(fields) != 2 {
			return fault("invalid", "无线接收格式")
		}
		v = "disable=" + fields[0] + "callname=" + fields[1]
	}
	if k == plcVote {
		k = class + "common/plc"
		v = "buck=" + v
	}
	if key, ok := strings.CutPrefix(k, "setting:"); ok {
		_, e := d.run("settings", "--user", "0", "put", "system", key, v)
		return e
	}
	f, e := os.OpenFile(d.path(k), os.O_WRONLY|os.O_TRUNC, 0)
	if e != nil {
		return e
	}
	_, e = f.WriteString(v + "\n")
	ce := f.Close()
	if e != nil {
		return e
	}
	return ce
}
func (d device) apply(k, v string) error {
	if g, ok := strings.CutPrefix(k, "force:"); ok {
		a := strings.Split(v, ",")
		if len(a) != 2 {
			return fault("invalid", "错误投票快照")
		}
		p := votesDir + "/" + g + "/"
		if a[0] == "0" {
			if e := d.put(p+"force_active", "0"); e != nil {
				return e
			}
		}
		old := d.read(p + "force_val")
		if old == nil {
			return fault("unavailable", "不可读")
		}
		if *old != a[1] {
			if e := d.put(p+"force_val", a[1]); e != nil {
				return e
			}
		}
		if a[0] == "1" {
			if e := d.put(p+"force_active", "1"); e != nil {
				return e
			}
		}
	} else if e := d.put(k, v); e != nil {
		return e
	}
	for i := 0; i < 4; i++ {
		s, e := d.current(k)
		if e == nil && s == v {
			return nil
		}
		if i < 3 {
			time.Sleep(80 * time.Millisecond)
		}
	}
	return fault("io", "写后回读不匹配")
}
func drop(j *book, k string) {
	delete(j.Entries, k)
	for i, v := range j.Order {
		if v == k {
			j.Order = append(j.Order[:i], j.Order[i+1:]...)
			return
		}
	}
}
func owned(k, s string, en entry) bool {
	if s == en.Target || en.Pending && s == en.Before {
		return true
	}
	if en.Pending && strings.HasPrefix(k, "force:") {
		a := strings.Split(en.Before, ",")
		b := strings.Split(en.Target, ",")
		if len(a) == 2 && len(b) == 2 {
			return s == a[0]+","+b[1] || s == b[0]+","+a[1]
		}
	}
	return false
}
func (d device) mutate(k, want string) (any, error) {
	before, e := d.current(k)
	if e != nil {
		return nil, e
	}
	j, e := d.book()
	if e != nil {
		return nil, e
	}
	old, had := j.Entries[k]
	if had && (old.Pending || old.Target != before) {
		return nil, fault("conflict", "先核对 journal，已有外部改写或中断事务")
	}
	if want == before {
		return object{"actual": before, "changed": false}, nil
	}
	en := entry{Initial: before, Before: before, Target: want, Pending: true}
	if had {
		en.Initial = old.Initial
	} else {
		j.Order = append(j.Order, k)
	}
	// An observed value must be expressible through the same store on rollback.
	r, node := nodes[k]
	if key, setting := strings.CutPrefix(k, "setting:"); setting {
		r, node = settingRule(key), true
	}
	if node && !valid(r, before) {
		return nil, fault("unsupported", "原值不能写回；拒绝开启不可精确恢复的事务")
	}
	j.Entries[k] = en
	if e = d.save(j); e != nil {
		return nil, e
	}
	if e = d.apply(k, want); e != nil {
		s, re := d.current(k)
		if re != nil || !owned(k, s, en) {
			return nil, fault("conflict", "不能确认部分写入的归属，保留日志")
		}
		if s != before {
			if re = d.apply(k, before); re != nil {
				return nil, fault("rollback", re.Error())
			}
		}
		if had {
			j.Entries[k] = old
		} else {
			drop(&j, k)
		}
		if se := d.save(j); se != nil {
			return nil, fault("rollback", se.Error())
		}
		return nil, e
	}
	en.Pending = false
	j.Entries[k] = en
	if e = d.save(j); e != nil {
		return nil, e
	}
	return object{"actual": want, "changed": true}, nil
}
func (d device) restore() (any, error) {
	j, e := d.book()
	if e != nil {
		return nil, e
	}
	results := map[string]string{}
	keys := append([]string(nil), j.Order...)
	for i := len(keys) - 1; i >= 0; i-- {
		k := keys[i]
		en := j.Entries[k]
		s, e := d.current(k)
		if e != nil {
			results[k] = e.Error()
			continue
		}
		if s != en.Initial {
			if !owned(k, s, en) {
				results[k] = "conflict"
				continue
			}
			// Record both sides before starting the inverse operation.
			en.Before = s
			en.Target = en.Initial
			en.Pending = true
			j.Entries[k] = en
			if e = d.save(j); e != nil {
				return nil, e
			}
			if e = d.apply(k, en.Initial); e != nil {
				results[k] = "rollback: " + e.Error()
				continue
			}
		}
		drop(&j, k)
		if e = d.save(j); e != nil {
			return nil, e
		}
		results[k] = "restored"
	}
	return object{"complete": len(j.Entries) == 0, "results": results}, nil
}
func (d device) forceChange(g, s string, release bool) (any, error) {
	r, ok := forceRules[g]
	if !ok {
		return nil, fault("unsupported", "此组未核实安全写方向")
	}
	now, e := d.current("force:" + g)
	if e != nil {
		return nil, e
	}
	if release {
		s = "0," + strings.Split(now, ",")[1]
	} else {
		if !valid(r, s) {
			return nil, fault("invalid", fmt.Sprintf("%s 范围 %d..%d", g, r.Min, r.Max))
		}
		if g == "FV_MIN" || g == "FV_MAX" {
			status, e := d.value(votesDir + "/" + g + "/status")
			if e != nil {
				return nil, e
			}
			m := effectiveRE.FindStringSubmatch(status)
			if len(m) != 4 || m[1] == "none" {
				return nil, fault("unavailable", "缺少当前有效电压")
			}
			target, _ := strconv.Atoi(s)
			effective, e := strconv.Atoi(m[3])
			if e != nil || target > effective {
				return nil, fault("invalid", "仅允许降低当前有效浮充电压")
			}
		}
		s = "1," + s
	}
	return d.mutate("force:"+g, s)
}
func (d device) releaseAll() (any, error) {
	names, e := d.groups()
	if e != nil {
		return nil, e
	}
	sort.Strings(names)
	m := map[string]any{}
	ok := true
	for _, g := range names {
		if _, yes := forceRules[g]; !yes {
			continue
		}
		a, e := d.forceChange(g, "", true)
		if e != nil {
			m[g] = e.Error()
			ok = false
		} else {
			m[g] = a
		}
	}
	return object{"complete": ok, "results": m}, nil
}
