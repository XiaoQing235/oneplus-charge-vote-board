package main

import (
	"bytes"
	"encoding/xml"
	"errors"
	"unicode/utf8"

	"io"
	"os"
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
		return fault("invalid", "driver_mode")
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
	mode := "stock"
	if s := d.read(stateDir + "/boot/driver_mode"); s != nil && *s == "led" {
		mode = "led"
	}
	if s := d.read(stateDir + "/boot/driver_mode"); s != nil && *s == "custom" {
		m, e := os.ReadFile(d.path(stateDir + "/boot/custom.selected"))
		if e != nil {
			return removeIfPresent(d.path(modeMirror))
		}
		return atomicFile(d.path(modeMirror), m)
	}
	if mode == "stock" {
		return removeIfPresent(d.path(modeMirror))
	}
	return atomicFile(d.path(modeMirror), []byte("led\n"))
}
func removeIfPresent(p string) error {
	e := os.Remove(p)
	if errors.Is(e, os.ErrNotExist) {
		return nil
	}
	return e
}
