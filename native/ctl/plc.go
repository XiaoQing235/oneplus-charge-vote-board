package main

import (
	"regexp"
	"strings"
)

const plcVote = "vote:PLC_FORCE_BUCK:USER_VOTER"

var plcUser = regexp.MustCompile("(?m)^PLC_FORCE_BUCK: USER_VOTER:[ \\t]*en=([01]) v=(-?[0-9]+)")

func plcState(s string) (string, error) {
	if m := plcUser.FindStringSubmatch(s); m != nil {
		return m[1], nil
	}
	if strings.Contains(s, "PLC_FORCE_BUCK: effective=") && !strings.Contains(s, "USER_VOTER:") {
		return "0", nil
	}
	return "", fault("unavailable", "PLC 客户端状态格式不明")
}
