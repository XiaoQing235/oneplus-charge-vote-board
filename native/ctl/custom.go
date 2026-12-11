package main

import (
	"encoding/json"
	"fmt"
	"path/filepath"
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
