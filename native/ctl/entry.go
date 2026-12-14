//go:build !boot

package main

import (
	"fmt"
	"os"
)

const helperDir = "/data/adb/modules/plr_screen_charge"

func main() {
	if len(os.Args) != 2 || os.Args[1] != "serve" {
		fmt.Fprintln(os.Stderr, "expected serve")
		os.Exit(1)
	}
	d := device{"/", helperDir, run}
	if err := d.serve(os.Stdin, os.Stdout); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
