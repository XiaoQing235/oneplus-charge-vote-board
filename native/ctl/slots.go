package main

import (
	"bytes"
	"encoding/xml"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"
)

const originalXML = "ad3ae0caa06c28267d3c3f711dd7835300616d92050de98cc3e364efe995d0dd"
const modeMirror = "/metadata/plr_charge.driver_mode"

func (d device) validateXML(input []byte) error {
	if len(input) == 0 || len(input) > 524288 || !utf8.Valid(input) {
		return fault("invalid", "XML 大小或编码错误")
	}
	dec := xml.NewDecoder(bytes.NewReader(input))
	depth, roots := 0, 0
	for {
		t, e := dec.Token()
		if e == io.EOF {
			break
		}
		if e != nil {
			return fault("invalid", e.Error())
		}
		switch v := t.(type) {
		case xml.StartElement:
			seen := map[xml.Name]bool{}
			for _, attr := range v.Attr {
				if seen[attr.Name] {
					return fault("invalid", "重复属性")
				}
				seen[attr.Name] = true
			}
			if depth == 0 {
				roots++
			}
			depth++
		case xml.EndElement:
			depth--
		case xml.CharData:
			if depth == 0 && len(bytes.TrimSpace(v)) != 0 {
				return fault("invalid", "根元素外有文字")
			}
		}
	}
	if roots != 1 || depth != 0 {
		return fault("invalid", "XML 必须有一个完整根元素")
	}
	return nil
}

func (d device) driverMode(mode string) error {
	if mode == "custom" {
		if e := d.stageCustom(); e != nil {
			return e
		}
	}
	if mode != "stock" && mode != "led" && mode != "custom" {
		return fault("invalid", "driver_mode 仅支持 stock / led / custom")
	}
	if mode == "led" {
		if _, err := os.Stat(d.path("/metadata/plr_charge.led.erofs")); err != nil {
			return fault("unavailable", "当前设备未同步内置 .705 LED 驱动镜像")
		}
	}
	path := d.path(stateDir + "/boot/driver_mode")
	previous, e := os.ReadFile(path)
	if e != nil && !errors.Is(e, os.ErrNotExist) {
		return e
	}
	if e := atomicFile(path, []byte(mode+"\n")); e != nil {
		return e
	}
	if e = d.syncMode(); e != nil {
		var undo error
		if previous == nil {
			undo = removeIfPresent(path)
		} else {
			undo = atomicFile(path, previous)
		}
		if undo != nil {
			return fault("rollback", "无法还原 driver_mode: "+undo.Error())
		}
		return e
	}
	return nil
}

func (d device) syncMode() error {
	mode := d.read(stateDir + "/boot/driver_mode")
	if mode != nil {
		switch *mode {
		case "led":
			return atomicFile(d.path(modeMirror), []byte("led\n"))
		case "custom":
			if marker, err := os.ReadFile(d.path(stateDir + "/boot/custom.selected")); err == nil {
				return atomicFile(d.path(modeMirror), marker)
			}
		}
	}
	return removeIfPresent(d.path(modeMirror))
}

func (d device) clearQuarantine(targetName string) (any, error) {
	cleared := []string{}
	clearFile := func(rel, label string) error {
		p := d.path(rel)
		if _, err := os.Stat(p); err == nil {
			if err := removeIfPresent(p); err != nil {
				return err
			}
			cleared = append(cleared, label)
		}
		return nil
	}

	switch {
	case targetName == "" || targetName == "all":
		for _, item := range []struct{ path, name string }{
			{stateDir + "/boot/thermal.quarantine", "thermal"},
			{stateDir + "/boot/thermal.pending", "thermal.pending"},
			{stateDir + "/boot/cfg.quarantine", "cfg"},
			{stateDir + "/boot/cfg.pending", "cfg.pending"},
			{"/metadata/plr_charge.custom.quarantine", "custom"},
			{"/metadata/plr_charge.custom.pending", "custom.pending"},
		} {
			if err := clearFile(item.path, item.name); err != nil {
				return nil, err
			}
		}
		entries, _ := os.ReadDir(d.path(stateDir + "/boot"))
		for _, ent := range entries {
			n := ent.Name()
			if strings.HasPrefix(n, "res-") && (strings.HasSuffix(n, ".quarantine") || strings.HasSuffix(n, ".pending")) {
				if err := removeIfPresent(filepath.Join(d.path(stateDir+"/boot"), n)); err != nil {
					return nil, err
				}
				cleared = append(cleared, n)
			}
		}
	case targetName == "thermal":
		_ = clearFile(stateDir+"/boot/thermal.quarantine", "thermal")
		_ = clearFile(stateDir+"/boot/thermal.pending", "thermal.pending")
	case targetName == "cfg":
		_ = clearFile(stateDir+"/boot/cfg.quarantine", "cfg")
		_ = clearFile(stateDir+"/boot/cfg.pending", "cfg.pending")
	case targetName == "custom":
		_ = clearFile("/metadata/plr_charge.custom.quarantine", "custom")
		_ = clearFile("/metadata/plr_charge.custom.pending", "custom.pending")
	case strings.HasPrefix(targetName, "res-"):
		id := strings.TrimPrefix(targetName, "res-")
		if !resourceID.MatchString(id) {
			return nil, fault("invalid", "资源隔离名无效")
		}
		_ = clearFile(stateDir+"/boot/res-"+id+".quarantine", targetName)
		_ = clearFile(stateDir+"/boot/res-"+id+".pending", targetName+".pending")
	default:
		return nil, fault("invalid", "未知隔离槽位")
	}
	return object{"cleared": cleared}, nil
}

func removeIfPresent(p string) error {
	e := os.Remove(p)
	if errors.Is(e, os.ErrNotExist) {
		return nil
	}
	return e
}
