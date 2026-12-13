package main

import (
	"fmt"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strings"
)

// Suggested quick-entry roots exposed in capabilities for UI convenience.
var domains = strings.Fields(
	"/sys/class/oplus_chg /sys/class/power_supply /sys/class/oplus_mms /sys/class/typec /sys/class/thermal " +
		"/proc/oplus-votable /proc/charger /proc/shell-temp " + dtRoot + " " + paramRoot,
)

// Open kernel/hardware roots actually permitted by resolve().
var openRoots = []string{"/sys", "/proc"}

var component = regexp.MustCompile(`^[A-Za-z0-9_.,#:@+~=% -]{1,200}$`)
var settingName = regexp.MustCompile(`^[a-zA-Z0-9_.:/-]{1,200}$`)
var propName = regexp.MustCompile(`^[a-zA-Z0-9_.-]{1,160}$`)
var procBlocked = regexp.MustCompile(`^/proc/([0-9]+|self|thread-self)/(mem|pagemap|clear_refs|attr/|$)`)

func settingParts(k string) (string, string, bool) {
	ns, name, split := strings.Cut(k, ":")
	if !split {
		name = k
		ns = "system"
	}
	if ns != "system" && ns != "global" && ns != "secure" {
		return "", "", false
	}
	return ns, name, settingName.MatchString(name)
}

func canonical(k string) string { return strings.Replace(k, "setting:system:", "setting:", 1) }

func isBlockedKernelPath(k string, forWrite bool) bool {
	if k == "/proc/kcore" || k == "/proc/kmem" || k == "/proc/vmcore" || k == "/proc/sysrq-trigger" {
		return true
	}
	if strings.HasPrefix(k, "/proc/") && procBlocked.MatchString(k) && k != "/proc/self/mountinfo" && k != "/proc/self/mounts" {
		return true
	}
	if forWrite {
		if strings.HasPrefix(k, dtBaseRoot) || k == "/proc/sys/kernel/core_pattern" || k == "/proc/sys/kernel/modprobe" {
			return true
		}
	}
	return false
}

func insideBase(root, target string) bool {
	rel, err := filepath.Rel(root, target)
	if err != nil {
		return false
	}
	return rel == "." || (rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)))
}

func (d device) resolve(k string) (string, os.FileInfo, error) {
	bad := fault("invalid", "路径越出设备域或包含非法字符")
	if k == "" || !strings.HasPrefix(k, "/") || path.Clean(k) != k || strings.ContainsAny(k, "\\\x00") {
		return "", nil, bad
	}
	if isBlockedKernelPath(k, false) {
		return "", nil, fault("unavailable", "系统保护路径禁止访问")
	}
	for _, root := range openRoots {
		if k != root && !strings.HasPrefix(k, root+"/") {
			continue
		}
		rootReal, err := filepath.EvalSymlinks(d.path(root))
		if err != nil {
			rootReal = d.path(root)
		}
		p := d.path(root)
		suffix := strings.TrimPrefix(strings.TrimPrefix(k, root), "/")
		if suffix != "" {
			for _, part := range strings.Split(suffix, "/") {
				if !component.MatchString(part) || part == "." || part == ".." {
					return "", nil, bad
				}
				p = filepath.Join(p, part)
				st, e := os.Lstat(p)
				if e != nil {
					return "", nil, e
				}
				if st.Mode()&os.ModeSymlink != 0 {
					resolved, e := filepath.EvalSymlinks(p)
					if e != nil {
						return "", nil, e
					}
					if !insideBase(rootReal, resolved) {
						return "", nil, bad
					}
					p = resolved
				}
			}
		}
		st, e := os.Stat(p)
		if e != nil {
			return "", nil, e
		}
		if !st.IsDir() && !st.Mode().IsRegular() {
			return "", nil, bad
		}
		return p, st, nil
	}
	return "", nil, bad
}

func (d device) describe(k string) (object, error) {
	if s, ok := strings.CutPrefix(k, "setting:"); ok {
		if _, _, valid := settingParts(s); !valid {
			return nil, fault("invalid", "设置键名无效")
		}
		return object{"key": k, "read": true, "write": true, "directory": false}, nil
	}
	if p, ok := strings.CutPrefix(k, "prop:"); ok {
		if !propName.MatchString(p) {
			return nil, fault("invalid", "属性名无效")
		}
		return object{"key": k, "read": true, "write": true, "directory": false}, nil
	}
	if dt, ok := strings.CutPrefix(k, "dt:"); ok {
		_, st, e := d.resolve(dt)
		if e != nil {
			return nil, e
		}
		return object{"key": k, "directory": st.IsDir(), "read": true, "write": false}, nil
	}
	if g, ok := strings.CutPrefix(k, "votable:"); ok {
		if !d.groupExists(g) {
			return nil, fault("unavailable", "投票组不存在")
		}
		return object{"key": k, "directory": false, "read": true, "write": false}, nil
	}
	if _, ok := dumpArgs[k]; ok {
		return object{"key": k, "read": true, "write": false, "directory": false}, nil
	}
	_, st, e := d.resolve(k)
	if e != nil {
		return nil, e
	}
	writable := !isBlockedKernelPath(k, true) && !st.IsDir() && st.Mode().Perm()&0222 != 0
	return object{
		"key":       k,
		"directory": st.IsDir(),
		"mode":      fmt.Sprintf("%04o", st.Mode().Perm()),
		"read":      st.Mode().Perm()&0444 != 0,
		"write":     writable,
	}, nil
}

func (d device) listDir(k, filter string) (any, error) {
	out := []object{}
	needle := strings.ToLower(strings.TrimSpace(filter))
	if k == "settings" || k == "settings:system" || k == "settings:global" || k == "settings:secure" {
		ns := strings.TrimPrefix(k, "settings:")
		prefix := "setting:" + ns + ":"
		if k == "settings" {
			ns = "system"
			prefix = "setting:"
		}
		s, e := d.run("settings", "--user", "0", "list", ns)
		if e != nil {
			return nil, e
		}
		for _, l := range strings.Split(s, "\n") {
			n, val, found := strings.Cut(l, "=")
			if !found || !settingName.MatchString(n) {
				continue
			}
			if needle != "" && !strings.Contains(strings.ToLower(n), needle) && !strings.Contains(strings.ToLower(val), needle) {
				continue
			}
			out = append(out, object{
				"key":       prefix + n,
				"value":     val,
				"read":      true,
				"write":     true,
				"directory": false,
			})
		}
		return out, nil
	}
	if k == "props" {
		s, e := d.run("getprop")
		if e != nil {
			return nil, e
		}
		for _, l := range strings.Split(s, "\n") {
			name, val, ok := parsePropLine(l)
			if !ok {
				continue
			}
			if needle != "" && !strings.Contains(strings.ToLower(name), needle) && !strings.Contains(strings.ToLower(val), needle) {
				continue
			}
			out = append(out, object{
				"key":       "prop:" + name,
				"name":      name,
				"value":     val,
				"read":      true,
				"write":     true,
				"directory": false,
			})
		}
		return out, nil
	}
	p, _, e := d.resolve(k)
	if e != nil {
		return nil, e
	}
	entries, e := os.ReadDir(p)
	if e != nil {
		return nil, e
	}
	base := strings.TrimRight(k, "/")
	for _, n := range entries {
		if needle != "" && !strings.Contains(strings.ToLower(n.Name()), needle) {
			continue
		}
		if o, e := d.describe(base + "/" + n.Name()); e == nil {
			out = append(out, o)
		}
	}
	return out, nil
}

func (d device) groupExists(g string) bool {
	if !groupName.MatchString(g) {
		return false
	}
	_, st, e := d.resolve(votesDir + "/" + g)
	return e == nil && st.IsDir()
}

func (d device) canWrite(k string) bool { r, e := d.describe(k); return e == nil && r["write"] == true }
