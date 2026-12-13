package main

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

const customMirror = "/metadata/plr_charge.custom.erofs"

type customManifest struct {
	Image  string `json:"imageSha256"`
	Module string `json:"moduleSha256"`
}

func (d device) stageCustom() error {
	base := d.path(stateDir + "/boot/custom_driver")
	meta, e := readBytes(base+".json", 4096)
	if e != nil {
		return e
	}
	var m customManifest
	if json.Unmarshal([]byte(meta), &m) != nil || !resourceID.MatchString(m.Image) || !resourceID.MatchString(m.Module) {
		return fault("invalid", "需要镜像及模块 SHA-256")
	}
	img, e := readBytes(base+".erofs", 32<<20)
	if e != nil {
		return e
	}
	if digestBytes([]byte(img)) != m.Image {
		return fault("invalid", "驱动镜像摘要不匹配")
	}
	// Test exactly the mirrored bytes before publishing the preinit selector.
	mirror := d.path(customMirror + "." + m.Image)
	if e = atomicFile(mirror, []byte(img)); e != nil {
		return e
	}
	_, e = d.run("sh", filepath.Join(d.module, "test-driver.sh"), mirror, m.Image, m.Module)
	if e != nil {
		return e
	}
	marker := fmt.Sprintf("custom %s %s\n", m.Image, m.Module)
	if e = atomicFile(d.path(stateDir+"/boot/custom.selected"), []byte(marker)); e != nil {
		return e
	}
	return nil
}

// stageDriverFile imports a custom EROFS image (from base64 Value or local file Path),
// inspects and verifies the embedded oplus_chg_v2.ko against the device's current vermagic,
// writes custom_driver.erofs + custom_driver.json, and optionally switches driver_mode to custom.
func (d device) stageDriverFile(q request) (any, error) {
	var raw []byte
	var err error
	if q.Path != "" {
		if strings.ContainsAny(q.Path, "\x00") || !strings.HasPrefix(q.Path, "/") {
			return nil, fault("invalid", "需要绝对文件路径")
		}
		var s string
		s, err = readBytes(d.path(q.Path), 32<<20)
		if err != nil {
			return nil, err
		}
		raw = []byte(s)
	} else if q.Value != "" {
		raw, err = base64.StdEncoding.DecodeString(q.Value)
		if err != nil || len(raw) == 0 || len(raw) > 32<<20 {
			return nil, fault("invalid", "需要不超过 32 MiB 的 base64 EROFS 镜像")
		}
	} else {
		return nil, fault("invalid", "需要提供镜像 path 或 base64 value")
	}

	imgHash := digestBytes(raw)
	mirror := d.path(customMirror + "." + imgHash)
	if err = atomicFile(mirror, raw); err != nil {
		return nil, err
	}
	out, err := d.run("sh", filepath.Join(d.module, "test-driver.sh"), "--inspect", mirror)
	if err != nil {
		_ = removeIfPresent(mirror)
		return nil, fault("invalid", "自定义驱动自检失败: "+err.Error())
	}
	lines := strings.Fields(out)
	modHash := ""
	for i := len(lines) - 1; i >= 0; i-- {
		if resourceID.MatchString(lines[i]) {
			modHash = lines[i]
			break
		}
	}
	if modHash == "" {
		_ = removeIfPresent(mirror)
		return nil, fault("invalid", "无法从镜像提取模块摘要")
	}

	base := d.path(stateDir + "/boot/custom_driver")
	if err = atomicFile(base+".erofs", raw); err != nil {
		return nil, err
	}
	manifestBytes, _ := json.Marshal(customManifest{Image: imgHash, Module: modHash})
	if err = atomicFile(base+".json", manifestBytes); err != nil {
		return nil, err
	}

	// Clean up stale custom mirror files with other digests.
	if entries, err := os.ReadDir(d.path("/metadata")); err == nil {
		for _, ent := range entries {
			if strings.HasPrefix(ent.Name(), "plr_charge.custom.erofs.") && ent.Name() != "plr_charge.custom.erofs."+imgHash {
				_ = os.Remove(filepath.Join(d.path("/metadata"), ent.Name()))
			}
		}
	}

	if q.Activate {
		if err = d.driverMode("custom"); err != nil {
			return nil, err
		}
	}
	return object{
		"imageSha256":  imgHash,
		"moduleSha256": modHash,
		"activated":    q.Activate,
	}, nil
}
