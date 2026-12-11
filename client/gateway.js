"use strict";
const protocolCommands = new Set("capabilities snapshot read_batch inspect votable_detail journal force release release_all restore_all write profiles save_profile get_profile delete_profile stage_thermal clear_thermal stage_driver vote".split(" "));
const endpoint = "/system/bin/sh /data/adb/modules/plr_screen_charge/bin/gateway.sh";
function execBoard(command) {
  return new Promise((resolve,reject) => {
    const id = "boardCallback"+(++callNumber);
    const timer = setTimeout(() => { delete window[id]; reject(Error("网关超时，请重新读取状态")); },35000);
    window[id]=(code,stdout,stderr)=>{clearTimeout(timer);delete window[id];resolve({code:Number(code),stdout,stderr});};
    try {window.ksu.exec(command,"{}",id);} catch(e){clearTimeout(timer);delete window[id];reject(e);}
  });
}
async function gateway(command, request={}) {
  if(!protocolCommands.has(command))throw Error("未知网关原语");
  if(preview)return mockGateway(command,request);
  const bytes=new TextEncoder().encode(JSON.stringify(request));
  if(bytes.length>524288)throw Error("请求超过 512 KiB");
  let binary="";for(let i=0;i<bytes.length;i+=8192)binary+=String.fromCharCode(...bytes.subarray(i,i+8192));
  const b64=btoa(binary);let result;
  if(b64.length<24000)result=await execBoard("printf %s '"+b64+"' | base64 -d | "+endpoint+" "+command);
  else {
    const tmp=await execBoard("umask 077; mktemp /data/adb/plr_charge/.request.XXXXXXXX");const path=tmp.stdout.trim();
    if(tmp.code||!/^\/data\/adb\/plr_charge\/\.request\.[A-Za-z0-9]+$/.test(path))throw Error("临时请求创建失败");
    try{
      for(let i=0;i<b64.length;i+=20000){const saved=await execBoard("printf %s '"+b64.slice(i,i+20000)+"' >> "+path);if(saved.code)throw Error("请求分块写入失败");}
      result=await execBoard("base64 -d "+path+" | "+endpoint+" "+command);
    }finally{await execBoard("rm -f "+path);}
  }
  let out;try{out=JSON.parse(result.stdout);}catch{throw Error(result.stderr||"网关未返回 JSON");}
  if(result.code||!out.ok)throw Error((out.code||"io")+" · "+(out.error||"请求失败"));
  return out.data;
}
const presetsByName={stock:{},balanced:{2:12,3:12},aggressive:{2:0,3:0,4:0,5:7,6:5,7:3}};
function thermalXML(rows){
  const doc=new DOMParser().parseFromString(STOCK_XML,"text/xml");for(const row of doc.querySelectorAll("default > common_config > gear_config")){
    const g=row.getAttribute("tempGear");if(Object.hasOwn(rows,g)){row.setAttribute("charge",String(rows[g]));row.setAttribute("speedChargeAdd","0");}}
  return new XMLSerializer().serializeToString(doc);
}
async function compat(args) {
 const [cmd,a,b,c]=args, base="/sys/class/oplus_chg/";
 if(cmd==="snapshot"){const s=await gateway("snapshot");s.selected_preset=s.staged_thermal?"custom":"stock";return s;}
 if(cmd==="votables"){const cap=await gateway("capabilities");return {groups:Object.keys(cap.groups).filter(g=>cap.groups[g].present!==false).sort()};}
 if(cmd==="votable_detail"){const data=await gateway(cmd,{group:a});return {name:a,...data};}
 let out;
 switch(cmd){
 case "set_force":out=await gateway("force",{group:a,value:b});break;
 case "release_force":out=await gateway(a==="all"?"release_all":"release",a==="all"?{}:{group:a});break;
 case "set_preset":out=a==="stock"?await gateway("clear_thermal"):await gateway("stage_thermal",{value:thermalXML(presetsByName[a])});break;
 case "set_bypass":out=await gateway("write",{key:"setting:"+keys[3],value:a});break;
 case "set_slow_chg":out=await gateway("write",{key:base+"battery/slow_chg_en",value:[b,c,a].join(",")});break;
 case "set_chg_limit":{
   const k=base+"common/chg_up_limit",cur=await gateway("read_batch",{keys:[k]});const f=(cur[k]?.value||"").split(",");
   if(f.length!==5)throw Error("上限原始五字段不可读");if(a==="off")f[0]="0";else{f[0]="1";f[1]=a;f[3]=a;}
   out=await gateway("write",{key:k,value:f.join(",")});break;}
 case "set_mmi_chg":out=await gateway("write",{key:base+"battery/mmi_charging_enable",value:a});break;
 case "set_cool_down":out=await gateway("write",{key:base+"battery/cool_down",value:a});break;
 default:throw Error("不支持的操作");
 }
 if(out?.complete===false)throw Error(JSON.stringify(out.results));
 return {ok:true,message:cmd==="set_preset"?"已暂存，下次开机生效":"操作已回读"};
}
const simulated=new Map();
function mockGateway(name,q){
 const simple="/sys/class/oplus_chg/battery/cool_down";
 if(name==="capabilities")return {protocolVersion:1,gatewayVersion:"预览",resources:{[simple]:{key:simple,read:true,write:{format:"int",min:0,max:27}}},groups:{UFCS_CURR:{force:true,bounds:{min:1,max:9100,note:"mA"}},PLC_FORCE_BUCK:{vote:true,force:false},FV_MAX:{force:false,reason:"预览未采集电压"}},commands:[...protocolCommands],slots:{"thermal.xml":"next_boot","driver_mode":"next_preinit","charge.cfg":"unsupported"}};
 if(name==="profiles")return [...simulated.keys()];
 if(name==="save_profile"){simulated.set(q.name,q.value);return "saved";}
 if(name==="delete_profile"){simulated.delete(q.name);return "deleted";}
 if(name==="get_profile"){if(!simulated.has(q.name))throw Error("未找到预设");return simulated.get(q.name);}
 if(name==="read_batch")return Object.fromEntries(q.keys.map(k=>[k,{value:k===simple?mock.control.cool_down:"Mock"}]));
 if(name==="write"){if(q.key===simple)mock.control.cool_down=q.value;return {actual:q.value};}
 if(name==="snapshot")return mockCall(["snapshot"]);
 if(name==="inspect")return mockGateway("capabilities",{}).resources[q.key];
 if(name==="force")return mockCall(["set_force",q.group,q.value]);
 if(name==="release")return mockCall(["release_force",q.group]);
 if(name==="release_all")return mockCall(["release_force","all"]);
 if(name==="votable_detail")return mockCall([name,q.group]);
 if(name==="vote"&&q.group==="PLC_FORCE_BUCK"&&["0","1"].includes(q.value))return {preview:true,actual:q.value};
 return {preview:true,command:name};
}
