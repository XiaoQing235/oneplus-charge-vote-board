package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"io"
	"strings"
)

type serveEnvelope struct {
	ID   any             `json:"id"`
	Cmd  string          `json:"cmd"`
	Data json.RawMessage `json:"data"`
}

func (d device) serve(in io.Reader, out io.Writer) error {
	reader := bufio.NewReaderSize(in, 64*1024)
	enc := json.NewEncoder(out)
	for {
		line, err := reader.ReadBytes('\n')
		if len(line) > 0 {
			trimmed := strings.TrimSpace(string(line))
			if trimmed != "" {
				resp := d.handleServeLine([]byte(trimmed))
				if encErr := enc.Encode(resp); encErr != nil {
					return encErr
				}
			}
		}
		if err != nil {
			if errors.Is(err, io.EOF) {
				return nil
			}
			return err
		}
	}
}

func (d device) handleServeLine(line []byte) object {
	var env serveEnvelope
	if err := json.Unmarshal(line, &env); err != nil || env.Cmd == "" {
		return object{"id": env.ID, "ok": false, "code": "invalid", "error": "无效的 NDJSON 请求"}
	}
	if env.Cmd == "ping" {
		return object{"id": env.ID, "ok": true, "data": "pong"}
	}
	if !member(commands, env.Cmd) {
		return object{"id": env.ID, "ok": false, "code": "invalid", "error": "未知命令"}
	}
	q, err := decodeRequest(env.Data)
	if err != nil {
		code := "invalid"
		var f failure
		if errors.As(err, &f) {
			code = f.code
		}
		return object{"id": env.ID, "ok": false, "code": code, "error": err.Error()}
	}
	// Guard the external boundary, including forced batches, before acquiring the
	// journal lock. Returning to stock must remain possible after an OTA.
	if !observationCommand(env.Cmd) && !(env.Cmd == "stage_driver" && q.Value == "stock") {
		if _, _, matched := d.identity(); !matched {
			return object{"id": env.ID, "ok": false, "code": "unverified", "error": "当前机型或固件未验证，仅支持只读观察"}
		}
	}
	var val any
	if member(writes, env.Cmd) {
		val, err = d.withWriteLock(func() (any, error) {
			return d.api(env.Cmd, q)
		})
	} else {
		val, err = d.api(env.Cmd, q)
	}
	if err != nil {
		code := "io"
		var f failure
		if errors.As(err, &f) {
			code = f.code
		}
		return object{"id": env.ID, "ok": false, "code": code, "error": err.Error()}
	}
	return object{"id": env.ID, "ok": true, "data": val}
}
