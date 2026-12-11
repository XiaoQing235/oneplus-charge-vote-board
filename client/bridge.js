"use strict";
const preview = !("ksu" in window);
const forceMax = {UFCS_CURR:9100, VOOC_CURR:9500, PPS_CURR:5000};
const presetNames = {stock:"原厂热控", balanced:"均衡", aggressive:"性能", custom:"自定义",legacy05:"0.5.0 热控"};
const keys = ["regular_charge_protection_switch_state","regular_charge_protection_open_power_level","smart_charge_protection_switch_state","bypass_charge_state"];
const patchedId = "523cea8b43f39a2f79c4dcab29732ce049062d23";
const stockId = "538fb0eda58d371f55a45b36d9de45d406638040";
let callNumber = 0;

const sampleGroups = {};
for (const [name, client, value] of [["UFCS_CURR","STEP_VOTER",3000],["VOOC_CURR","DEF_VOTER",9500],["PPS_CURR","MAX_VOTER",5000],["WIRED_FCC","SPEC_VOTER",2200],["WIRED_ICL","USB_PSY_VOTER",3000],["COOL_DOWN","none",-22]]) {
  sampleGroups[name] = {effective:{client,type:"Min",value},force_active:0,force_val:0};
}
const mock = {
  ok:true,driver_id:patchedId,xml_hash:"639bbddb3796a55a14c2303f1538c62a95bb1a14f04efb45fd730b3ac000d8f7",
  selected_preset:"aggressive",active_preset:"aggressive",readonly_bind:true,shell_mC:30150,
  battery:{capacity:61,temp:293,status:"Charging",voltage_now:4144000,current_now:-5810},
  usb:{online:1,usb_type:"Unknown SDP [DCP] PD",voltage_now:8525000,current_now:3000000,current_max:3000000},
  control:{chg_up_limit:"1,95,1,95,10",mmi_charging_enable:"1",slow_chg_en:"100,25,0,0",cool_down:"0",plc:"status=2",protocol_type:"6",adapter_power:"100000",cpa_power:"100000",voocchg_ing:"0",ppschg_ing:"0"},
  settings:Object.fromEntries(keys.map((k,i)=>[k,["1","95","0","0"][i]])),groups:sampleGroups,policy:{category:"common_config",gear:1,charge:0}
};
function mockCall([cmd,a,b,c]) {
  const groups=mock.groups;
  if (cmd==="snapshot") {
    const s=JSON.parse(JSON.stringify(mock));
    s.time=Date.now(); s.duration_ms=42; s.groups_readable=true;
    s.forced=Object.fromEntries(Object.entries(s.groups).filter(([,g])=>g.force_active).map(([n,g])=>[n,g.force_val]));
    for(const g of Object.values(s.groups)) if(g.force_active) g.effective={client:"DEBUG_FORCE_CLIENT",type:"Min",value:g.force_val};
    return s;
  }
  if(cmd==="votables") return {ok:true,groups:Object.keys(groups).sort()};
  if(cmd==="votable_detail"){
    const g=mockCall(["snapshot"]).groups[a];
    return {ok:true,name:a,...g,status:a+": "+groups[a].effective.client+":  en=1 v="+groups[a].effective.value+"\n"+a+": effective="+g.effective.client+" type=Min v="+g.effective.value};
  }
  switch(cmd){
    case "set_force": groups[a].force_val=Number(b);groups[a].force_active=1;break;
    case "release_force": for(const n of (a==="all"?Object.keys(groups):[a])) groups[n].force_active=0;break;
    case "set_preset":mock.selected_preset=a;break;
    case "set_bypass":mock.settings[keys[3]]=a;break;
    case "set_chg_limit":mock.settings[keys[0]]=a==="off"?"0":"1";if(a!=="off")mock.settings[keys[1]]=a;mock.control.chg_up_limit=[mock.settings[keys[0]],mock.settings[keys[1]],1,mock.settings[keys[1]],10].join(",");break;
    case "set_cool_down":mock.control.cool_down=a;break;
    case "set_mmi_chg":mock.control.mmi_charging_enable=a;break;
    case "set_slow_chg":mock.control.slow_chg_en=[b,c,a,0].join(",");break;
    default:throw new Error("未知命令");
  }
  return {ok:true,message:"Mock 已更新"};
}
async function call(...args){return preview?mockCall(args):compat(args);}
