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

var commands = strings.Fields("read_dt getprop dmesg_charge resources stage_resource clear_resource capabilities snapshot list_dir read_thermal read_batch inspect votable_detail journal force release release_all restore_all write write_raw batch stage_cfg clear_cfg profiles save_profile get_profile delete_profile stage_thermal clear_thermal stage_driver vote")
var writes = strings.Fields("stage_resource clear_resource stage_cfg clear_cfg write_raw batch write vote force release release_all restore_all save_profile delete_profile stage_thermal clear_thermal stage_driver")

type request struct {
	Opaque bool      `json:"opaque"`
	Ops    []request `json:"ops"`
	Op     string    `json:"op"`
	Key    string    `json:"key"`
	Keys   []string  `json:"keys"`
	Group  string    `json:"group"`
	Name   string    `json:"name"`
	Value  string    `json:"value"`
}

var profileName = regexp.MustCompile("^[a-zA-Z0-9_-]{1,48}$")

func (d device) api(cmd string, q request) (any, error) {
	q.Key = canonical(q.Key)
	if member(writes, cmd) {
		m, _ := d.run("getprop", "ro.product.model")
		f, _ := d.run("getprop", "ro.build.display.id")
		if m != "PLR110" || f != fw {
			return nil, fault("unavailable", "固件或机型不匹配")
		}
	}
	switch cmd {
	case "getprop", "dmesg_charge", "read_dt":
		return d.diagnostic(cmd, q)
	case "capabilities":
		return d.capabilities(), nil
	case "snapshot":
		return d.snapshot(), nil
	case "resources":
		return d.resources()
	case "stage_resource", "clear_resource":
		return d.resource(cmd, q)
	case "list_dir":
		return d.listDir(q.Key)
	case "inspect":
		return d.describe(q.Key)
	case "read_thermal":
		if q.Name == "stock" {
			return readBytes(filepath.Join(d.module, "stock.xml"), 524288)
		}
		if q.Name == "staged" {
			return readBytes(d.path(stateDir+"/boot/thermal.xml"), 524288)
		}
		return readBytes(d.path(target), 524288)
	case "batch":
		return d.batch(q.Ops)
	case "read_batch":
		if len(q.Keys) == 0 || len(q.Keys) > 128 {
			return nil, fault("invalid", "批次长度须为 1..128")
		}

		m := object{}
		for _, k := range q.Keys {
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
	case "write", "write_raw":
		return d.writeRaw(q)
	case "stage_cfg", "clear_cfg":
		return d.cfg(cmd, q)
	case "stage_thermal":
		if e := d.validateXML([]byte(q.Value)); e != nil {
			return nil, e
		}
		candidate, e := os.CreateTemp(d.module, ".test-thermal-")
		if e != nil {
			return nil, e
		}
		path := candidate.Name()
		defer os.Remove(path)
		_, e = candidate.WriteString(q.Value)
		closeErr := candidate.Close()
		if e != nil {
			return nil, e
		}
		if closeErr != nil {
			return nil, closeErr
		}
		if _, e = d.run("sh", filepath.Join(d.module, "test-thermal.sh"), path); e != nil {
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
			if !d.groupExists(q.Group) || !d.canWrite(votesDir+"/"+q.Group+"/vote") {
				return nil, fault("unsupported", "驱动未导出普通投票入口")
			}
			q.Key = votesDir + "/" + q.Group + "/vote"
			return d.writeRaw(q)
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
	if cmd == "boot_prepare" || cmd == "boot_sync_mode" || cmd == "boot_resource" {
		m, _ := d.run("getprop", "ro.product.model")
		f, _ := d.run("getprop", "ro.build.display.id")
		if m != "PLR110" || f != fw {
			return nil, fault("unavailable", "机型或固件不匹配")
		}
	}
	if cmd == "boot_resource" {
		return nil, d.prepareResource(os.Getenv("PLR_RESOURCE_ID"))
	}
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
	b, e := io.ReadAll(io.LimitReader(os.Stdin, 2*1024*1024+1))
	if e != nil {
		return nil, e
	}
	if len(b) > 2*1024*1024 {
		return nil, fault("invalid", "输入超过 2 MiB")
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
