package main

import (
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"regexp"
	"strings"
)

const profileRoot = "/odm/etc/temperature_profile"

var overlayRoots = []string{"/odm/etc", "/vendor/etc", "/my_product/etc"}
var resourceID = regexp.MustCompile("^[a-f0-9]{64}$")

type overlay struct {
	Path     string
	Original string
	Data     string
}

func digestBytes(b []byte) string { return fmt.Sprintf("%x", sha256.Sum256(b)) }
func (d device) resourcePath(k string) (string, error) {
	root := ""
	for _, r := range overlayRoots {
		if strings.HasPrefix(k, r+"/") {
			root = r
			break
		}
	}
	if root == "" || k == target || k == "/odm/etc/charge.cfg" {
		return "", fault("invalid", "目标不在扩展配置目录")
	}
	p := d.path(root)
	for _, part := range strings.Split(strings.TrimPrefix(k, root+"/"), "/") {
		if !component.MatchString(part) || part == "." || part == ".." {
			return "", fault("invalid", "资源路径无效")
		}
		p = filepath.Join(p, part)
		st, e := os.Lstat(p)
		if e != nil {
			return "", e
		}
		if st.Mode()&os.ModeSymlink != 0 {
			return "", fault("invalid", "拒绝资源重定向")
		}
	}
	st, e := os.Stat(p)
	if e != nil || !st.Mode().IsRegular() || !(strings.HasSuffix(k, ".conf") || strings.HasSuffix(k, ".cfg") || strings.HasSuffix(k, ".xml")) {
		return "", fault("invalid", "目标文件格式不支持")
	}
	return p, nil
}
func (d device) resources() (any, error) {
	out := []object{}
	m := d.read("/proc/self/mountinfo")
	for _, domain := range overlayRoots {
		root := d.path(domain)
		if _, e := os.Stat(root); os.IsNotExist(e) {
			continue
		}
		err := filepath.WalkDir(root, func(p string, i fs.DirEntry, e error) error {
			if e != nil {
				return e
			}
			if !i.Type().IsRegular() {
				return nil
			}
			rel, e := filepath.Rel(root, p)
			if e != nil {
				return e
			}
			k := domain + "/" + filepath.ToSlash(rel)
			if _, e = d.resourcePath(k); e != nil {
				return nil
			}
			_, e = os.Stat(d.overlayPath(k))
			id := digestBytes([]byte(k))
			out = append(out, object{"key": k, "staged": e == nil, "mounted": m != nil && strings.Contains(*m, " "+k+" "), "quarantinedDigest": d.read(stateDir + "/boot/res-" + id + ".quarantine"), "consumerVerified": false})
			return nil
		})
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}
func (d device) overlayPath(k string) string {
	return d.path(stateDir + "/boot/resources/" + digestBytes([]byte(k)) + ".json")
}
func (d device) resource(cmd string, q request) (any, error) {
	p, e := d.resourcePath(q.Key)
	if e != nil {
		return nil, e
	}
	if cmd == "clear_resource" {
		return "next_boot", removeIfPresent(d.overlayPath(q.Key))
	}
	raw, e := base64.StdEncoding.DecodeString(q.Value)
	if e != nil || len(raw) == 0 || len(raw) > 524288 {
		return nil, fault("invalid", "需要最多 512 KiB 的 base64 数据")
	}
	if strings.HasSuffix(q.Key, ".xml") {
		if e = d.validateXML(raw); e != nil {
			return nil, e
		}
	}
	var original string
	b, e := os.ReadFile(d.overlayPath(q.Key))
	if e == nil {
		var old overlay
		if json.Unmarshal(b, &old) != nil || old.Path != q.Key || !resourceID.MatchString(old.Original) {
			return nil, fault("conflict", "原始配置摘要记录损坏")
		}
		original = old.Original
	} else if os.IsNotExist(e) {
		m := d.read("/proc/self/mountinfo")
		if m == nil || strings.Contains(*m, " "+q.Key+" ") {
			return nil, fault("unavailable", "当前视图无法验证原厂文件")
		}
		stock, e := readBytes(p, 2*1024*1024)
		if e != nil {
			return nil, e
		}
		original = digestBytes([]byte(stock))
	} else {
		return nil, e
	}
	data, e := json.Marshal(overlay{q.Key, original, q.Value})
	if e != nil {
		return nil, e
	}
	return object{"activation": "next_boot", "consumerVerified": false}, atomicFile(d.overlayPath(q.Key), data)
}
func (d device) prepareResource(id string) error {
	if !resourceID.MatchString(id) {
		return fault("invalid", "资源 ID 不合法")
	}
	text, e := readBytes(d.path(stateDir+"/boot/resources/"+id+".json"), 1048576)
	if e != nil {
		return e
	}
	var o overlay
	if json.Unmarshal([]byte(text), &o) != nil || id != digestBytes([]byte(o.Path)) || !resourceID.MatchString(o.Original) {
		return fault("invalid", "槽位记录损坏")
	}
	if _, e = d.resourcePath(o.Path); e != nil {
		return e
	}
	raw, e := base64.StdEncoding.DecodeString(o.Data)
	if e != nil || len(raw) == 0 || len(raw) > 524288 {
		return fault("invalid", "资源内容损坏")
	}
	if strings.HasSuffix(o.Path, ".xml") {
		if e = d.validateXML(raw); e != nil {
			return e
		}
	}
	if e = atomicFile(filepath.Join(d.module, ".res-"+id+".stage"), raw); e != nil {
		return e
	}
	return atomicFile(filepath.Join(d.module, ".res-"+id+".meta"), []byte(o.Path+"\n"+o.Original+"\n"))
}
