package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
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

type writeOpts struct {
	Track      bool
	ForceWrite bool
	NoVerify   bool
}

func defaultWriteOpts(q request) writeOpts {
	track := true
	if q.Track != nil {
		track = *q.Track
	}
	return writeOpts{
		Track:      track,
		ForceWrite: q.ForceWrite,
		NoVerify:   q.NoVerify,
	}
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

func (d device) clearJournal(key string) (any, error) {
	j, e := d.book()
	if e != nil {
		// If journal is corrupted and caller asked to clear everything, wipe it.
		if key == "" {
			if re := removeIfPresent(d.path(stateDir + "/journal.json")); re != nil {
				return nil, re
			}
			return object{"cleared": "all"}, nil
		}
		return nil, e
	}
	if key == "" {
		j.Entries = map[string]entry{}
		j.Order = []string{}
		if e = d.save(j); e != nil {
			return nil, e
		}
		return object{"cleared": "all"}, nil
	}
	k := canonical(key)
	drop(&j, k)
	if e = d.save(j); e != nil {
		return nil, e
	}
	return object{"cleared": k, "remaining": len(j.Entries)}, nil
}

func integer(s string, a, b int) bool {
	n, e := strconv.Atoi(s)
	return e == nil && strconv.Itoa(n) == s && n >= a && n <= b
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
		if !d.groupExists(g) {
			return "", fault("unsupported", "投票组不存在")
		}
		p := votesDir + "/" + g + "/"
		a, e := d.value(p + "force_active")
		if e != nil {
			return "", e
		}
		v, e := d.value(p + "force_val")
		if !integer(a, 0, 1) || !integer(v, 0, 4294967295) {
			return "", fault("unavailable", "无有效原始投票快照")
		}
		return a + "," + v, e
	}
	if key, yes := strings.CutPrefix(k, "setting:"); yes {
		return d.settingState(key)
	}
	if prop, yes := strings.CutPrefix(k, "prop:"); yes {
		if !propName.MatchString(prop) {
			return "", fault("invalid", "属性名无效")
		}
		return d.run("getprop", prop)
	}
	if _, e := d.describe(k); e != nil {
		return "", e
	}
	return d.value(k)
}

func (d device) put(k, v string) error {
	if k == plcVote {
		k = class + "common/plc"
		v = "buck=" + v
	}
	if key, ok := strings.CutPrefix(k, "setting:"); ok {
		ns, name, valid := settingParts(key)
		if !valid {
			return fault("invalid", "无效设置名")
		}
		if v == absentSetting {
			_, e := d.run("settings", "--user", "0", "delete", ns, name)
			return e
		}
		_, e := d.run("settings", "--user", "0", "put", ns, name, v)
		return e
	}
	if prop, ok := strings.CutPrefix(k, "prop:"); ok {
		if !propName.MatchString(prop) {
			return fault("invalid", "属性名无效")
		}
		_, e := d.run("setprop", prop, v)
		return e
	}
	if isBlockedKernelPath(k, true) {
		return fault("unavailable", "路径禁止写入")
	}
	resolved, st, e := d.resolve(k)
	if e != nil {
		return e
	}
	if !st.Mode().IsRegular() {
		return fault("invalid", "需要常规节点")
	}
	f, e := os.OpenFile(resolved, os.O_WRONLY|os.O_TRUNC, 0)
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

func readbackMatches(k, got, want string) bool {
	if got == want {
		return true
	}
	// Some kernel sysfs show() implementations append read-only trailing CSV fields
	// (e.g. slow_chg_en accepts "a,b,c" and reads back "a,b,c,status").
	if strings.HasPrefix(k, "/sys/") && strings.HasPrefix(got, want+",") {
		return true
	}
	return false
}

func (d device) apply(k, v string, verify bool) error {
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
	if !verify {
		return nil
	}
	for i := 0; i < 4; i++ {
		s, e := d.current(k)
		if e == nil && readbackMatches(k, s, v) {
			return nil
		}
		if i < 3 {
			time.Sleep(60 * time.Millisecond)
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
	if readbackMatches(k, s, en.Target) || (en.Pending && readbackMatches(k, s, en.Before)) {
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
	return d.mutateWithOpts(k, want, writeOpts{Track: true})
}

func (d device) mutateWithOpts(k, want string, opts writeOpts) (any, error) {
	before, e := d.current(k)
	if e != nil {
		return nil, e
	}
	if !opts.Track {
		if readbackMatches(k, before, want) {
			return object{"actual": before, "changed": false, "tracked": false}, nil
		}
		if e = d.apply(k, want, !opts.NoVerify); e != nil {
			return nil, e
		}
		actual, _ := d.current(k)
		if actual == "" {
			actual = want
		}
		return object{"actual": actual, "changed": true, "tracked": false}, nil
	}
	j, e := d.book()
	if e != nil {
		return nil, e
	}
	old, had := j.Entries[k]
	externalChanged := had && (old.Pending || !readbackMatches(k, before, old.Target))
	if externalChanged && !opts.ForceWrite {
		return nil, fault("conflict", "已有外部改写或中断事务（可传入 forceWrite 或执行 clear_journal 清除）")
	}
	if readbackMatches(k, before, want) {
		if externalChanged {
			old.Before = before
			old.Target = want
			old.Pending = false
			j.Entries[k] = old
			_ = d.save(j)
		}
		return object{"actual": before, "changed": false, "externalChanged": externalChanged}, nil
	}
	en := entry{Initial: before, Before: before, Target: want, Pending: true}
	if had {
		en.Initial = old.Initial
	} else {
		j.Order = append(j.Order, k)
	}
	j.Entries[k] = en
	if e = d.save(j); e != nil {
		return nil, e
	}
	if e = d.apply(k, want, !opts.NoVerify); e != nil {
		s, re := d.current(k)
		if re != nil || !owned(k, s, en) {
			return nil, fault("conflict", "不能确认部分写入的归属，保留日志")
		}
		if s != before {
			if re = d.apply(k, before, true); re != nil {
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
	return object{"actual": want, "changed": true, "externalChanged": externalChanged}, nil
}

func (d device) restore(force bool) (any, error) {
	j, e := d.book()
	if e != nil {
		return nil, e
	}
	results := map[string]string{}
	keys := append([]string(nil), j.Order...)
	for i := len(keys) - 1; i >= 0; i-- {
		k := keys[i]
		en := j.Entries[k]
		if strings.HasPrefix(k, "command:") {
			if force {
				drop(&j, k)
				_ = d.save(j)
				results[k] = "cleared"
			} else {
				results[k] = "manual: command has no verified inverse"
			}
			continue
		}
		s, e := d.current(k)
		if e != nil {
			results[k] = e.Error()
			continue
		}
		if !readbackMatches(k, s, en.Initial) {
			if !force && !owned(k, s, en) {
				results[k] = "conflict"
				continue
			}
			en.Before = s
			en.Target = en.Initial
			en.Pending = true
			j.Entries[k] = en
			if e = d.save(j); e != nil {
				return nil, e
			}
			if e = d.apply(k, en.Initial, true); e != nil {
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

func (d device) forceChange(g, s string, release bool, opts writeOpts) (any, error) {
	if !d.groupExists(g) {
		return nil, fault("invalid", "投票组不存在")
	}
	now, e := d.current("force:" + g)
	if e != nil {
		return nil, e
	}
	if release {
		s = "0," + strings.Split(now, ",")[1]
	} else {
		if !integer(s, 0, 4294967295) {
			return nil, fault("invalid", "驱动使用 u32")
		}
		s = "1," + s
	}
	return d.mutateWithOpts("force:"+g, s, opts)
}

func (d device) releaseAll(opts writeOpts) (any, error) {
	names, e := d.groups()
	if e != nil {
		return nil, e
	}
	m := map[string]any{}
	ok := true
	for _, g := range names {
		// Only touch groups that actually expose force_active/force_val.
		if _, _, err := d.resolve(votesDir + "/" + g + "/force_active"); err != nil {
			continue
		}
		a, e := d.forceChange(g, "", true, opts)
		if e != nil {
			m[g] = e.Error()
			ok = false
		} else {
			m[g] = a
		}
	}
	return object{"complete": ok, "results": m}, nil
}
