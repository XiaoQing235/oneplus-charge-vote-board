"""Atomically install the trusted local WebUI using an already authorized root ADB device."""
import hashlib
import pathlib
import re
import subprocess
import sys

def adb(*args):
    return subprocess.check_output(["adb","-d",*args],text=True).strip()

def deploy(file):
    digest=hashlib.sha256(file.read_bytes()).hexdigest()
    stage=adb("shell","mktemp","-d","/data/local/tmp/board-ui.XXXXXX")
    if not re.fullmatch(r"/data/local/tmp/board-ui\.[A-Za-z0-9]+",stage):
        raise RuntimeError("Unexpected staging directory")
    try:
        adb("push",str(file),stage+"/ui")
        # Verify after copying into a root-only directory, before publishing by rename.
        script=f"""set -eu
umask 077
base=/data/adb/plr_charge/ui
mkdir -p "$base"
chmod 0700 /data/adb/plr_charge "$base"
tmp=$(mktemp "$base/.update.XXXXXXXX")
trap 'rm -f "$tmp"' EXIT
cat {stage}/ui > "$tmp"
actual=$(sha256sum "$tmp")
[ "${{actual%% *}}" = {digest} ]
chmod 0600 "$tmp"
mv -f "$tmp" "$base/client.html"
"""
        subprocess.run(["adb","-d","shell","-T","su -c '/system/bin/sh -s'"],input=script.encode(),check=True)
        print("Installed client",digest)
    finally:
        adb("shell","rm","-f",stage+"/ui")
        adb("shell","rmdir",stage)

if __name__=="__main__":
    default=pathlib.Path(__file__).resolve().parent/"client.html"
    if not default.is_file(): default=pathlib.Path(__file__).resolve().parents[1]/"dist/client.html"
    deploy(pathlib.Path(sys.argv[1]) if len(sys.argv)>1 else default)
