"use strict";
const byId=id=>document.getElementById(id);
let caps=null, actions=[];
const note=(value)=>{byId("lab-result").textContent=typeof value==="string"?value:JSON.stringify(value,null,2);};
function choice(select,items){select.replaceChildren(...items.map(v=>{const o=document.createElement("option");o.value=v;o.textContent=v;return o;}));}
function updateField(){const key=byId("gw-key").value,r=caps?.resources[key];byId("gw-hint").textContent=r?.write?JSON.stringify(r.write):r?.reason||"只读";byId("gw-write").disabled=!r?.write;}
function showGroup(){
 const spec=caps?.groups[byId("gw-group").value]?.bounds;
 byId("group-hint").textContent=spec?spec.min+"–"+spec.max+" · "+(spec.note||""):"";
}
async function discover(){
 caps=await gateway("capabilities");
 if(caps.protocolVersion!==1)throw Error("协议版本不兼容");
 choice(byId("gw-key"),Object.keys(caps.resources).sort());
 choice(byId("gw-group"),Object.keys(caps.groups).filter(g=>caps.groups[g].force).sort());
 document.querySelector('[data-lab="plc-vote"]').disabled=!caps.groups.PLC_FORCE_BUCK?.vote;
 updateField();showGroup();note({version:caps.gatewayVersion,slots:caps.slots});
}
function stagedActions(){
 byId("recipe").textContent=actions.length?actions.map((a,i)=>(i+1)+". "+a.op+" "+JSON.stringify(a.args)).join("\n"):"尚无操作";
}
function op(name,args){return {op:name,args};}
function fieldOp(){const key=byId("gw-key").value;if(!caps?.resources[key]?.write)throw Error("该项只读");return op("write",{key,value:byId("gw-value").value.trim()});}
function forceOp(){return op("force",{group:byId("gw-group").value,value:byId("gw-ma").value.trim()});}
function checkedAction(a){if(!a||!["write","force","release","vote"].includes(a.op)||typeof a.args!=="object"||a.args===null)throw Error("预设动作无效");return a;}
async function runLab(id){
 if(!caps&&id!=="discover")await discover();
 const key=byId("gw-key").value,group=byId("gw-group").value,name=byId("profile-name").value.trim();
 switch(id){
 case "discover":return discover();
 case "inspect":return note(await gateway("inspect",{key}));
 case "read":return note(await gateway("read_batch",{keys:[key]}));
 case "write":{const a=fieldOp();return note(await gateway(a.op,a.args));}
 case "queue-write":actions.push(fieldOp());break;
 case "force":{const a=forceOp();return note(await gateway(a.op,a.args));}
 case "queue-force":actions.push(forceOp());break;
 case "release":return note(await gateway("release",{group}));
 case "plc-vote":return note(await gateway("vote",{group:"PLC_FORCE_BUCK",value:byId("plc-user").value}));
 case "journal":case "restore_all":case "profiles":return note(await gateway(id));
 case "clear":actions=[];break;
 case "pop":actions.pop();break;
 case "save_profile":return note(await gateway(id,{name,value:JSON.stringify(actions)}));
 case "get_profile":{const list=JSON.parse(await gateway(id,{name}));if(!Array.isArray(list)||list.length>128)throw Error("预设格式无效");actions=list.map(checkedAction);break;}
 case "delete_profile":return note(await gateway(id,{name}));
 case "apply":{
   const results=[];for(const action of actions){try{checkedAction(action);results.push(await gateway(action.op,action.args));}catch(e){results.push({failed:action,error:e.message});break;}}return note(results);}
 case "driver":return note(await gateway("stage_driver",{value:byId("driver-mode").value}));
 case "xml":case "thermal-now":{
   const file=byId("thermal-file").files[0];if(!file||file.size>270000)throw Error("请选择适配 XML，最大 270 KB");
   const value=await file.text();await gateway("stage_thermal",{value});
   if(id==="xml")return note("已暂存，下次开机应用");
   const state=await gateway("snapshot"), gear=state.policy?.gear;
   if(state.policy?.category!=="common_config"||!Number.isInteger(gear))return note("已暂存；当前场景未命中普通应用规则");
   const doc=new DOMParser().parseFromString(value,"text/xml"),row=doc.querySelector('default > common_config > gear_config[tempGear="'+gear+'"]');
   const level=row?.getAttribute("charge");
   if(level==null)return note("已暂存；该热等级继承原厂充电档");
   return note({boot:"staged",current:await gateway("write",{key:"/sys/class/oplus_chg/battery/cool_down",value:level})});
 }
 case "clear_thermal":return note(await gateway(id));
 }stagedActions();
}
let labBusy=false;
document.querySelectorAll("[data-lab]").forEach(btn=>{btn.onclick=async()=>{if(labBusy)return;labBusy=true;try{await runLab(btn.dataset.lab);}catch(e){note(e.message);}finally{labBusy=false;}};});
byId("gw-key").onchange=updateField;
byId("gw-group").onchange=showGroup;
stagedActions();
