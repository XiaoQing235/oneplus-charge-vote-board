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
	"unicode/utf8"
)

var overlayRoots = []string{"/odm/etc", "/vendor/etc", "/my_product/etc", "/system_ext/etc", "/product/etc"}
var resourceID = regexp.MustCompile("^[a-f0-9]{64}$")

type overlay struct {
	Path     string
	Original string
	Data     string
}

func digestBytes(b []byte) string { return fmt.Sprintf("%x", sha256.Sum256(b)) }

func isSupportedConfigExt(k string) bool {
	for _, ext := range []string{".conf", ".cfg", ".xml", ".json", ".txt"} {
		if strings.HasSuffix(k, ext) {
			return true
		}
	}
	return false
}

func (d device) resolveOverlayPath(k string, allowDedicated bool) (string, error) {
	root := ""
	for _, r := range overlayRoots {
		if strings.HasPrefix(k, r+"/") {
			root = r
			break
		}
	}
	if root == "" {
		return "", fault("invalid", "目标不在扩展配置目录")
	}
	if !allowDedicated && (k == target || k == "/odm/etc/charge.cfg") {
		return "", fault("invalid", "请使用专用热控或 charge.cfg 槽位操作此文件")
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
	if e != nil || !st.Mode().IsRegular() || !isSupportedConfigExt(k) {
		return "", fault("invalid", "目标文件格式不支持")
	}
	return p, nil
}

func (d device) resourcePath(k string) (string, error) {
	return d.resolveOverlayPath(k, false)
}

func (d device) resources(filter string) (any, error) {
	out := []object{}
	m := d.read("/proc/self/mountinfo")
	needle := strings.ToLower(strings.TrimSpace(filter))
	for _, domain := range overlayRoots {
		root := d.path(domain)
		if _, e := os.Stat(root); os.IsNotExist(e) {
			continue
		}
		err := filepath.WalkDir(root, func(p string, i fs.DirEntry, e error) error {
			if e != nil {
				return nil
			}
			if !i.Type().IsRegular() {
				return nil
			}
			rel, e := filepath.Rel(root, p)
			if e != nil {
				return nil
			}
			k := domain + "/" + filepath.ToSlash(rel)
			if needle != "" && !strings.Contains(strings.ToLower(k), needle) {
				return nil
			}
			if _, e = d.resourcePath(k); e != nil {
				return nil
			}
			_, e = os.Stat(d.overlayPath(k))
			id := digestBytes([]byte(k))
			out = append(out, object{
				"key":               k,
				"id":                id,
				"staged":            e == nil,
				"mounted":           m != nil && strings.Contains(*m, " "+k+" "),
				"quarantinedDigest": d.read(stateDir + "/boot/res-" + id + ".quarantine"),
				"consumerVerified":  false,
			})
			return nil
		})
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}

func (d device) readResource(q request) (any, error) {
	p, e := d.resolveOverlayPath(q.Key, true)
	if e != nil {
		return nil, e
	}
	mode := q.Name
	if mode == "" {
		mode = "active"
	}
	id := digestBytes([]byte(q.Key))
	mounts := d.read("/proc/self/mountinfo")
	mounted := mounts != nil && strings.Contains(*mounts, " "+q.Key+" ")
	var raw []byte
	staged := false
	var quarantined *string

	switch q.Key {
	case target:
		_, se := os.Stat(d.path(stateDir + "/boot/thermal.xml"))
		staged = se == nil
		quarantined = d.read(stateDir + "/boot/thermal.quarantine")
		if mode == "staged" {
			s, err := readBytes(d.path(stateDir+"/boot/thermal.xml"), 1024*1024)
			if err != nil {
				return nil, err
			}
			raw = []byte(s)
		}
	case "/odm/etc/charge.cfg":
		_, se := os.Stat(d.path(stateDir + "/boot/charge.cfg"))
		staged = se == nil
		quarantined = d.read(stateDir + "/boot/cfg.quarantine")
		if mode == "staged" {
			s, err := readBytes(d.path(stateDir+"/boot/charge.cfg"), 1024*1024)
			if err != nil {
				return nil, err
			}
			raw = []byte(s)
		}
	default:
		_, se := os.Stat(d.overlayPath(q.Key))
		staged = se == nil
		quarantined = d.read(stateDir + "/boot/res-" + id + ".quarantine")
		if mode == "staged" {
			b, err := os.ReadFile(d.overlayPath(q.Key))
			if err != nil {
				return nil, err
			}
			var o overlay
			if json.Unmarshal(b, &o) != nil {
				return nil, fault("conflict", "暂存记录损坏")
			}
			dec, err := base64.StdEncoding.DecodeString(o.Data)
			if err != nil {
				return nil, fault("conflict", "暂存内容损坏")
			}
			raw = dec
		}
	}

	if mode == "active" {
		s, err := readBytes(p, 1024*1024)
		if err != nil {
			return nil, err
		}
		raw = []byte(s)
	} else if mode != "staged" {
		return nil, fault("invalid", "name 仅支持 active 或 staged")
	}

	res := object{
		"key":               q.Key,
		"id":                id,
		"mode":              mode,
		"size":              len(raw),
		"sha256":            digestBytes(raw),
		"mounted":           mounted,
		"staged":            staged,
		"quarantinedDigest": quarantined,
		"base64":            base64.StdEncoding.EncodeToString(raw),
	}
	if utf8.Valid(raw) {
		res["text"] = string(raw)
	}
	return res, nil
}

func (d device) overlayPath(k string) string {
	return d.path(stateDir + "/boot/resources/" + digestBytes([]byte(k)) + ".json")
}

func (d device) decodeResource(path, data, invalidMessage string) ([]byte, error) {
	raw, err := base64.StdEncoding.DecodeString(data)
	if err != nil || len(raw) == 0 || len(raw) > 524288 {
		return nil, fault("invalid", invalidMessage)
	}
	if strings.HasSuffix(path, ".xml") {
		return raw, d.validateXML(raw)
	}
	return raw, nil
}

func (d device) resource(cmd string, q request) (any, error) {
	p, e := d.resourcePath(q.Key)
	if e != nil {
		return nil, e
	}
	if cmd == "clear_resource" {
		return "next_boot", removeIfPresent(d.overlayPath(q.Key))
	}
	if _, e = d.decodeResource(q.Key, q.Value, "需要最多 512 KiB 的 base64 数据"); e != nil {
		return nil, e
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
	raw, e := d.decodeResource(o.Path, o.Data, "资源内容损坏")
	if e != nil {
		return e
	}
	if e = atomicFile(filepath.Join(d.module, ".res-"+id+".stage"), raw); e != nil {
		return e
	}
	return atomicFile(filepath.Join(d.module, ".res-"+id+".meta"), []byte(o.Path+"\n"+o.Original+"\n"))
}
