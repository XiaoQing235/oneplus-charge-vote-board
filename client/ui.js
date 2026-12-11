"use strict";
const el = id => document.getElementById(id);
const show = (id, value) => { el(id).textContent = value; };
const text = (value, unit="") => value == null || value === "" ? "—" : value + unit;
const node = (tag, value) => {const n=document.createElement(tag); if(value!=null)n.textContent=value; return n;};
const protocols=["普通 USB","VOOC","SUPERVOOC","PD","QC","PPS","UFCS","PE 2.0"];
let page="live", snap=null, timer=null, fetching=false, writing=false, ended=false;
let reading=null;
let names=[], trail=[], frames=[], deadline=0, stopTimer=null, picked=null, lastCell="";
const value=id=>el(id).value;
function scaled(v,f,d){return Number.isFinite(v)?(v*f).toFixed(d):null;}
function watts(s){const {current_now:i,voltage_now:v}=s.battery;return Number.isFinite(i)&&Number.isFinite(v)?-i*v/1e9:null;}
function proto(s){return s.control.protocol_type==null?null:Number(s.control.protocol_type);}
function activeGroup(s){return ({1:"VOOC_CURR",2:"VOOC_CURR",5:"PPS_CURR",6:"UFCS_CURR"})[proto(s)]||"WIRED_ICL";}
function explain(s){
  if(s.usb.online===0)return "有线输入离线。请结合电池状态查看当前净功率。";
  if(s.usb.online==null||proto(s)==null)return "USB 在线状态或协议缺失，无法判定活跃通路。";
  if(s.battery.status==="Full")return "电池报告已充满。";
  if(s.control.mmi_charging_enable==="0")return "MMI 充电许可已关闭，可在控制中心查看。";
  const group=activeGroup(s), vote=s.groups[group]?.effective;
  if(!vote || vote.client==="none")return "当前通路没有可确认的有效票，请展开投票器查看。";
  const phrases={DEBUG_FORCE_CLIENT:"整组正在采用调试强制电流",STEP_VOTER:"原厂协议分段曲线正在选定电流",COOL_DOWN_VOTER:"系统场景与温控档正在限制电流",SLOW_CHG_VOTER:"慢充策略正在限流",CABLE_MAX_VOTER:"线材能力正在限流",ADAPTER_IMAX_VOTER:"适配器电流能力正在限流",BATT_TEMP_VOTER:"电池温度策略正在限流"};
  return (phrases[vote.client]||"当前通路由 "+vote.client+" 仲裁")+"，目标 "+vote.value+" mA。"+(group==="WIRED_ICL"?"电池侧还受 WIRED_FCC 约束。":"电池净功率随电压、转换和系统负载变化。");
}
function facts(id,rows){
  const box=el(id);box.replaceChildren();
  for(const [key,val] of rows)box.append(node("dt",key),node("dd",text(val)));
}
function graph(){
  const canvas=el("trend"),ctx=canvas.getContext("2d");
  const w=canvas.clientWidth||200,h=canvas.clientHeight||66,dpr=window.devicePixelRatio||1;
  canvas.width=Math.round(w*dpr);canvas.height=Math.round(h*dpr);ctx.scale(dpr,dpr);
  ctx.strokeStyle="#55847b";ctx.beginPath();ctx.moveTo(1,h-5);ctx.lineTo(w-1,h-5);ctx.stroke();
  if(!trail.length)return;
  const low=Math.min(0,...trail),hi=Math.max(1,...trail);ctx.strokeStyle="#ccf589";ctx.lineWidth=2.5;ctx.beginPath();
  trail.forEach((v,i)=>{const x=3+i*(w-6)/Math.max(1,trail.length-1),y=h-6-(v-low)*(h-12)/(hi-low);if(i===0)ctx.moveTo(x,y);else ctx.lineTo(x,y);});
  ctx.stroke();show("trendLabel","最近 "+trail.length+" 帧 · W");
}
function render(s){
  const p=watts(s), u=s.usb,b=s.battery,c=s.control;
  show("power",text(scaled(p,1,2)));show("electrical",text(scaled(b.voltage_now,1e-6,3)," V")+" × "+text(scaled(b.current_now,-.001,3)," A"));
  const protocol=protocols[proto(s)]||text(c.protocol_type);
  const box=el("metrics");box.replaceChildren();
  for(const [name,val] of [["当前协议",protocol],["电池电量",text(b.capacity,"%")],["电池温度",text(scaled(b.temp,.1,1)," ℃")],["算法壳温",text(scaled(s.shell_mC,.001,1)," ℃")]]){
    const div=node("div");div.append(node("small",name),node("strong",val));box.append(div);
  }
  show("reason",explain(s));
  const g=activeGroup(s),v=s.groups[g]?.effective;
  show("activeVote",g+" / "+(v?v.client+" · "+v.value+" mA":"—"));
  const forced=Object.entries(s.forced);el("warning").hidden=!forced.length;
  show("warntext","整组强制已启用 · "+forced.map(([n,val])=>n+" "+text(val)).join(" / "));
  const driver=s.driver_id===patchedId?"去亮屏票驱动":s.driver_id===stockId?"原厂驱动":s.driver_id?"未知驱动":"不可读";
  facts("facts",[["采样时间",new Date(s.time).toLocaleTimeString()],["USB 输入",u.online==null?null:u.online?"在线":"离线"],["USB 类型",u.usb_type],["母线读数",text(scaled(u.voltage_now,1e-6,2)," V")+" / "+text(scaled(u.current_now,1e-6,2)," A")],["适配器能力",text(scaled(c.adapter_power==null?null:Number(c.adapter_power),.001,1)," W")],["电池状态",b.status],["场景 / 热等级",text(s.policy.category)+" / "+text(s.policy.gear)],["场景基础档 / 下发档",text(s.policy.charge)+" / "+text(c.cool_down)],["驱动",driver],["Build ID",s.driver_id],["当前预设",presetNames[s.active_preset]||"未识别"],["只读绑定",s.readonly_bind==null?"未知":s.readonly_bind?"已绑定":"无单文件绑定"],["XML SHA-256",s.xml_hash],["智能充电保护",s.settings[keys[2]]],["投票目录",s.groups_readable?"可读":"不可读"]]);
  show("presetStatus","当前 "+(presetNames[s.active_preset]||"未识别")+" · 下次开机 "+(presetNames[s.selected_preset]||"未识别"));
  show("slowStatus","驱动回读（比例、瓦数、启用、当前限制） "+text(c.slow_chg_en));
  show("limitStatus","系统开关 "+text(s.settings[keys[0]])+" · 保存上限 "+text(s.settings[keys[1]],"%")+" · 驱动 "+text(c.chg_up_limit));
  show("expStatus","MMI "+text(c.mmi_charging_enable)+" · 旁路请求 "+text(s.settings[keys[3]])+" · PLC "+text(c.plc)+" · 降流档 "+text(c.cool_down));
  if(page==="live")graph();
  if(page==="curve") curves();
}
function recordStatus(){
 const left=Math.ceil((deadline-Date.now())/1000);
 show("recStatus",deadline?"剩余 "+Math.max(0,left)+" 秒 · 已记录 "+frames.length+" 帧":frames.length?"已结束 · "+frames.length+" 帧":"尚无记录");
 show("record",deadline?"结束记录":"开始记录");
}
function stopRecording(){deadline=0;clearTimeout(stopTimer);recordStatus();}
function schedule(){
 clearTimeout(timer);
 if(!ended&&!document.hidden&&!writing&&(page==="live"||page==="curve"||deadline))timer=setTimeout(refresh,3000);
}
async function refresh(){
 if(fetching||document.hidden||writing||ended)return;
 fetching=true;
 try{
  reading=call("snapshot");
  const s=await reading;if(document.hidden||ended||writing)return;
  const first=!snap;snap=s;
  if(first && s.selected_preset)el("preset").value=s.selected_preset;
  if(first){
   presetHelp();
   el("limit").value=s.settings[keys[0]]==="1"?s.settings[keys[1]]:"off";
   if(s.settings[keys[3]]!=null)el("bypass").value=s.settings[keys[3]];
   if(s.control.mmi_charging_enable!=null)el("mmi").value=s.control.mmi_charging_enable;
   if(s.control.cool_down!=null)el("cool").value=s.control.cool_down;
   const [pct,w]=String(s.control.slow_chg_en||"").split(",").map(Number);
   if(pct>=1&&pct<=100)el("slowPct").value=pct;
   if(w>=1&&w<=100)el("slowW").value=w;
  }
  const p=watts(s);if(p!=null){trail.push(p);if(trail.length>40)trail.shift();}
  if(deadline && Date.now()<=deadline)frames.push(s);
  render(s);recordStatus();
 } catch(e){show("notice","读取失败 · "+e.message+(snap?"（保留上次读数）":""));}
 finally{reading=null;fetching=false;schedule();}
}
function presetHelp(){show("presetHelp",({stock:"原厂热控 XML，仍加载去亮屏票驱动。",balanced:"普通应用热等级 2–3 采用 12 档，其他沿用原厂。",aggressive:"热等级 2–4 用 0 档，5/6/7 用 7/5/3 档，8 级起回原厂。"})[value("preset")]);}
function validNumber(id,lo,hi){
 const raw=value(id);if(!/^(0|[1-9][0-9]*)$/.test(raw)||Number(raw)<lo||Number(raw)>hi)throw new Error("请输入 "+lo+"–"+hi+" 的整数");
 return raw;
}
async function apply(action){
 if(writing)return;
 try{
  const g=value("forceGroup");let args;
  switch(action){
   case "preset":args=["set_preset",value("preset")];break;
   case "force":args=["set_force",g,validNumber("forceVal",1,forceMax[g])];break;
   case "release":args=["release_force",g];break;
   case "releaseAll":args=["release_force","all"];break;
   case "slowOn":case "slowOff":args=["set_slow_chg",action==="slowOn"?"1":"0",validNumber("slowPct",1,100),validNumber("slowW",1,100)];break;
   case "limit":args=["set_chg_limit",value("limit")];break;
   case "mmi":args=["set_mmi_chg",value("mmi")];break;
   case "bypass":args=["set_bypass",value("bypass")];break;
   case "cool":args=["set_cool_down",validNumber("cool",0,27)];break;
   default:throw new Error("未知操作");
  }
  writing=true;clearTimeout(timer);
  document.querySelectorAll("[data-act],#releaseWarn").forEach(b=>b.disabled=true);
  if(reading)await reading;
  const result=await call(...args);
  show("notice",result.message||"已释放选定范围的强制值");
 }catch(e){show("notice",e.message);}
 finally{writing=false;document.querySelectorAll("[data-act],#releaseWarn").forEach(b=>b.disabled=false);await refresh();}
}
async function loadVotes(){try{names=(await call("votables")).groups;voteList();}catch(e){show("voteCount",e.message);}}
function voteList(){
 const box=el("voteList");box.replaceChildren();
 const found=names.filter(n=>n.includes(value("search").trim().toUpperCase()));
 show("voteCount",found.length+" / "+names.length+" 组");
 for(const n of found){
  const d=node("details"),out=node("pre");d.append(node("summary",n),out);box.append(d);
  d.ontoggle=async()=>{if(!d.open)return;out.textContent="读取中…";try{
   const v=await call("votable_detail",n);out.textContent="force_active="+text(v.force_active)+"  force_val="+text(v.force_val)+"\n"+text(v.status);
  }catch(e){out.textContent=e.message;}};
 }
}
function tableRow(parent,values,tag="td"){const row=node("tr");for(const v of values)row.append(node(tag,v));parent.append(row);return row;}
function curves(){
 const key=value("branch"),d=CURVES[key],pct=snap?.battery.capacity,raw=snap?.shell_mC;
 const t=raw==null?null:raw/1000;
 const si=pct==null||pct<0?-1:d.soc.slice(1).findIndex(v=>pct<=v);
 const ti=t==null||t<d.temp[0]/10?-1:d.temp.slice(1).findIndex(v=>t<v/10);
 const estimated=si>=0&&ti>=0;
 const group=i=>i===0?"≤"+d.soc[1]+"%":(d.soc[i]+1)+"–"+d.soc[i+1]+"%";
 const range=i=>(d.temp[i]/10)+"–"+(d.temp[i+1]/10);
 show("curveState",estimated?"当前 "+pct+"% / "+t.toFixed(1)+" ℃ · 所选分支推算格已描边。实际按协议初始化时的状态选表。":"当前读数缺失或超出表范围。可手动选格查看。");
 const ci=picked||[estimated?si:0,estimated?ti:0], stamp=[key,si,ti,...ci].join(":");
 if(lastCell===stamp)return;lastCell=stamp;
 const matrix=el("matrix");matrix.replaceChildren();tableRow(matrix,["SOC / ℃",...d.temp.slice(1).map((_,i)=>range(i))],"th");
 d.rows.forEach((temps,i)=>{const row=tableRow(matrix,[group(i)],"th");
  temps.forEach((entries,j)=>{const td=node("td"),btn=node("button",entries[0][2]);
   if(i===si&&j===ti)btn.classList.add("estimate");if(i===ci[0]&&j===ci[1])btn.classList.add("chosen");
   btn.setAttribute("aria-label",group(i)+" "+range(j)+" ℃ "+entries[0][2]+" mA");
   btn.onclick=()=>{picked=[i,j];curves();};td.append(btn);row.append(td);});
 });
 show("curveTitle",group(ci[0])+" · "+range(ci[1])+" ℃");
 const table=el("tuples");table.replaceChildren();tableRow(table,["段","VBUS mV","电芯 mV","IBUS mA","标志","秒"],"th");
 d.rows[ci[0]][ci[1]].forEach((tuple,i)=>tableRow(table,[i+1,...tuple]));
}
async function copyReport(){
 if(!snap)return;
 const data={mode:preview?"Mock":"KernelSU",version:"0.7.0",unit:"battery.current_now=mA, voltage_now=µV, net_W=-I*V/1e9",
  samples:(frames.length?frames:[snap]).map(s=>({time:new Date(s.time).toISOString(),watts:watts(s),soc:s.battery.capacity,temp:s.battery.temp,shell_mC:s.shell_mC,protocol:proto(s),policy:s.policy,group:activeGroup(s),vote:s.groups[activeGroup(s)]?.effective})),latest:snap};
 const output=JSON.stringify(data,null,2),box=el("exportText");
 try{await navigator.clipboard.writeText(output);show("notice","报告已复制");}
 catch{box.hidden=false;box.value=output;box.focus();box.select();let copied=false;try{copied=document.execCommand("copy");}catch{}show("notice",copied?"报告已复制":"报告已选中，可长按复制");}
}
function selectPage(id){
 page=id;document.querySelectorAll("main>section").forEach(s=>s.hidden=s.id!==id);
 document.querySelectorAll("[data-page]").forEach(b=>{if(b.dataset.page===id)b.setAttribute("aria-current","page");else b.removeAttribute("aria-current");});
 if(id==="lab")discover().catch(e=>note(e.message));if(id==="votes")loadVotes();if(id==="curve")curves();if(id!=="votes")refresh();else schedule();
}
document.querySelectorAll("[data-page]").forEach(b=>b.onclick=()=>selectPage(b.dataset.page));
document.querySelectorAll("[data-act]").forEach(b=>b.onclick=()=>apply(b.dataset.act));
el("releaseWarn").onclick=()=>apply("releaseAll");el("search").oninput=voteList;
el("preset").onchange=presetHelp;el("branch").onchange=()=>{picked=null;curves();};
function forceRange(){el("forceVal").max=forceMax[value("forceGroup")];el("forceVal").placeholder="1–"+el("forceVal").max;}
el("forceGroup").onchange=forceRange;forceRange();presetHelp();
el("record").onclick=()=>{
 if(deadline){stopRecording();return;}frames=[];const ms=Number(value("duration"))*1000;
 deadline=Date.now()+ms;stopTimer=setTimeout(stopRecording,ms);recordStatus();refresh();
};
el("copy").onclick=copyReport;
function pause(){clearTimeout(timer);stopRecording();}
document.addEventListener("visibilitychange",()=>{if(document.hidden)pause();else refresh();});
window.addEventListener("pagehide",()=>{ended=true;pause();});
window.addEventListener("pageshow",()=>{if(ended){ended=false;refresh();}});
show("mode",preview?"Mock 预览":"KernelSU");refresh();
