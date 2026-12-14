//go:build boot

package main

import (
	"fmt"
	"os"
	"path/filepath"
)

func boot() error {
	exe, err := os.Executable()
	if err != nil {
		return err
	}
	d := device{"/", filepath.Dir(filepath.Dir(exe)), run}
	if len(os.Args) == 2 {
		switch os.Args[1] {
		case "boot_resource":
			return d.prepareResource(os.Getenv("PLR_RESOURCE_ID"))
		case "boot_sync_mode":
			return d.syncMode()
		case "boot_init":
			return d.driverMode("stock")
		case "boot_prepare":
			raw, err := readBytes(d.path(stateDir+"/boot/thermal.xml"), 512*1024)
			if err != nil {
				return err
			}
			if err = d.validateXML([]byte(raw)); err != nil {
				return err
			}
			return atomicFile(filepath.Join(d.module, ".thermal.stage"), []byte(raw))
		}
	}
	return fault("invalid", "未知开机命令")
}

func main() {
	if err := boot(); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
