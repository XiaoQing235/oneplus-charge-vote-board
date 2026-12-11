package main

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"os"
	"strconv"
	"strings"

	"golang.org/x/sys/unix"
)

const driver = "/vendor_dlkm/lib/modules/oplus_chg_v2.ko"
const original = "c628a9a42ee82c13678daa96c551eab2d1ea685d18c270aa4bf8701fd4f16f82"
const patched = "6dfb13b8852c22fae417f1545f91325d07b28f715c1660910d18b578cd16e581"
const imageHash = "d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc"

func verify(path, expected string) error {
	b, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	hash := sha256.Sum256(b)
	if hex.EncodeToString(hash[:]) != expected {
		return errors.New("unexpected SHA-256 for " + path)
	}
	return nil
}

// First-stage init may not have created the device nodes normally supplied by ueventd.
// Private aliases use the kernel's loop device numbers and are removed on return.
func mountImage(dir string, image *os.File) error {
	control := dir + "/control"
	if err := unix.Mknod(control, unix.S_IFCHR|0600, int(unix.Mkdev(10, 237))); err != nil {
		return os.NewSyscallError("create loop control node", err)
	}
	defer os.Remove(control)
	ctl, err := os.OpenFile(control, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	defer ctl.Close()
	for attempt := 0; attempt < 4; attempt++ {
		number, err := unix.IoctlRetInt(int(ctl.Fd()), unix.LOOP_CTL_GET_FREE)
		if err != nil {
			return os.NewSyscallError("allocate loop number", err)
		}
		name := "loop" + strconv.Itoa(number)
		dev, err := os.ReadFile("/sys/block/" + name + "/dev")
		if err != nil {
			return err
		}
		minorText, ok := strings.CutPrefix(strings.TrimSpace(string(dev)), "7:")
		minor, err := strconv.ParseUint(minorText, 10, 32)
		if !ok || err != nil {
			return errors.New("invalid loop device number")
		}
		node := dir + "/" + name
		if err := unix.Mknod(node, unix.S_IFBLK|0600, int(unix.Mkdev(7, uint32(minor)))); err != nil {
			return os.NewSyscallError("create loop block node", err)
		}
		loop, err := os.Open(node)
		if err != nil {
			os.Remove(node)
			return err
		}
		cfg := unix.LoopConfig{Fd: uint32(image.Fd()), Info: unix.LoopInfo64{Flags: unix.LO_FLAGS_READ_ONLY | unix.LO_FLAGS_AUTOCLEAR}}
		err = unix.IoctlLoopConfigure(int(loop.Fd()), &cfg)
		if errors.Is(err, unix.EBUSY) {
			loop.Close()
			os.Remove(node)
			continue
		}
		if err == nil {
			err = unix.Mount(node, dir+"/mnt", "erofs", unix.MS_RDONLY|unix.MS_NODEV|unix.MS_NOSUID, "")
			if err != nil {
				err = os.NewSyscallError("mount EROFS", err)
			}
		} else {
			err = os.NewSyscallError("configure read-only loop", err)
		}
		loop.Close()
		os.Remove(node)
		return err
	}
	return errors.New("loop device allocation busy")
}

func activate(test bool) error {
	if test {
		self, err := os.Readlink("/proc/self/ns/mnt")
		if err != nil {
			return err
		}
		init, err := os.Readlink("/proc/1/ns/mnt")
		if err != nil {
			return err
		}
		info, err := os.ReadFile("/proc/self/mountinfo")
		if err != nil {
			return err
		}
		if self == init || strings.Contains(string(info), " shared:") || strings.Contains(string(info), " master:") {
			return errors.New("test requires a fully private mount namespace")
		}
	} else {
		if os.Getenv("KSU_PREINIT") != "1" {
			return errors.New("KernelSU preinit required")
		}
		mode, err := os.ReadFile("/metadata/plr_charge.driver_mode")
		if err != nil || string(mode) != "led\n" {
			println("PLR110: stock driver selected")
			return nil
		}
		if _, err := os.Stat("/sys/module/oplus_chg_v2"); !errors.Is(err, os.ErrNotExist) {
			return errors.New("charging driver already present or its state is unreadable")
		}
	}
	if err := verify(driver, original); err != nil {
		return err
	}
	if err := verify("driver.erofs", imageHash); err != nil {
		return err
	}
	image, err := os.Open("driver.erofs")
	if err != nil {
		return err
	}
	defer image.Close()
	dir, err := os.MkdirTemp("/dev", ".plr-led-")
	if err != nil {
		return err
	}
	defer os.Remove(dir)
	mnt := dir + "/mnt"
	if err := os.Mkdir(mnt, 0700); err != nil {
		return err
	}
	defer os.Remove(mnt)
	if err := mountImage(dir, image); err != nil {
		return err
	}
	defer unix.Unmount(mnt, unix.MNT_DETACH)
	file := mnt + "/oplus_chg_v2.ko"
	if err := verify(file, patched); err != nil {
		return err
	}
	if err := unix.Mount(file, driver, "", unix.MS_BIND, ""); err != nil {
		return os.NewSyscallError("bind charging driver", err)
	}
	return nil
}

func main() {
	test := len(os.Args) == 2 && os.Args[1] == "--test-private"
	if len(os.Args) > 1 && !test {
		os.Exit(2)
	}
	if err := activate(test); err != nil {
		println("PLR110 LED preparation failed:", err.Error())
		os.Exit(1)
	}
	println("PLR110 LED policy mounted read-only for vendor.modprobe")
}
