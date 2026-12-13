package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"

	"golang.org/x/sys/unix"
)

const driver = "/vendor_dlkm/lib/modules/oplus_chg_v2.ko"
const original = "c628a9a42ee82c13678daa96c551eab2d1ea685d18c270aa4bf8701fd4f16f82"
const patched = "6dfb13b8852c22fae417f1545f91325d07b28f715c1660910d18b578cd16e581"
const imageHash = "d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc"

func sha256Hex(b []byte) string {
	hash := sha256.Sum256(b)
	return hex.EncodeToString(hash[:])
}

func readVerified(path, expected string) ([]byte, error) {
	b, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	if expected != "" && sha256Hex(b) != expected {
		return nil, errors.New("unexpected SHA-256 for " + path)
	}
	return b, nil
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

func requirePrivateNamespace() error {
	self, err := os.Readlink("/proc/self/ns/mnt")
	if err != nil {
		return err
	}
	initNs, err := os.Readlink("/proc/1/ns/mnt")
	if err != nil {
		return err
	}
	info, err := os.ReadFile("/proc/self/mountinfo")
	if err != nil {
		return err
	}
	if self == initNs || strings.Contains(string(info), " shared:") || strings.Contains(string(info), " master:") {
		return errors.New("test requires a fully private mount namespace")
	}
	return nil
}

func verifyCustomELF(orig, b []byte) error {
	if len(b) < 64 || string(b[:4]) != "\x7fELF" || b[4] != 2 || b[5] != 1 || b[16] != 1 || b[17] != 0 || b[18] != 183 || b[19] != 0 {
		return errors.New("expected AArch64 kernel module")
	}
	start := bytes.Index(orig, []byte("vermagic="))
	if start < 0 {
		return errors.New("stock vermagic unavailable")
	}
	end := bytes.IndexByte(orig[start:], 0)
	if end < 0 || !bytes.Contains(b, orig[start:start+end+1]) {
		return errors.New("module vermagic mismatch")
	}
	return nil
}

func inspectCustom(imgPath string) error {
	if err := requirePrivateNamespace(); err != nil {
		return err
	}
	orig, err := os.ReadFile(driver)
	if err != nil {
		return err
	}
	image, err := os.Open(imgPath)
	if err != nil {
		return err
	}
	defer image.Close()
	dir, err := os.MkdirTemp("/dev", ".plr-inspect-")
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
	if st, e := os.Lstat(file); e != nil || !st.Mode().IsRegular() || st.Size() > 32<<20 {
		return errors.New("invalid module file")
	}
	b, err := os.ReadFile(file)
	if err != nil {
		return err
	}
	if err := verifyCustomELF(orig, b); err != nil {
		return err
	}
	fmt.Println(sha256Hex(b))
	return nil
}

func activate(test, custom bool) error {
	imgPath, imgHash, modHash := "/metadata/plr_charge.led.erofs", imageHash, patched
	if custom {
		imgPath, imgHash, modHash = os.Args[2], os.Args[3], os.Args[4]
	}

	if test {
		if err := requirePrivateNamespace(); err != nil {
			return err
		}
	} else {
		if os.Getenv("KSU_PREINIT") != "1" {
			return errors.New("KernelSU preinit required")
		}
		mode, err := os.ReadFile("/metadata/plr_charge.driver_mode")
		words := strings.Fields(string(mode))
		if err == nil && len(words) == 3 && words[0] == "custom" {
			for _, h := range words[1:] {
				b, e := hex.DecodeString(h)
				if e != nil || len(b) != 32 {
					return nil
				}
			}
			imgHash, modHash = words[1], words[2]
			imgPath = "/metadata/plr_charge.custom.erofs." + imgHash
			custom = true
			pending := "/metadata/plr_charge.custom.pending"
			quarantine := "/metadata/plr_charge.custom.quarantine"
			if _, e := os.Stat(pending); e == nil {
				if e = os.Rename(pending, quarantine); e != nil {
					return e
				}
			}
			if b, _ := os.ReadFile(quarantine); string(b) == imgHash {
				return nil
			}
		} else if err != nil || string(mode) != "led\n" {
			println("PLR110: stock driver selected")
			return nil
		}
		if _, err := os.Stat("/sys/module/oplus_chg_v2"); !errors.Is(err, os.ErrNotExist) {
			return errors.New("charging driver already present or its state is unreadable")
		}
	}
	// Built-in .705 LED overlay strictly requires the exact stock .705 driver digest.
	// Custom EROFS images dynamically match against the active device's stock vermagic.
	expectedOrig := original
	if custom {
		expectedOrig = ""
	}
	orig, err := readVerified(driver, expectedOrig)
	if err != nil {
		return err
	}
	if _, err := readVerified(imgPath, imgHash); err != nil {
		return err
	}
	image, err := os.Open(imgPath)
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
	if st, e := os.Lstat(file); e != nil || !st.Mode().IsRegular() || st.Size() > 32<<20 {
		return errors.New("invalid module file")
	}
	b, err := readVerified(file, modHash)
	if err != nil {
		return err
	}
	if custom {
		if err := verifyCustomELF(orig, b); err != nil {
			return err
		}
		if !test {
			if e := os.WriteFile("/metadata/plr_charge.custom.pending", []byte(imgHash), 0600); e != nil {
				return e
			}
		}
	}
	if err := unix.Mount(file, driver, "", unix.MS_BIND, ""); err != nil {
		return os.NewSyscallError("bind charging driver", err)
	}
	println("PLR110 driver overlay mounted read-only for vendor.modprobe")
	return nil
}

func main() {
	if len(os.Args) == 3 && os.Args[1] == "--inspect-custom" {
		if err := inspectCustom(os.Args[2]); err != nil {
			fmt.Fprintln(os.Stderr, err.Error())
			os.Exit(1)
		}
		return
	}
	custom := len(os.Args) == 5 && os.Args[1] == "--test-custom"
	test := custom || len(os.Args) == 2 && os.Args[1] == "--test-private"
	if len(os.Args) > 1 && !test {
		os.Exit(2)
	}
	if err := activate(test, custom); err != nil {
		println("PLR110 driver overlay skipped:", err.Error())
		if test {
			os.Exit(1)
		}
	}
}
