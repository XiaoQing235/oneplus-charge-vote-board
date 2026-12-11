const info = document.querySelector("#info");
function refresh() {
  if (!window.ksu) { info.textContent = "请在 KernelSU 中查看底座状态。"; return; }
  window.boardStatus = (code, out) => {
    try {
      const envelope = JSON.parse(out);
      if (Number(code) || !envelope.ok) throw Error(envelope.error);
      const s = envelope.data;
      info.textContent = "驱动   " + (s.driver_id || "未上报") + "\\nXML   " + (s.xml_hash || "未上报") + "\\n槽位   " + JSON.stringify(s.slots,null,2);
    } catch (e) { info.textContent = e.message; }
  };
  window.ksu.exec("echo '{}' | /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh snapshot","{}","boardStatus");
}
document.querySelector("#refresh").onclick=refresh;
refresh();
