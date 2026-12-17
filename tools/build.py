"""Build and verify the KernelSU charging gateway."""
import argparse
import hashlib
import os
from pathlib import Path
import stat
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
GENERATED = ROOT/"android-app/build/generated/chargeNative"
def scan():
    # Gradle holds Windows locks in android-app/.gradle during this task.
    roots = [p.name for p in ROOT.iterdir() if p.name not in (".git","android-app")]
    roots.extend(str(p.relative_to(ROOT)) for p in (ROOT/"android-app").iterdir()
                 if p.name not in (".gradle",".kotlin","build"))
    subprocess.run(["betterleaks","dir",*roots,"--config",".gitleaks.toml","--regex-engine","stdlib","--redact","--no-banner"],cwd=ROOT,check=True)
def pack(path, files, executable=()):
    with ZipFile(path,"w") as archive:
        for name, data in sorted(files.items()):
            entry = ZipInfo(name, (2026,12,11,0,0,0))
            entry.create_system=3
            entry.external_attr=(stat.S_IFREG | (0o755 if name in executable else 0o644)) << 16
            entry.compress_type=ZIP_DEFLATED
            archive.writestr(entry,data)
    with ZipFile(path) as archive:
        assert archive.testzip() is None
        assert all(archive.read(k)==v for k,v in files.items())
    print(path.name,hashlib.sha256(path.read_bytes()).hexdigest())
def gateway():
    files={p.relative_to(ROOT/"gateway").as_posix():p.read_bytes() for p in (ROOT/"gateway").rglob("*")
           if p.is_file() and p.relative_to(ROOT/"gateway").parts[0] not in ("webroot", "bin")}
    for name in ("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md", "licenses/Go-BSD.txt"):
        files[name]=(ROOT/name).read_bytes()
    files["stock.xml"]=(ROOT/"reference/thermal-stock.xml").read_bytes()
    assert hashlib.sha256(files["stock.xml"].replace(b"\n",b"\r\n")).hexdigest()=="ad3ae0caa06c28267d3c3f711dd7835300616d92050de98cc3e364efe995d0dd"
    assert all(b"\r" not in data for name,data in files.items() if name.endswith((".sh",".prop",".xml",".conf")))
    assert hashlib.sha256(files["preinit/driver.erofs"]).hexdigest()=="d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc"
    subprocess.run(["go","test","./ctl"],cwd=ROOT/"native",check=True)
    with tempfile.TemporaryDirectory() as tmp:
        for package, dest in [("./ctl","libchargeboard.so"),("./ctl","bin/gateway"),(".","preinit/bin/plr705-led")]:
            out=Path(tmp)/Path(dest).name
            tags = ["-tags=boot"] if dest == "bin/gateway" else []
            subprocess.run(["go","build",*tags,"-trimpath","-buildvcs=false","-ldflags","-s -w","-o",str(out),package],
                cwd=ROOT/"native",env=dict(os.environ,CGO_ENABLED="0",GOOS="linux",GOARCH="arm64"),check=True)
            scan()
            data=out.read_bytes()
            assert data[:4]==b"\x7fELF" and int.from_bytes(data[18:20],"little")==183
            if dest == "libchargeboard.so":
                lib = GENERATED/"jniLibs/arm64-v8a"/dest
                lib.parent.mkdir(parents=True,exist_ok=True)
                lib.write_bytes(data)
            else:
                files[dest]=data
    files["driver.erofs"]=files.pop("preinit/driver.erofs")
    assert sum(len(v) for k,v in files.items() if k.startswith("preinit/"))<=4*1024*1024
    (GENERATED/"assets").mkdir(parents=True,exist_ok=True)
    pack(GENERATED/"assets/boot-helper.zip",files,
        {k for k in files if k.endswith(".sh")}|{"bin/gateway","preinit/bin/plr705-led"})
    scan()
if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("component",choices=["gateway"],nargs="?",default="gateway")
    cli.parse_args()
    DIST.mkdir(exist_ok=True)
    gateway()
