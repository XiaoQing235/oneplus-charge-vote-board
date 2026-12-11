import asyncio
import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
from urllib.request import urlopen
import websockets

async def check(port):
    base = f"http://127.0.0.1:{port}"
    target = next(t for t in json.load(urlopen(base+"/json/list")) if t["type"]=="page")
    async with websockets.connect(target["webSocketDebuggerUrl"],max_size=8_000_000) as ws:
        seq=0
        errors=[]
        async def send(method, params=None):
            nonlocal seq
            seq+=1
            await ws.send(json.dumps({"id":seq,"method":method,"params":params or {}}))
            while True:
                msg=json.loads(await ws.recv())
                if msg.get("method")=="Runtime.exceptionThrown": errors.append(msg["params"]["exceptionDetails"])
                if msg.get("id")==seq:
                    assert "error" not in msg,msg
                    return msg["result"]
        async def evaluate(expr):
            result=await send("Runtime.evaluate",{"expression":expr,"returnByValue":True,"awaitPromise":True})
            assert "exceptionDetails" not in result,result
            return result["result"].get("value")
        await send("Runtime.enable")
        await send("Page.enable")
        await send("Emulation.setDeviceMetricsOverride",{"width":390,"height":844,"deviceScaleFactor":1,"mobile":True})
        await send("Page.navigate",{"url":(Path(__file__).resolve().parents[1]/"dist/client.html").as_uri()})
        for _ in range(30):
            if await evaluate("document.getElementById('power')?.textContent")== "24.08":break
            await asyncio.sleep(.1)
        assert await evaluate("document.getElementById('power').textContent")=="24.08"
        assert await evaluate("preview && document.documentElement.scrollWidth<=390")
        await evaluate("selectPage('control');el('forceVal').value='1363';apply('force')")
        assert await evaluate("!el('warning').hidden && snap.groups.UFCS_CURR.force_val===1363")
        await evaluate("apply('releaseAll')")
        assert await evaluate("el('warning').hidden")
        await evaluate("el('preset').value='balanced';apply('preset')")
        assert await evaluate("snap.selected_preset==='balanced' && snap.active_preset==='aggressive'")
        await evaluate("selectPage('votes');loadVotes()")
        await evaluate("el('search').value='UFCS';voteList();el('voteList').querySelector('details').open=true")
        await asyncio.sleep(.15)
        assert await evaluate("el('voteList').querySelector('pre').textContent.includes('STEP_VOTER')")
        for color in ("dark","light"):
            await send("Emulation.setEmulatedMedia",{"features":[{"name":"prefers-color-scheme","value":color}]})
            for branch in ("oplus","third"):
                await evaluate(f"selectPage('curve');el('branch').value='{branch}';el('branch').onchange()")
                assert await evaluate("el('matrix').querySelectorAll('button').length===42 && el('matrix').querySelectorAll('.estimate').length===1")
                await evaluate("el('matrix').querySelectorAll('button')[20].click()")
                assert await evaluate("el('tuples').rows.length>1 && document.documentElement.scrollWidth<=390")
        await evaluate("selectPage('live')")
        await asyncio.sleep(.2)
        await evaluate("el('record').click()")
        await asyncio.sleep(.3)
        assert await evaluate("frames.length>0")
        await evaluate("el('record').click(); copyReport()")
        assert await evaluate("deadline===0 && el('notice').textContent.includes('报告')")
        await evaluate("dispatchEvent(new Event('pagehide'))")
        assert await evaluate("ended && !deadline")
        await evaluate("selectPage('lab'); discover()")
        assert await evaluate("!!caps && caps.protocolVersion===1")
        await evaluate("runLab('plc-vote')")
        assert await evaluate("JSON.parse(byId('lab-result').textContent).actual==='1'")
        await evaluate("let f=new DataTransfer();f.items.add(new File([thermalXML({1:4})],'sample.xml'));byId('thermal-file').files=f.files;runLab('thermal-now')")
        assert await evaluate("mock.control.cool_down==='4'")
        await evaluate("byId('profile-name').value='demo';byId('gw-value').value='7';runLab('queue-write')")
        await evaluate("runLab('save_profile')")
        await evaluate("runLab('clear');runLab('get_profile')")
        assert await evaluate("actions.length===1")
        await evaluate("runLab('apply')")
        assert await evaluate("mock.control.cool_down==='7'")
        await evaluate("runLab('delete_profile')")
        assert await evaluate("simulated.size===0")
        assert not errors,errors
        print("PASS offline mobile 390x844, five tabs, 84 curves, both themes, force/release, pending preset, filter/detail, record/export, pagehide, gateway discovery and profile CRUD")

with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as profile:
    edge=Path(os.environ["ProgramFiles(x86)"])/"Microsoft/Edge/Application/msedge.exe"
    proc=subprocess.Popen([str(edge),"--headless=new","--disable-gpu","--no-first-run","--disable-extensions","--disable-background-networking","--remote-debugging-port=0","--user-data-dir="+profile,"about:blank"],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    try:
        port_file=Path(profile)/"DevToolsActivePort"
        for _ in range(100):
            if port_file.exists():break
            if proc.poll() is not None:raise RuntimeError("isolated browser exited")
            time.sleep(.1)
        asyncio.run(asyncio.wait_for(check(int(port_file.read_text().splitlines()[0])),35))
    finally:
        proc.terminate()
        proc.wait(timeout=10)
