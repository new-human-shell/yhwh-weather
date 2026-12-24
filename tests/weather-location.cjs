// CHROME_PATH=/path/to/chrome node tests/weather-location.cjs
// Tests the packaged Weather editor and simulated assistant replies offline.
// No real account, location request, geocoder or forecast service is used.
'use strict';
const {chromium}=require('playwright-core');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path');
const root=path.resolve(__dirname,'../src/main/assets/agent');
const staticRoot=process.argv[2]?path.resolve(process.argv[2]):root;
const request="Use my phone's approximate position for local weather. Make the guess reliable. We shouldn't have to enter a zip code or city unless the guess gets it wrong.";
const profile=mode=>({title:'Local weather',place:'home',options:{locationMode:mode},blocks:[]});
const button={title:'Location shortcut',place:'home',blocks:[
  {type:'button',label:'Find nearby weather',action:'locate',args:{}}
]};
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH});
 try{
  const page=await browser.newPage({viewport:{width:340,height:740},isMobile:true,hasTouch:true});
  const errors=[];
  page.on('pageerror',e=>errors.push(e.message));page.setDefaultTimeout(5000);
  await page.route('**/*',route=>{
   const u=new URL(route.request().url()),name=u.pathname.slice(1);
   if(u.origin!=='https://weather.test'||!['index.html','workshop.css','base.css','start.js','native-agent.js','workshop.js'].includes(name)){
    errors.push('Unexpected request to '+u.origin);return route.abort();
   }
   const dir=name.endsWith('.js')?root:staticRoot;
   const file=path.join(dir,name);assert.ok(fs.existsSync(file),file);
   return route.fulfill({path:file});
  });
  await page.addInitScript(()=>{
   window.requests=[];window.actions=[];window.locationReads=0;
   Object.defineProperty(navigator,'geolocation',{get(){window.locationReads++;throw Error('Unexpected geolocation access')}});
   window.SettingsHost={
    name:()=>'YHWH Weather',read:()=>JSON.stringify({ready:0,hourCount:8,dayCount:7,tempC:73129}),
    apply:json=>{localStorage.profile=json;return true},
    action:(...args)=>window.actions.push(args),close:()=>window.closed=true
   };
   window.Plan={command(type,raw){
    if(!['status','extend'].includes(type))throw Error('Unexpected account call');
    const detail={type,selected:0,accounts:[{connected:true,signedIn:true}],textModels:[{slug:'fixture'}]};
    if(type==='extend'){
     window.requests.push(JSON.parse(raw));
     detail.result=JSON.stringify(window.nextReply);
    }
    setTimeout(()=>dispatchEvent(new CustomEvent('plan-result',{detail})),10);
   }};
  });
  const q=s=>page.locator(s);
  const open=async()=>{
   if(!await q('#ws-dialog').isVisible())await q('#agent-connect').click();
   await q('#ws-model:enabled').waitFor({state:'attached'});
  };
  const ask=async(text,reply,direct=true)=>{
   await open();
   await page.evaluate(reply=>window.nextReply=reply,reply);
   await q('#ws-ask').fill(text);
   await q(direct?'#ws-apply-chat':'#ws-send').click();
   await q('#ws-ask:enabled').waitFor({state:'attached'});
   const payload=await page.evaluate(()=>window.requests.at(-1));
   assert.deepEqual(JSON.parse(payload.input),{request:text,revise:null});
   assert(!JSON.stringify(payload).includes('73129'),'A forecast metric left the device');
   return payload.instructions;
  };
  const mode=()=>page.evaluate(()=>JSON.parse(localStorage.profile).locationMode);
  const actions=()=>page.evaluate(()=>window.actions);
  const home=async()=>{if(await q('#ws-dialog').isVisible())await q('#ws-done').click()};
  const saved=()=>page.evaluate(()=>Object.fromEntries(Object.keys(localStorage).filter(k=>k.startsWith('workshop.v1.')).map(k=>[k,localStorage[k]])));
  await page.goto('https://weather.test/index.html');
  const instructions=await ask(request,profile('auto'));
  assert.match(instructions,/"locationMode":\["auto","manual"\]/);
  assert.match(instructions,/city or ZIP.+options\.locationMode to "auto"/i);
  assert.match(instructions,/approximate location with permission/i);
  assert.match(instructions,/rounded coordinates to Open-Meteo/i);
  assert.match(instructions,/"locate":\{"label":.*"args":\{\}/);
  assert.doesNotMatch(instructions,/no background notifications or location changes/i);
  assert.equal(await mode(),'auto');
  assert.equal(await q('#ws-dialog').isVisible(),false);
  assert.match(await q('#effective').innerText(),/Automatic location requested.+Open Forecast.+choose a city/i);
  assert.doesNotMatch(await q('#effective').innerText(),/location found|permission granted/i);
  assert.deepEqual(await actions(),[['locationMode']]);
  assert.equal(await page.evaluate(()=>window.locationReads),0);
  await page.reload();await open();
  assert.equal(await mode(),'auto');
  const baseline=await saved();
  for(const reply of [profile('gps'),profile('ip'),profile(true),profile({latitude:1}),
    {...button,blocks:[{...button.blocks[0],args:{longitude:0}}]},
    {...profile('auto'),options:{locationMode:'auto',permission:true}}]){
   await ask('Change the location settings',reply);
   assert.match(await q('#ws-message').innerText(),/No changes made/i);
   assert.deepEqual(await saved(),baseline);
   assert.equal(await mode(),'auto');
  }
  await ask('Use a city or ZIP instead.',profile('manual'));
  assert.equal(await mode(),'manual');
  assert.deepEqual(await actions(),[['locationMode']]);
  await page.evaluate(()=>window.actions=[]);
  assert.match(await q('#effective').innerText(),/city or ZIP/i);
  await open();await q('#ws-undo').click();assert.equal(await mode(),'auto');
  await ask(request,profile('auto'),false);
  assert.match(await q('#ws-preview').innerText(),/permission.*rounded coordinates to Open-Meteo/s);
  await q('#ws-discard').click();
  await ask('Add a button to use my approximate location.',button);
  assert.equal(await q('#ws-install').isVisible(),true);
  assert.equal(await q('#ws-preview .ws-card button').isDisabled(),true);
  assert.deepEqual(await actions(),[]);
  await q('#ws-install').click();
  assert.deepEqual(await actions(),[]);
  const press=()=>q('[data-workshop="home"]').getByRole('button',{name:'Find nearby weather'}).click();
  await press();assert.deepEqual(await actions(),[['locate']]);
  assert.equal(await page.evaluate(()=>window.locationReads),0);
  await page.reload();await home();assert.equal(await mode(),'auto');
  assert.deepEqual(await actions(),[]);
  await press();assert.deepEqual(await actions(),[['locate']]);
  assert.equal(await page.evaluate(()=>window.locationReads),0);
  assert.deepEqual(errors,[]);
  console.log('PASS Weather simulated chat, auto/manual modes, invalid settings, private metrics, restart, Undo and explicit locate action.');
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
