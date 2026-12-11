"""Build the independent gateway and/or the self-contained offline control board."""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
VERSION = "0.8.0"
def scan():
    subprocess.run(["betterleaks","dir",".","--config",".gitleaks.toml","--regex-engine","stdlib","--redact","--no-banner"],cwd=ROOT,check=True)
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
def asset(name):
    return (ROOT/"client"/name).read_text(encoding="utf-8")
def integrity(s):
    return "'sha256-"+base64.b64encode(hashlib.sha256(s.encode()).digest()).decode()+"'"
def client():
    html=asset("index.html").replace("<!--LAB-->",asset("lab.html"))
    xml=(ROOT/"reference/thermal-stock.xml").read_text(encoding="utf-8")
    stock="const STOCK_XML = "+json.dumps(xml,ensure_ascii=True).replace("<","\\u003c")+";"
    html=html.replace("<!--STOCK-->","<script>"+stock+"</script>")
    digests=[integrity(stock)]
    def script(m):
        code=asset(m[1])
        assert "</script" not in code.lower()
        digests.append(integrity(code))
        return "<script>"+code+"</script>"
    html=re.sub(r'<script src="([a-z]+\.js)"></script>',script,html)
    css=asset("ui.css")
    html=html.replace('<link rel="stylesheet" href="ui.css">',"<style>"+css+"</style>")
    html=html.replace("script-src 'self'","script-src "+" ".join(digests)).replace("style-src 'self'","style-src "+integrity(css))
    assert "<script src=" not in html and "<!--LAB-->" not in html
    data=html.encode()
    (DIST/"client.html").write_bytes(data)
    pack(DIST/f"charge-vote-board-client-{VERSION}.zip",{"client.html":data,"deploy_client.py":(ROOT/"tools/deploy_client.py").read_bytes()})
    scan()
def gateway():
    files={p.relative_to(ROOT/"gateway").as_posix():p.read_bytes() for p in (ROOT/"gateway").rglob("*") if p.is_file()}
    files["stock.xml"]=(ROOT/"reference/thermal-stock.xml").read_bytes()
    assert hashlib.sha256(files["stock.xml"].replace(b"\n",b"\r\n")).hexdigest()=="ad3ae0caa06c28267d3c3f711dd7835300616d92050de98cc3e364efe995d0dd"
    assert all(b"\r" not in data for name,data in files.items() if name.endswith((".sh",".prop",".xml",".conf")))
    assert hashlib.sha256(files["preinit/driver.erofs"]).hexdigest()=="d21cad42325fe04699cf4140985e48f0675ca26bb77e96c2f37cef424c0f16fc"
    subprocess.run(["go","test","./ctl"],cwd=ROOT/"native",check=True)
    with tempfile.TemporaryDirectory() as tmp:
        for package, dest in [("./ctl","bin/gateway"),(".","preinit/bin/plr705-led")]:
            out=Path(tmp)/Path(dest).name
            subprocess.run(["go","build","-trimpath","-buildvcs=false","-ldflags","-s -w","-o",str(out),package],
                cwd=ROOT/"native",env=dict(os.environ,CGO_ENABLED="0",GOOS="linux",GOARCH="arm64"),check=True)
            scan()
            data=out.read_bytes()
            assert data[:4]==b"\x7fELF" and int.from_bytes(data[18:20],"little")==183
            files[dest]=data
    assert sum(len(v) for k,v in files.items() if k.startswith("preinit/"))<=4*1024*1024
    pack(DIST/f"charge-vote-board-gateway-{VERSION}.zip",files,
        {k for k in files if k.endswith(".sh")}|{"bin/gateway","preinit/bin/plr705-led"})
    scan()
if __name__=="__main__":
    cli=argparse.ArgumentParser()
    cli.add_argument("component",choices=["all","gateway","client"],nargs="?",default="all")
    component=cli.parse_args().component
    DIST.mkdir(exist_ok=True)
    if component in ("all","gateway"):gateway()
    if component in ("all","client"):client()
