package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
)

const originalXML = "ad3ae0caa06c28267d3c3f711dd7835300616d92050de98cc3e364efe995d0dd"
const modeMirror = "/metadata/plr_charge.driver_mode"

type token struct {
	Kind, Name, Value string
	Attr              map[string]string
}

func xmlTokens(buf []byte) ([]token, error) {
	if len(buf) > 512*1024 {
		return nil, fault("invalid", "XML 过大")
	}
	d := xml.NewDecoder(bytes.NewReader(buf))
	var out []token
	for {
		v, e := d.Token()
		if e == io.EOF {
			break
		}
		if e != nil {
			return nil, e
		}
		switch x := v.(type) {
		case xml.StartElement:
			t := token{"open", x.Name.Local, "", map[string]string{}}
			if x.Name.Space != "" {
				return nil, errors.New("命名空间不匹配")
			}
			for _, a := range x.Attr {
				if _, ok := t.Attr[a.Name.Local]; ok || a.Name.Space != "" {
					return nil, errors.New("重复或未知属性")
				}
				t.Attr[a.Name.Local] = a.Value
			}
			out = append(out, t)
		case xml.EndElement:
			out = append(out, token{Kind: "close", Name: x.Name.Local})
		case xml.CharData:
			if s := strings.TrimSpace(string(x)); s != "" {
				out = append(out, token{Kind: "text", Value: s})
			}
		case xml.Directive:
			return nil, errors.New("不接受 XML 指令")
		case xml.ProcInst:
			if x.Target != "xml" {
				return nil, errors.New("不接受处理指令")
			}
		}
	}
	return out, nil
}
func (d device) validateXML(input []byte) error {
	stock, e := os.ReadFile(filepath.Join(d.module, "stock.xml"))
	if e != nil {
		return e
	}
	if fmt.Sprintf("%x", sha256.Sum256(stock)) != packagedXML {
		return fault("unavailable", "原厂 XML 摘要不匹配")
	}
	a, e := xmlTokens(stock)
	if e != nil {
		return e
	}
	b, e := xmlTokens(input)
	if e != nil {
		return fault("invalid", e.Error())
	}
	if len(a) != len(b) {
		return fault("invalid", "元素结构已改变")
	}
	var path []string
	for i, t := range a {
		u := b[i]
		if t.Kind != u.Kind || t.Name != u.Name || t.Value != u.Value {
			return fault("invalid", "XML 结构或非策略字段改变")
		}
		if t.Kind == "close" {
			path = path[:len(path)-1]
			continue
		}
		if t.Kind != "open" {
			continue
		}
		path = append(path, t.Name)
		if strings.Join(path, "/") == "sys_thermal_control_list/thermalPolicyConfigItem/default/common_config/gear_config" && integer(t.Attr["tempGear"], 1, 7) {
			for _, k := range []string{"charge", "speedChargeAdd"} {
				if val, ok := u.Attr[k]; ok && val != t.Attr[k] {
					hi := 27
					if k == "speedChargeAdd" {
						hi = 2
					}
					if t.Attr["tempGear"] == "7" {
						if k == "charge" {
							hi = 3
						} else {
							hi = 0
						}
					}
					if !integer(val, 0, hi) || (k == "charge" && val == "0" && integer(t.Attr["tempGear"], 5, 7)) {
						return fault("invalid", "充电字段越界")
					}
				}
				delete(t.Attr, k)
				delete(u.Attr, k)
			}
		}
		if len(t.Attr) != len(u.Attr) {
			return fault("invalid", "属性集合已改变")
		}
		for k, v := range t.Attr {
			if x, ok := u.Attr[k]; !ok || x != v {
				return fault("invalid", "改变了未开放的属性")
			}
		}
	}
	return nil
}
func (d device) driverMode(mode string) error {
	if mode != "stock" && mode != "led" {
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
