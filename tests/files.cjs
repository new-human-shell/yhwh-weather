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
 p.on('pageerror',e=>errors.push(e.stack||e.message));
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
   if(type==='extend')detail.result=JSON.stringify(window.proposal);
   setTimeout(()=>dispatchEvent(new CustomEvent('plan-result',{detail})),10);
  }};

  // The native fixture records only deliberate requests. Emit genuine event shapes by hand.
  window.lastExport=null;
  window.Snippets={exportFile:value=>window.lastExport=value};
  window.folderCalls=[];
  window.FolderStream={
    pick:(id,glob)=>folderCalls.push({op:'pick',id,glob}),
    cancel:id=>folderCalls.push({op:'cancel',id}),
    open:(id,key)=>folderCalls.push({op:'open',id,key})
  };
  if(own)window.SettingsHost={name:()=>app,read:()=>localStorage.style||'{}',apply:x=>{localStorage.style=x;return true},
   metrics:()=>'{}',toolsOnly:()=>false,connected(){},close(){},action(){},navigate(){}};
 },{own,app});
 const workshop=async()=>{
  await p.waitForSelector(open,{state:'attached'});
  if(!await p.isVisible('#ws-dialog'))await p.click(open);
  await p.waitForSelector('#ws-examples button');
 };
 const leave=async()=>{if(await p.isVisible('#ws-dialog'))await p.click('#ws-done')};
 const load=async()=>{await p.reload();await p.waitForSelector(open,{state:'attached'});await leave()};
 const q=s=>p.locator(s);
 const rootFiles=q('[data-workshop="home"] .ws-files');
 const el=(n,role)=>rootFiles.nth(n).locator('[data-files="'+role+'"]');
 const rows=n=>rootFiles.nth(n).locator('.ws-file-row');
 const events=(id,type,extra={})=>p.evaluate(detail=>dispatchEvent(new CustomEvent('folder-result',{detail})),{id,type,...extra});
 const ops=(op)=>p.evaluate(op=>folderCalls.filter(call=>!op||call.op===op),op);
 const pick=async(n,expected)=>{
   const before=(await ops('pick')).length;
   await el(n,'choose').click();
   const calls=await ops('pick');assert.equal(calls.length,before+1);
   const {id,glob}=calls.at(-1);
   assert.ok(id&&typeof id==='string');assert.equal(glob,expected);
   return id;
 };
 const activeFiles=async(n,count)=>{
   await p.waitForFunction(({n,count})=>document.querySelectorAll('[data-workshop="home"] .ws-files')[n]
     ?.querySelectorAll('.ws-file-row').length===count,{n,count});
 };
 const baseBlock={type:'files',label:'Video shelf',glob:'*.mp4',title:'{name}',subtitle:'{path} · {size}',action:'Play',wide:true};
 const audio={...baseBlock,label:'Recordings',glob:'*.wav',action:'Open'};
 const tool={title:'Folder browser',place:'home',blocks:[baseBlock,audio]};
 const send=async (definition,prompt)=>{
   await p.evaluate(tool=>window.proposal=tool,definition);
   await p.fill('#ws-ask',prompt);await p.click('#ws-send');
   await p.waitForFunction(()=>!document.querySelector('#ws-install').closest('#ws-proposal').hidden||
     document.querySelector('#ws-message').textContent.length>0);
   assert.equal(await p.isVisible('#ws-install'),true,await p.textContent('#ws-message'));
   const data=await p.evaluate(()=>calls.filter(c=>c.type==='extend').at(-1));
   assert(data.instructions.length<32000,'prompt length '+data.instructions.length);
   assert.match(data.instructions,/files/i);assert.match(data.instructions,/glob/i);
   assert.equal(JSON.parse(data.input).request,prompt);
   return data;
 };
 const noLeak=async extra=>{
   const s=await p.evaluate(()=>JSON.stringify({saved:{...localStorage},messages:calls,exported:window.lastExport}));
   assert.doesNotMatch(s+JSON.stringify(extra||{}),/SECRET_|private-album|private-token|content:\/\/fixture|Yin-Wang/);
 };
 // "start" means the user granted access. The fake native picker supplies only matching
 // files from a nested test tree. Android traversal and permissions require separate tests.
 const file=(i,ext='mp4')=>({
   key:'private-token-'+i,name:'SECRET_'+i+'.'+ext,
   path:'private-album/year-'+(2001+(i%20))+'/camera-'+i%4+'/SECRET_'+i+'.'+ext,
   size:i+123456,mime:ext==='wav'?'audio/wav':'video/mp4'
 });
 const movieCount=1007;
 const movies=Array.from({length:movieCount},(_,i)=>file(i));
 movies[3].name='SECRET_<img src=x onerror=window.bad=1> Yín 王.mp4';
 movies[4].size=-1;
 try{
  await p.goto('https://local.test/index.html');
  await workshop();
  await p.waitForSelector('#ws-model:enabled');
  await send(tool,'Create two folder lists. Video shelf recursively lists *.mp4 and Recordings lists *.wav. Let me play a chosen item.');
  assert.equal((await ops()).length,0,'preview read files');
  assert.equal(await p.locator('#ws-preview [data-files="choose"]:enabled').count(),0);
  await p.click('#ws-install');await rootFiles.first().waitFor();
  assert.equal(await rootFiles.count(),2);assert.equal((await ops()).length,0,'install read files');
  assert.equal(await rows(0).count(),0);
  const rejected=await pick(0,'*.mp4');
  await events(rejected,'cancelled');
  await activeFiles(0,0);
  const id=await pick(0,'*.mp4');
  assert.notEqual(id,rejected);
  await events(id,'start');
  await events(rejected,'batch',{files:[file(99999)]});
  await events(id,'batch',{files:movies.slice(0,12)});
  await activeFiles(0,12);
  assert.equal(await rows(1).count(),0,'results crossed lists');
  assert.match(await rows(0).first().innerText(),/SECRET_0\.mp4/);
  assert.match(await rows(0).first().innerText(),/private-album\/year-2001\/camera-0/);
  assert.match(await rows(0).first().innerText(),/123456/);
  assert.equal(await rows(0).nth(3).locator('img').count(),0,'filename rendered as markup');
  assert.match(await rows(0).nth(3).innerText(),/Yín 王/);
  assert.equal(await p.evaluate(()=>window.bad),undefined);
  assert.equal((await ops('open')).length,0,'file opened without a tap');
  await el(0,'open').first().click();
  assert.deepEqual((await ops('open')).at(-1),{op:'open',id,key:movies[0].key});
  // Allow rows to arrive gradually while the user is looking at the first page.
  for(let i=12;i<movieCount;i+=40)await events(id,'batch',{files:movies.slice(i,i+40)});
  await events(id,'done',{skipped:2});await activeFiles(0,50);
  await p.waitForFunction(()=>document.querySelector('[data-workshop="home"] [data-files="status"]').textContent.startsWith('Done'));
  assert.equal(await rows(1).count(),0);
  assert.match((await el(0,'status').innerText()).replaceAll(',',''),/1007/);
  assert.match(await el(0,'status').innerText(),/2 skipped/);
  assert((await rows(0).last().innerText()).includes('SECRET_49.mp4'));
  assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'horizontal page overflow');
  for(let i=0;i<20;i++)await el(0,'next').click();
  await activeFiles(0,7);
  assert.match(await rows(0).last().innerText(),/SECRET_1006\.mp4/);
  await el(0,'open').last().click();
  assert.deepEqual((await ops('open')).at(-1),{op:'open',id,key:movies[1006].key});
  await events(id,'error',{opening:true,message:'No viewer installed'});
  assert.match(await el(0,'message').innerText(),/No viewer/);
  assert.equal(await rows(0).count(),7);
  await el(0,'previous').click();await activeFiles(0,50);
  assert.match(await rows(0).first().innerText(),/SECRET_950\.mp4/);
  await noLeak();
  const second=await pick(1,'*.wav');assert.notEqual(second,id);
  await events(second,'start');
  await events(second,'batch',{files:[file(1,'wav'),file(2,'wav')]});
  await activeFiles(1,2);await activeFiles(0,50);
  await el(1,'cancel').click();
  assert((await ops('cancel')).some(c=>c.id===second),'missing native cancel');
  await events(second,'cancelled');
  await events(second,'batch',{files:[file(3,'wav')]});
  await activeFiles(1,0);await activeFiles(0,50);
  const third=await pick(1,'*.wav');assert.notEqual(second,third);
  await events(third,'start');
  await events(second,'done');
  await events(third,'batch',{files:[file(4,'wav')]});await events(third,'done');
  await activeFiles(1,1);
  await el(1,'open').first().click();
  assert.deepEqual((await ops('open')).at(-1),{op:'open',id:third,key:file(4,'wav').key});
  const fresh=await pick(0,'*.mp4');assert.notEqual(id,fresh);
  await events(fresh,'start');
  await events(id,'batch',{files:[file(4000)]});
  await events(fresh,'batch',{files:[file(5000)]});await events(fresh,'done');
  await activeFiles(0,1);
  assert.match(await rows(0).first().innerText(),/SECRET_5000\.mp4/);
  assert.match(await rows(1).first().innerText(),/SECRET_4\.wav/);
  await el(0,'open').first().click();
  assert.deepEqual((await ops('open')).at(-1),{op:'open',id:fresh,key:file(5000).key});
  await noLeak();
  await workshop();await p.click('#ws-export');
  const exported=await p.evaluate(()=>window.lastExport);
  const cfg=JSON.parse(exported);
  assert.equal(cfg.items.length,1);assert.equal(cfg.items[0].tool.blocks.length,2);
  assert.equal(cfg.items[0].tool.blocks[0].glob,'*.mp4');
  assert.equal(cfg.items[0].tool.blocks[1].action,'Open');
  assert.deepEqual(cfg.items[0].states,{});
  await noLeak(cfg);
  await p.locator('#ws-items button').filter({hasText:'Edit'}).first().click();
  const revision={...tool,blocks:[{...baseBlock,label:'Home movies',action:'Open'},audio]};
  const revise=await send(revision,'Change the first label to Home movies and the action to Open.');
  assert.equal(JSON.parse(revise.input).revise.blocks[0].label,'Video shelf');
  await noLeak(revise);await p.click('#ws-install');
  await p.waitForFunction(ids=>ids.every(id=>folderCalls.some(op=>op.id===id&&op.op==='cancel')),[fresh,third]);
  await load();
  assert.equal(await rootFiles.count(),2);assert.equal((await ops()).length,0);
  assert.match(await rootFiles.first().innerText(),/Home movies/);
  assert.equal(await rows(0).count(),0);assert.equal(await rows(1).count(),0);
  await noLeak();
  await workshop();
  await p.evaluate(json=>dispatchEvent(new CustomEvent('snippet-file',{detail:{json}})),exported);
  await p.click('#ws-replace');await leave();
  assert.equal(await rootFiles.count(),2);assert.match(await rootFiles.first().innerText(),/Video shelf/);
  assert.equal(await rows(0).count(),0);assert.equal((await ops()).length,0,'import reopened private folder');
  await workshop();await p.click('#ws-undo');await leave();
  assert.match(await rootFiles.first().innerText(),/Home movies/);
  const last=await pick(0,'*.mp4');await events(last,'start');
  await events(last,'error',{message:'Folder unavailable'});
  assert.match(await el(0,'status').innerText(),/folder unavailable/i);
  assert.equal((await ops('open')).length,0);
  await noLeak();
  await workshop();await p.click('#ws-source summary');
  for(const bad of [{glob:'/etc/*'},{glob:'../shared'},{action:'Send'},{title:'{secret}'},{auto:true},{uri:'content://fixture'}]){
   await p.fill('#ws-json',JSON.stringify({...tool,blocks:[{...baseBlock,...bad}]}));await p.click('#ws-check');
   assert.equal(await p.isVisible('#ws-install'),false,JSON.stringify(bad));
  }
  assert.deepEqual(errors,[]);
  console.log('PASS',app,'simulated reply, inert preview, 1007 nested results, Unicode and HTML filename, 21 pages, handoff, cancel, stale batch, reselection, two isolated blocks, edit, export, reload, import, undo, no path leakage');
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
