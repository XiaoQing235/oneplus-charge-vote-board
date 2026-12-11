package main

import (
	"fmt"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strings"
)

var domains = strings.Fields("/sys/class/oplus_chg /sys/class/power_supply /sys/class/oplus_mms /sys/class/typec /proc/oplus-votable /proc/charger /proc/shell-temp /sys/firmware/devicetree/base/soc /sys/module/oplus_chg_v2/parameters")
var component = regexp.MustCompile("^[A-Za-z0-9_.,#:@+-]{1,160}$")
var settingName = regexp.MustCompile("^[a-zA-Z0-9_.]{1,160}$")

func chargeSetting(k string) bool {
	if !settingName.MatchString(k) {
		return false
	}
	for _, word := range []string{"power", "usb", "charg", "batt", "thermal", "temperature", "cool_down", "endurance", "bypass", "ufcs", "vooc", "pps_"} {
		if strings.Contains(strings.ToLower(k), word) {
			return true
		}
	}
	return false
}
func (d device) resolve(k string) (string, os.FileInfo, error) {
	bad := fault("invalid", "路径越出设备域或包含重定向")
	if path.Clean(k) != k || strings.ContainsAny(k, "\\\x00") {
		return "", nil, bad
	}
	for _, root := range domains {
		if k != root && !strings.HasPrefix(k, root+"/") {
			continue
		}
		p := d.path(root)
		suffix := strings.TrimPrefix(strings.TrimPrefix(k, root), "/")
		if suffix != "" {
			for i, part := range strings.Split(suffix, "/") {
				if !component.MatchString(part) || part == "." || part == ".." {
					return "", nil, bad
				}
				p = filepath.Join(p, part)
				st, e := os.Lstat(p)
				if e != nil {
					return "", nil, e
				}
				if st.Mode()&os.ModeSymlink != 0 {
					if i != 0 || !strings.HasPrefix(root, "/sys/class/") {
						return "", nil, bad
					}
					p, e = filepath.EvalSymlinks(p)
					if e != nil {
						return "", nil, e
					}
					deviceRoot, e := filepath.EvalSymlinks(d.path("/sys/devices"))
					if e != nil {
						return "", nil, e
					}
					rel, e := filepath.Rel(deviceRoot, p)
					if e != nil || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
						return "", nil, bad
					}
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
	if s, ok := strings.CutPrefix(k, "setting:"); ok && func() bool { _, _, valid := settingParts(s); return valid }() {
		return object{"key": k, "read": true, "write": true, "directory": false}, nil
	}
	if _, ok := dumpArgs[k]; ok {
		return object{"key": k, "read": true, "write": false}, nil
	}
	_, st, e := d.resolve(k)
	if e != nil {
		return nil, e
	}
	return object{"key": k, "directory": st.IsDir(), "mode": fmt.Sprintf("%04o", st.Mode().Perm()), "read": st.Mode().Perm()&0444 != 0, "write": !strings.HasPrefix(k, dtRoot+"/") && !st.IsDir() && st.Mode().Perm()&0222 != 0}, nil
}
func (d device) listDir(k string) (any, error) {
	out := []object{}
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
			n, _, _ := strings.Cut(l, "=")
			if chargeSetting(n) {
				o, _ := d.describe(prefix + n)
				out = append(out, o)
			}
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
	for _, n := range entries {
		if o, e := d.describe(k + "/" + n.Name()); e == nil {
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
