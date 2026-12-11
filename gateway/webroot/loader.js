"use strict";
if (typeof ksu === "undefined") {
  document.getElementById("info").textContent = "请从 KernelSU 打开，或打开独立客户端预览。";
} else {
  window.loadBoard = (code, output) => {
    delete window.loadBoard;
    try {
      if (Number(code) !== 0 || !output.trim()) throw Error("客户端尚未部署。请用客户端包内的部署工具安装。");
      const bytes = Uint8Array.from(atob(output.trim()), c => c.charCodeAt(0));
      document.open(); document.write(new TextDecoder().decode(bytes)); document.close();
    } catch (e) { document.getElementById("info").textContent = e.message; }
  };
  ksu.exec("base64 /data/adb/plr_charge/ui/client.html", "{}", "loadBoard");
}

