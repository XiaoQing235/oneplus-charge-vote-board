const info = document.querySelector("#info");
function refresh() {
  if (!window.ksu) { info.textContent = "请在 KernelSU 中查看底座状态。"; return; }
  window.boardCap = (code, out) => {
    try {
      const capEnv = JSON.parse(out);
      if (Number(code) || !capEnv.ok) throw Error(capEnv.error);
      const c = capEnv.data;
      window.boardStatus = (code2, out2) => {
        try {
          const envelope = JSON.parse(out2);
          if (Number(code2) || !envelope.ok) throw Error(envelope.error);
          const s = envelope.data;
          info.textContent =
            "网关   v" + c.gatewayVersion + " (协议 v" + c.protocolVersion + ")\n" +
            "机型   " + (c.model || "未知") + " · " + (c.firmware || "未知") + "\n" +
            "驱动   " + (s.driver_id || "未上报") + "\n" +
            "XML    " + (s.xml_hash || "未上报") + "\n" +
            "槽位   " + JSON.stringify(s.slots, null, 2);
        } catch (e) { info.textContent = e.message; }
      };
      window.ksu.exec("echo '{}' | /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh snapshot", "{}", "boardStatus");
    } catch (e) { info.textContent = e.message; }
  };
  window.ksu.exec("echo '{}' | /system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh capabilities", "{}", "boardCap");
}
document.querySelector("#refresh").onclick = refresh;
refresh();
