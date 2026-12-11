package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

type failure struct{ code, msg string }

func (e failure) Error() string    { return e.msg }
func fault(code, msg string) error { return failure{code, msg} }
func smallRead(p string, limit int64) (string, error) {
	s, e := readBytes(p, limit)
	return strings.TrimSpace(s), e
}
func readBytes(p string, limit int64) (string, error) {
	f, e := os.Open(p)
	if e != nil {
		return "", e
	}
	defer f.Close()
	b, e := io.ReadAll(io.LimitReader(f, limit+1))
	if e != nil {
		return "", e
	}
	if int64(len(b)) > limit {
		return "", fault("invalid", "内容超过大小限制")
	}
	return string(b), nil
}

var commands = strings.Fields("capabilities snapshot read_batch inspect votable_detail journal force release release_all restore_all write profiles save_profile get_profile delete_profile stage_thermal clear_thermal stage_driver vote")
var writes = strings.Fields("write vote force release release_all restore_all save_profile delete_profile stage_thermal clear_thermal stage_driver")

type request struct {
	Key   string   `json:"key"`
	Keys  []string `json:"keys"`
	Group string   `json:"group"`
	Name  string   `json:"name"`
	Value string   `json:"value"`
}

var profileName = regexp.MustCompile("^[a-zA-Z0-9_-]{1,48}$")

func (d device) api(cmd string, q request) (any, error) {
	if member(writes, cmd) {
		m, _ := d.run("getprop", "ro.product.model")
		f, _ := d.run("getprop", "ro.build.display.id")
		if m != "PLR110" || f != fw {
			return nil, fault("unavailable", "固件或机型不匹配")
		}
	}
	switch cmd {
	case "capabilities":
		return d.capabilities(), nil
	case "snapshot":
		return d.snapshot(), nil
	case "inspect":
		r, ok := d.catalog()[q.Key]
		if !ok {
			return nil, fault("invalid", "未列入能力清单")
		}
		return r, nil
	case "read_batch":
		if len(q.Keys) == 0 || len(q.Keys) > 128 {
			return nil, fault("invalid", "批次长度须为 1..128")
		}
		cat := d.catalog()
		m := object{}
		for _, k := range q.Keys {
			if r, ok := cat[k]; !ok || !r.Read {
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
	case "votable_detail":
		names, e := d.groups()
		if e != nil {
			return nil, e
		}
		if !member(names, q.Group) {
			return nil, fault("invalid", "未知组")
		}
		return d.group(q.Group, true), nil
	case "journal":
		return d.book()
	case "restore_all":
		return d.restore()
	case "release_all":
		return d.releaseAll()
	case "force", "release":
		return d.forceChange(q.Group, q.Value, cmd == "release")
	case "write":
		r, ok := d.catalog()[q.Key]
		if !ok || r.Write == nil {
			return nil, fault("unsupported", "无可恢复的写接口")
		}
		if !valid(*r.Write, q.Value) {
			return nil, fault("invalid", "参数越界或格式有误")
		}
		if r.Write.Format == "rx" {
			cur, e := d.current(q.Key)
			if e != nil {
				return nil, e
			}
			if strings.Split(cur, ",")[1] != strings.Split(q.Value, ",")[1] {
				return nil, fault("invalid", "须保留当前调用者")
			}
		}
		if r.Write.Format == "limit" {
			s, e := d.value(q.Key)
			a := strings.Split(s, ",")
			if e != nil || len(a) != 5 || strings.Split(q.Value, ",")[4] != a[4] {
				return nil, fault("invalid", "请保留原调用者字段")
			}
		}
		return d.mutate(q.Key, q.Value)
	case "stage_thermal":
		if e := d.validateXML([]byte(q.Value)); e != nil {
			return nil, e
		}
		return "next_boot", atomicFile(d.path(stateDir+"/boot/thermal.xml"), []byte(q.Value))
	case "clear_thermal":
		return "next_boot", removeIfPresent(d.path(stateDir + "/boot/thermal.xml"))
	case "stage_driver":
		return "next_preinit", d.driverMode(q.Value)
	case "profiles":
		list, e := os.ReadDir(d.path(stateDir + "/profiles"))
		if e != nil && !errors.Is(e, os.ErrNotExist) {
			return nil, e
		}
		names := []string{}
		for _, f := range list {
			n, ok := strings.CutSuffix(f.Name(), ".json")
			if ok && f.Type().IsRegular() && profileName.MatchString(n) {
				names = append(names, n)
			}
		}
		return names, nil
	case "save_profile", "get_profile", "delete_profile":
		if !profileName.MatchString(q.Name) {
			return nil, fault("invalid", "预设名无效")
		}
		p := d.path(stateDir + "/profiles/" + q.Name + ".json")
		if cmd == "delete_profile" {
			return "deleted", removeIfPresent(p)
		}
		if cmd == "get_profile" {
			return smallRead(p, 256*1024)
		}
		if len(q.Value) > 256*1024 || !json.Valid([]byte(q.Value)) {
			return nil, fault("invalid", "预设须为有效 JSON，最大 256 KiB")
		}
		return "saved", atomicFile(p, []byte(q.Value))
	case "vote":
		if q.Group != "PLC_FORCE_BUCK" {
			return nil, fault("unsupported", "没有此组的普通客户端写入口")
		}
		if !integer(q.Value, 0, 1) {
			return nil, fault("invalid", "buck 仅支持 0 或 1")
		}
		return d.mutate(plcVote, q.Value)
	default:
		return nil, fault("invalid", "未知命令")
	}
}
func execute() (any, error) {
	if len(os.Args) != 2 {
		return nil, fault("invalid", "需要一个命令参数")
	}
	exe, e := os.Executable()
	if e != nil {
		return nil, e
	}
	d := device{"/", filepath.Dir(filepath.Dir(exe)), run}
	cmd := os.Args[1]
	if cmd == "boot_prepare" {
		raw, e := readBytes(d.path(stateDir+"/boot/thermal.xml"), 512*1024)
		if e != nil {
			return nil, e
		}
		if e = d.validateXML([]byte(raw)); e != nil {
			return nil, e
		}
		return nil, atomicFile(filepath.Join(d.module, ".thermal.stage"), []byte(raw))
	}
	if cmd == "boot_sync_mode" {
		return nil, d.syncMode()
	}
	b, e := io.ReadAll(io.LimitReader(os.Stdin, 524289))
	if e != nil {
		return nil, e
	}
	if len(b) > 524288 {
		return nil, fault("invalid", "输入超过 512 KiB")
	}
	var q request
	if len(strings.TrimSpace(string(b))) != 0 {
		dec := json.NewDecoder(strings.NewReader(string(b)))
		dec.DisallowUnknownFields()
		if strings.TrimSpace(string(b))[0] != '{' || !json.Valid(b) {
			return nil, fault("invalid", "需要单个 JSON 对象")
		}
		if e = dec.Decode(&q); e != nil {
			return nil, fault("invalid", e.Error())
		}
	}
	return d.api(cmd, q)
}
func main() {
	v, e := execute()
	if e != nil {
		code := "io"
		var f failure
		if errors.As(e, &f) {
			code = f.code
		}
		json.NewEncoder(os.Stdout).Encode(object{"ok": false, "code": code, "error": e.Error()})
		os.Exit(1)
	}
	if e = json.NewEncoder(os.Stdout).Encode(object{"ok": true, "data": v}); e != nil {
		fmt.Fprintln(os.Stderr, e)
		os.Exit(1)
	}
}
