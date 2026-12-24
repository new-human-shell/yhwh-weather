// Run locally with CHROME_PATH and playwright-core. Every request is served
// from the selected app's packaged assets. No external credentials or traffic.
'use strict';
const {chromium}=require('playwright-core');
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const names={'yhwh-mobile':'YHWH Mobile','yhwh-health':'YHWH Health','yhwh-weather':'YHWH Weather',
  'yhwh-cloud':'YHWH Cloud','the-we-board':'We Board',optimal:'Optimal',ancestral:'Ancestral'};
const paths=['assets','app/src/main/assets','src/main/assets/agent','app/src/main/assets/agent',
   'android/src/main/assets/agent','modules/yhwh-agent/android/src/main/assets/agent'];
async function run(browser,asset){
 const root=path.resolve(asset);
 const app=names[root.split(path.sep).find(v=>names[v])]||names[path.basename(path.resolve(__dirname,'..'))]||'Fixture';
 const own=fs.existsSync(path.join(root,'native-agent.js'));
 const open=fs.existsSync(path.join(root,'loom-agent.js'))?'#loom-agent':'#agent-connect';
 const p=await browser.newPage({viewport:{width:334,height:765},isMobile:true,hasTouch:true});
 const errors=[];
 p.on('pageerror',e=>errors.push(e.message));
 p.setDefaultTimeout(6000);
 await p.route('**/*',route=>{
  const url=new URL(route.request().url()),file=path.resolve(root,'.'+url.pathname);
  if(url.host!=='local.test'||!file.startsWith(root+path.sep)||!fs.existsSync(file))return route.abort();
  return route.fulfill({path:file});
 });
 await p.addInitScript(({own,app})=>{
  window.calls=[];
  window.Plan={command(type,raw){
   calls.push({type,...JSON.parse(raw)});
   const detail={type,selected:0,accounts:[{connected:true,signedIn:true}],textModels:[{slug:'fixture'}]};
   if(type==='extend'&&JSON.parse(raw).instructions.includes('Build a JSON counter')){
    const {a,b,title}=JSON.parse(JSON.parse(raw).input);
    const tool={title,place:'home',blocks:[{type:'program',key:'count',init:{n:0},view:[{type:'text',text:'$n'},{type:'button',label:'Add',set:{n:['+','$n',a+b]}}]}]};
    if(!window.valid)tool.options={danger:true};
    detail.result=JSON.stringify(tool);
   }
   setTimeout(()=>dispatchEvent(new CustomEvent('plan-result',{detail})),10);
  }};
  if(own)window.SettingsHost={name:()=>app,read:()=>localStorage.style||'{}',apply:x=>{localStorage.style=x;return true},
   metrics:()=>'{}',toolsOnly:()=>false,connected(){},close(){},action(){},navigate(){}};
 },{own,app});
 const workshop=async()=>{
  await p.waitForSelector(open,{state:'attached'});
  if(!await p.isVisible('#ws-dialog'))await p.click(open);
  await p.waitForSelector('#ws-examples button');
 };
 const leave=async()=>{if(await p.isVisible('#ws-dialog'))await p.click('#ws-done')};
 const card=p.locator('[data-workshop="home"] .program-view').first();
 const click=async label=>card.getByRole('button',{name:label,exact:true}).click();
 const example=async label=>p.locator('#ws-examples button').filter({hasText:label}).first().click();
 const load=async()=>{await p.reload();await p.waitForSelector(open,{state:'attached'});await leave()};
 try{
  await p.goto('https://local.test/index.html');
  await workshop();
  await p.waitForSelector('#ws-model:enabled');
  if(!await p.isVisible('#ws-feature'))await p.click('#ws-account-name');
  await p.fill('#ws-ask','private draft');
  const bundles=()=>p.evaluate(()=>Object.keys(localStorage).filter(k=>k.startsWith('workshop.v1.')).map(k=>localStorage[k]));
  const initialBundle=await bundles();
  await p.click('#ws-feature');
  await p.waitForFunction(()=>document.querySelector('#ws-message').textContent.includes('did not match'));
  assert.deepEqual(await bundles(),initialBundle);
  await p.evaluate(()=>window.valid=true);
  await p.click('#ws-feature');
  await p.waitForSelector('#ws-feature-result[data-result="passed"]');
  const tests=await p.evaluate(()=>window.calls.filter(c=>c.type==='extend'));
  assert.equal(tests.length,2);
  assert(!JSON.stringify(tests).includes('private draft'));
  const req=JSON.parse(tests[1].input);
  assert.deepEqual(Object.keys(req).sort(),['a','b','title']);
  assert.equal(await p.inputValue('#ws-ask'),'private draft');
  await load();
  assert.equal(await card.locator('div').first().innerText(),String(req.a+req.b));
  await click('Add');
  await load();
  assert.equal(await card.locator('div').first().innerText(),String(2*(req.a+req.b)));
  await workshop();await p.click('#ws-undo');await leave();
  assert.equal(await card.count(),0);
  console.log('PASS',app,'test a feature, reject altered response, no draft leaked, install, save, reload, click and undo');
  await p.evaluate(()=>{localStorage.clear()});await load();
  await workshop();await example('Trail planner');
  assert.equal(await p.isVisible('#ws-install'),true,await p.textContent('#ws-message'));
  await p.click('#ws-install');
  await click('Run one week');assert.match(await card.innerText(),/Day 7 · 40 \/ 105 km/);
  assert.equal(await card.getByRole('img').getAttribute('aria-label'),'6, 15, 15, 27, 35, 40, 40');
  await load();await click('Resume for one week');assert.match(await card.innerText(),/Day 14 · 80/);
  await click('Resume for one week');assert.match(await card.innerText(),/Day 18 · 105[\s\S]*Route complete/);
  assert.equal(await card.getByRole('button',{name:'Resume for one week'}).count(),0);
  if(process.env.LONG_ROUTE==='1'){
   await click('Start over');await card.getByRole('spinbutton').fill('1400');
   await click('Run one week');
   for(let week=1;week<35;week++)await click('Resume for one week');
   assert.match(await card.innerText(),/Day 244 · 1400 \/ 1400 km/);
   console.log('PASS longest supported route, 35 batches');
  }
  await click('Start over');await card.getByRole('spinbutton').fill('8');
  await click('Run one week');assert.match(await card.innerText(),/Day 2 · 8 \/ 8 km/);
  const key=await p.evaluate(()=>Object.keys(localStorage).find(k=>k.startsWith('workshop.v1.')&&!k.endsWith('.versions')&&!k.endsWith('.undo')));
  assert.ok(key);
  // A pre-upgrade undo point remains reachable without a versions record.
  await p.evaluate(k=>localStorage.removeItem(k+'.versions'),key);
  await p.reload();await workshop();
  const versions=p.locator('#ws-versions');
  assert.equal(await versions.locator('.ws-entry').count(),1);
  await example('Scorekeeper');await p.click('#ws-install');
  await workshop();await p.locator('#ws-items input').first().uncheck();
  await p.reload();await workshop();
  assert.equal(await versions.locator('.ws-entry').count(),3);
  await versions.locator('summary').click();
  const restore=()=>versions.locator('.ws-entry button').nth(1).click();
  await restore();await p.click('#ws-keep');
  assert.equal(await p.locator('#ws-items input').count(),2);
  await restore();await p.click('#ws-replace');
  assert.equal(await p.locator('#ws-items input').count(),1);
  await leave();assert.match(await card.innerText(),/Day 2 · 8 \/ 8 km/);
  await workshop();await p.click('#ws-undo');
  assert.equal(await p.locator('#ws-items input').count(),2);
  assert.equal(await p.locator('#ws-items input').first().isChecked(),false);
  if(!await versions.evaluate(v=>v.open))await versions.locator('summary').click();
  await versions.getByRole('button',{name:'Clear history',exact:true}).click();
  await versions.getByRole('button',{name:'Clear',exact:true}).click();
  assert.equal(await versions.isVisible(),false);
  assert.equal(await p.locator('#ws-undo').isDisabled(),true);
  assert.equal(await p.locator('#ws-items input').count(),2);
  // Invalid definitions may never run. A failed loop must leave state untouched.
  await p.click('#ws-source summary');
  const sample={type:'program',key:'trial',init:{value:0},view:[{type:'text',text:'$value'}]};
  const input=async b=>{await p.fill('#ws-json',JSON.stringify({title:'Guard',place:'home',blocks:[b]}));await p.click('#ws-check')};
  const heading=expr=>[{type:'text',text:expr}];
  for(const b of [
    {...sample,functions:{one:{params:[],body:['call','two']},two:{params:[],body:['call','one']}}},
    {...sample,functions:{one:{params:['a','a'],body:'$a'}}},
    {...sample,view:heading(['call','missing'])},
    {...sample,view:heading(['fetch','https://invalid.test'])},
    {...sample,view:heading(['eval','1+1'])},
    {...sample,view:heading(['let','x',1,'$unknown'])}
  ]){await input(b);assert.equal(await p.isVisible('#ws-install'),false)}
  await input({...sample,view:[{type:'button',label:'Try loop',repeat:512,steps:[{value:1},{value:['reduce',['range',400],0,['+','$acc','$item']]}]}]});
  await p.click('#ws-install');
  const guard=p.locator('.program-view').last();
  const before=await p.evaluate(k=>localStorage[k],key);
  await guard.getByRole('button',{name:'Try loop'}).click();
  assert.match(await p.innerText('.ws-card [role=alert]'),/too many steps|less output/);
  assert.equal(await p.evaluate(k=>localStorage[k],key),before);
  assert.equal(await p.evaluate(()=>calls.filter(c=>!['status','textModels'].includes(c.type)).length),0);
  await workshop();await p.fill('#ws-ask','Add a chart of running totals');
  await p.click('#ws-send');
  const request=await p.evaluate(()=>calls.find(c=>c.type==='extend'));
  assert.ok(request.instructions.length<32000);
  assert.match(request.instructions,/non-recursive formulas/);
  assert.ok(!request.input.includes('Try loop'));
  assert.deepEqual(errors,[]);
  console.log('PASS',app,'functions, let, reduce, scan, pause, restart, resume, early exit, legacy undo, history restore/undo/clear, invalid definitions, atomic budget failure');
 }catch(e){
  console.error('FAIL',app,errors,await p.locator('body').innerText().then(t=>t.slice(-590)));
  throw e;
 }finally{await p.close()}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH});
 const roots=process.argv.slice(2);
 if(!roots.length)for(const dir of paths){
  const full=path.join(__dirname,'..',dir);
  if(fs.existsSync(path.join(full,'workshop.js')))roots.push(full);
 }
 assert.ok(roots.length);
 try{for(let i=0;i<roots.length;i+=3)await Promise.all(roots.slice(i,i+3).map(a=>run(browser,a)))}
 finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
