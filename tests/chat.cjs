// CHROME_PATH=/path/to/chrome node tests/chat.cjs [path/to/packaged/assets ...]
// A synthetic model exercises each app's real chat and installed tool runtime.
// No WebView bridge, account, filesystem picker, microphone or internet access.
'use strict';
const {chromium}=require('playwright-core');
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const {randomUUID}=require('node:crypto');
// These test-only scenarios are never bundled in an APK. Random names and keys
// make every response distinguishable from any prepackaged definitions.
const scenarios={
  optimal:['Optimal','Focus budget','focus sessions','minutes',['*','$amount',23],n=>n*23,'allow 23 minutes for each focus session'],
  ancestral:['Ancestral','Pedigree capacity','generations','ancestor slots',['reduce',['range','$amount'],1,['*','$acc',2]],n=>2**n,'double one slot for every generation'],
  'yhwh-cloud':['YHWH Cloud','Part allocator','megabytes','parts',['ceil',['/','$amount',3]],n=>Math.ceil(n/3),'round up to whole 3 MB parts'],
  'yhwh-health':['YHWH Health','Lap mileage','laps','meters',['*',['+',2,'$amount'],25],n=>(n+2)*25,'include two warmup laps in the distance for a 25 meter pool'],
  'yhwh-weather':['YHWH Weather','Wind conversion','knots','km/h',['round',['*','$amount',1.852]],n=>Math.round(n*1.852),'convert knots to km/h and round to the nearest integer'],
  'yhwh-mobile':['YHWH Mobile','Reconnect window','retries','seconds',['sum',['range',['+',1,'$amount']]],n=>n*(n+1)/2,'sum increasing delays of 1 second, 2 seconds and so forth for the given retries'],
  'the-we-board':['We Board','Row capacity','key rows','shortcuts',['min',30,['*','$amount',8]],n=>Math.min(30,8*n),'fit eight shortcuts per row but cap the total at thirty'],
  nostalgia:['Nostalgia','Album duration','photos','seconds',['max',0,['-',['*',5,'$amount'],1]],n=>Math.max(0,5*n-1),'give each photo five seconds then trim one second from the total without going below zero']
};
const paths=['','assets','app/src/main/assets','src/main/assets/agent','app/src/main/assets/agent',
  'android/src/main/assets/agent','modules/yhwh-agent/android/src/main/assets/agent'];
const banned=/Video shelf|Trail planner|Test a feature/i;
const denySamples=async p=>{
 const text=await p.evaluate(()=>[document.body.innerText,document.querySelector('#ws-dialog')?.textContent,
   ...Array.from(document.querySelectorAll('input,textarea,button'),el=>[el.placeholder,el.title,el.getAttribute('aria-label')].join(' '))].join('\n'));
 assert.doesNotMatch(text,banned);
 assert.equal(await p.locator('#ws-feature').count(),0,'sample controls in the packaged interface');
};
function resolveAssets(dir){
 const root=paths.map(s=>path.resolve(dir,s)).find(p=>['workshop.js','index.html'].every(f=>fs.existsSync(path.join(p,f))));
 assert.ok(root,'Missing packaged assets in '+dir);
 return root;
}
async function test(browser,dir){
 const root=resolveAssets(dir);
 const id=root.split(path.sep).reverse().find(x=>Object.hasOwn(scenarios,x)) || path.basename(path.resolve(__dirname,'..'));
 assert.ok(scenarios[id],'Unknown app '+dir);
 const [app,name,units,output,expr,compute,rule]=scenarios[id];
 const salt=randomUUID().slice(0,8);
 const title=name+' '+salt,privateLabel='private_'+randomUUID();
 const request='Give me a home tool named '+title+' for '+units+'. Let me '+rule+
  '. I want a numeric field, a +1 button and a private note field. Show '+output+'.';
 const revision='Keep my entries. Add a “Double” button and display a second line showing half the result.';
 const tool={title,place:'home',blocks:[{type:'program',key:'tool'+salt,init:{amount:1,note:''},view:[
   {type:'number',key:'amount',label:units},
   {type:'text',text:['cat',expr,' '+output]},
   {type:'button',label:'+1',set:{amount:['+','$amount',1]}},
   {type:'input',key:'note',label:'Private note'}
 ]}]};
 const newer=structuredClone(tool);
 newer.blocks[0].view.push({type:'button',label:'Double',set:{amount:['*','$amount',2]}},
   {type:'text',text:['cat','Half = ',['/',expr,2]]});
 const bad=structuredClone(newer);
 bad.blocks[0].view.push({type:'text',text:['unsupportedFunction','$amount']});
 const launcher=fs.existsSync(path.join(root,'loom-agent.js'))?'#loom-agent':'#agent-connect';
 const native=fs.existsSync(path.join(root,'native-agent.js'));
 const ctx=await browser.newContext({isMobile:true,hasTouch:true,viewport:{width:334,height:745},serviceWorkers:'block'});
 const errors=[],traffic=[],messages=[];
 await ctx.route('**/*',route=>{
  const u=new URL(route.request().url()),f=path.resolve(root,'.'+u.pathname);
  if(u.origin!=='https://local.test'||!f.startsWith(root+path.sep)){
   traffic.push(u.origin);return route.abort();
  }
  if(!fs.existsSync(f)||!fs.statSync(f).isFile())return route.abort();
  return route.fulfill({path:f});
 });
 await ctx.addInitScript(({native,app})=>{
  const account={selected:0,accounts:[{connected:true,signedIn:true}],textModels:[{slug:'local-model'}]};
  window.chatCalls=[];
  window.deliver=(result,extra={})=>dispatchEvent(new CustomEvent('plan-result',{detail:{...account,type:'extend',result,...extra}}));
  window.Plan={command(type,raw){
   window.chatCalls.push({type,...JSON.parse(raw)});
   // No assistant reply is synthesized until the test explicitly provides it.
   if(type!=='extend')setTimeout(()=>dispatchEvent(new CustomEvent('plan-result',{detail:{type,...account}})),0);
  }};
  if(native)window.SettingsHost={name:()=>app,read:()=>localStorage.style||'{}',
   apply:json=>{localStorage.style=json;return true},metrics:()=>'{}',toolsOnly:()=>false,connected(){},close(){},navigate(){},action(){}};
 },{native,app});
 let p;
 const q=s=>p.locator(s),card=()=>q('[data-workshop="home"] .ws-card');
 const button=label=>card().getByRole('button',{name:label,exact:true});
 const dialog=()=>q('#ws-dialog').isVisible();
 const launch=async()=>{
  // Close the previous page completely. Only persisted app storage survives.
  if(p)await p.close();
  p=await ctx.newPage();
  p.on('pageerror',e=>errors.push(e.message));p.setDefaultTimeout(6000);
  await p.goto('https://local.test/index.html');
  await q(launcher).waitFor({state:'attached'});
  if(await dialog())await q('#ws-done').click();
  await denySamples(p);
 };
 const open=async(edit=false)=>{
  if(edit)await button('Edit').click();
  else if(!await dialog())await q(launcher).click();
  await q('#ws-dialog').waitFor();
  await q('#ws-model:enabled').waitFor({state:'attached'});
  await q('#ws-apply-chat').waitFor();
  await denySamples(p);
 };
 const saved=()=>p.evaluate(()=>Object.fromEntries(Object.keys(localStorage)
    .filter(k=>k.startsWith('workshop.v1.')).sort().map(k=>[k,localStorage[k]])));
 const installed=async()=>{
  const bundles=Object.entries(await saved()).filter(([k])=>!k.endsWith('.undo')&&!k.endsWith('.versions'));
  assert.equal(bundles.length,1);
  const bundle=JSON.parse(bundles[0][1]);
  assert.equal(bundle.app,app);
  assert.equal(bundle.items.length,1);
  return bundle.items[0];
 };
 const send=async(text,revise=null,selector='#ws-apply-chat')=>{
  const before=await saved();
  const calls=()=>p.evaluate(()=>window.chatCalls.filter(v=>v.type==='extend'));
  const prior=(await calls()).length;
  await q('#ws-ask').fill(text);
  await q(selector).click();
  await p.waitForFunction(n=>window.chatCalls.filter(v=>v.type==='extend').length>n,prior);
  const requests=await calls(); assert.equal(requests.length,prior+1);
  const last=requests.at(-1);
  assert.equal(last.model,'local-model');
  assert.ok(last.instructions.length>0 && last.instructions.length<32000);
  assert.doesNotMatch(last.instructions,banned);
  assert.ok(!JSON.stringify(last).includes(privateLabel),'saved note sent with edit request');
  const body=JSON.parse(last.input);
  assert.equal(body.request,text);
  assert.deepEqual(body.revise,revise);
  assert.deepEqual(await saved(),before,'app changed without receiving a model reply');
  assert.ok(await q('#ws-apply-chat').isDisabled(),'second submission possible in flight');
  messages.push(last);
 };
 const deliver=async reply=>p.evaluate(reply=>window.deliver(reply),typeof reply==='string'?reply:JSON.stringify(reply));
 const invalid=async(reply,match)=>{
  const before=await saved();
  await deliver(reply);
  await q('#ws-ask:enabled').waitFor();
  assert.ok(await dialog());
  assert.match(await q('#ws-message').innerText(),match);
  assert.deepEqual(await saved(),before,'invalid response changed tools or history');
  await denySamples(p);
 };
 const accepted=async definition=>{
  await deliver(definition);
  await q('#ws-dialog').waitFor({state:'hidden'});
  await card().first().waitFor();
  assert.equal(await card().count(),1);
  const live=await installed();assert.ok(live.enabled);assert.deepEqual(live.tool,definition);
  // Native bridge duplicates must not apply a request twice.
  await deliver(definition);
  assert.deepEqual(await installed(),live);
  return live.id;
 };
 const verify=async(n,revised=false)=>{
  await card().first().waitFor();
  assert.equal(await card().count(),1);
  assert.equal(await card().locator('.ws-title strong').innerText(),title);
  assert.equal(await card().getByRole('spinbutton').inputValue(),String(n));
  assert.equal(await card().getByRole('textbox',{name:'Private note'}).inputValue(),privateLabel);
  assert.equal(await card().getByText(compute(n)+' '+output,{exact:true}).count(),1);
  assert.equal(await button('Double').count(),Number(revised));
  if(revised)assert.equal(await card().getByText('Half = '+compute(n)/2,{exact:true}).count(),1);
  await denySamples(p);
 };
 try{
  await launch();assert.equal(await card().count(),0);
  await open();
  const empty=await saved();
  // Canceled and late events cannot install tools. Preview and account changes
  // require deliberate installation, even when a valid proposal was returned.
  await send(request);
  await q('#ws-cancel').click();
  await q('#ws-ask:enabled').waitFor();
  await deliver(tool);
  assert.equal(await card().count(),0);
  assert.deepEqual(await saved(),empty);
  await send(request,null,'#ws-send');
  await deliver(tool);await q('#ws-install').waitFor();
  assert.equal(await card().count(),0);
  assert.deepEqual(await saved(),empty);
  await q('#ws-discard').click();
  await send(request);
  await p.evaluate(proposal=>window.deliver(JSON.stringify(proposal),{selected:1,
     accounts:[{connected:true,signedIn:true},{connected:true,signedIn:true}]}),tool);
  assert.equal(await card().count(),0);assert.deepEqual(await saved(),empty);
  await launch();await open();await send(request);
  await invalid('{"title":',/incomplete|invalid|no changes/i);
  assert.equal(await card().count(),0);
  await send(request);
  await invalid({explanation:'That request needs more detail.'},/needs more detail/);
  assert.equal(await card().count(),0);
  await send(request);
  const originalId=await accepted(tool);
  await card().getByRole('textbox',{name:'Private note'}).fill(privateLabel);
  await card().getByRole('spinbutton').fill('3');
  await button('+1').click();await verify(4);
  await launch();await verify(4);
  await open(true);
  await send(revision,tool);
  await invalid(bad,/unknown formula|no changes|invalid|unsupported/i);
  await send(revision,tool);
  assert.equal(await accepted(newer),originalId);
  await verify(4,true);await button('Double').click();await verify(8,true);
  await launch();await verify(8,true);
  await open();await q('#ws-undo').click();
  assert.equal((await installed()).id,originalId);
  assert.deepEqual((await installed()).tool,tool);
  await q('#ws-done').click();
  await verify(4);await launch();await verify(4);
  await button('+1').click();await verify(5);
  assert.equal(messages.length,8);assert.deepEqual(errors,[]);assert.deepEqual(traffic,[]);
  console.log('PASS',app,'·',name,'· simulated direct chat, cancellation, preview, changed account, invalid replies, auto-install, persistence, revision, private saved values, undo, no new demos');
 }catch(e){
  console.error('FAIL',app,errors,await p.locator('body').innerText().then(s=>s.slice(-600)).catch(()=>''));throw e;
 }finally{await ctx.close()}
}
(async()=>{
 const roots=process.argv.slice(2);
 if(!roots.length)roots.push(path.resolve(__dirname,'..'));
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH});
 const failures=[];
 try{
  for(let i=0;i<roots.length;i+=3){
   const group=await Promise.allSettled(roots.slice(i,i+3).map(dir=>test(browser,dir)));
   failures.push(...group.filter(r=>r.status==='rejected').map(r=>r.reason));
  }
 }finally{await browser.close()}
 if(failures.length)throw new AggregateError(failures);
})().catch(e=>{console.error(e);process.exitCode=1});
