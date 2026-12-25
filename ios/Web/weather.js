'use strict';
const WeatherApp = (() => {
  const el = id => document.getElementById(id);
  const prefix = 'weather.v1.';
  function read(key, fallback) {
    try { return JSON.parse(localStorage.getItem(prefix + key)) ?? fallback; }
    catch { return fallback; }
  }
  function save(key, value) { localStorage.setItem(prefix + key, JSON.stringify(value)); }
  function node(parent, tag, text, cls) {
    const element = document.createElement(tag);
    if (text != null) element.textContent = text;
    if (cls) element.className = cls;
    parent.append(element);
    return element;
  }
  function button(parent, title, handler, cls) {
    const b = node(parent, 'button', title, cls);
    b.onclick = handler;
    return b;
  }
  const initial = read('cache', {});
  let place = initial.place, data = initial.data, updated = initial.updated || 0;
  let profile = read('options', {}), connected = false, note = '', busy = false;
  let revision = 0, lookup = 0, searchId = 0, lastLocate = 0;
  let surface = read('surface', []);
  const snow = new Set([71,73,75,77,85,86]);
  function condition(code, c) {
    const kind = snow.has(code) ? 'cold' : code >= 45 ? 'cloud' : c <= 0 ? 'cold' : c >= 30 ? 'fire' : [2,3].includes(code) ? 'cloud' : 'clear';
    const descriptions = {0:'Clear',1:'Mostly clear',2:'Partly cloudy',3:'Overcast',45:'Fog',48:'Fog',51:'Drizzle',53:'Drizzle',55:'Drizzle',56:'Freezing rain',57:'Freezing rain',66:'Freezing rain',67:'Freezing rain',61:'Rain',63:'Rain',65:'Heavy rain',80:'Showers',81:'Showers',82:'Showers',95:'Thunderstorms',96:'Thunderstorms',97:'Thunderstorms',99:'Thunderstorms'};
    return {kind, description:snow.has(code)?'Snow':descriptions[code] || 'Conditions unavailable'};
  }
  function drawMark(parent, cond) {
    const icon = document.createElementNS('http://www.w3.org/2000/svg','svg');
    icon.setAttribute('viewBox','0 0 100 100');
    icon.setAttribute('class','weather-mark '+cond.kind);
    icon.setAttribute('role','img');icon.setAttribute('aria-label',cond.description);
    const use = document.createElementNS(icon.namespaceURI,'use');
    use.setAttribute('href','#mark-'+cond.kind);icon.append(use);parent.append(icon);
  }
  const defaultRegion = (() => {
    try { return new Intl.Locale(new Intl.DateTimeFormat().resolvedOptions().locale).maximize().region; }
    catch { return ''; }
  })();
  const unitF = () => read('fahrenheit',null) ?? (profile.units === 'F' || ((!profile.units || profile.units === 'system') && defaultRegion === 'US'));
  const units = () => { save('fahrenheit', !unitF()); render(); };
  const temp = n => Number.isFinite(n) ? Math.round(unitF() ? n * 1.8 + 32 : n) + '°' : '—';
  const percent = n => Number.isFinite(n) ? n + '%' : '—';
  const auto = () => (read('locationMode',null) ?? profile.locationMode ?? 'auto') === 'auto';
  const hourIndices = () => data ? data.hourly.time.map((t,i) => t >= data.current.time ? i : -1).filter(i=>i!==-1).slice(0,24) : [];
  const fields = () => {
    const metrics = {ready:data?1:0,useF:Number(unitF()),hourCount:profile.hours||8,dayCount:profile.days||7};
    if (!data) return metrics;
    const {current:c,daily:d,hourly:h}=data;
    for (const [key,val] of Object.entries({temp:c.temperature_2m,feels:c.apparent_temperature,low:d.temperature_2m_min[0],high:d.temperature_2m_max[0]})) {
      if(Number.isFinite(val)){metrics[key+'C']=Math.round(val);metrics[key+'F']=Math.round(val*1.8+32);}
    }
    const rain=hourIndices().slice(0,8).map(i=>h.precipitation_probability[i]).filter(Number.isFinite);
    for (const [key,val] of Object.entries({humidity:c.relative_humidity_2m,windKph:c.wind_speed_10m,windMph:Number.isFinite(c.wind_speed_10m)?c.wind_speed_10m*.621371:null,rain:d.precipitation_probability_max[0],nextRain:rain.length?Math.max(...rain):null,weatherCode:c.weather_code,ageMinutes:Math.max(0,(Date.now()-updated)/60000)})) {
      if(Number.isFinite(val))metrics[key]=Math.round(val);
    }
    return metrics;
  };
  function time(value, opt) {
    // Open-Meteo supplies forecast-local wall time. Format without converting to the phone's zone.
    return new Intl.DateTimeFormat(undefined,{...opt,timeZone:'UTC',...(profile.clock && profile.clock !== 'system' && opt.hour ? {hour12:profile.clock==='12h'} : {})}).format(new Date((value.length===10?value+'T12:00':value)+'Z'));
  }
  function current(parent) {
    const box=node(parent,'section',null,'card'), sky=node(box,'div',null,'scene'), c=data.current;
    const cond=condition(c.weather_code,c.temperature_2m);
    sky.style.setProperty('--sky', {cold:'#1c3142',fire:'#531d29',clear:'#342637',cloud:'#213752'}[cond.kind]);
    node(sky,'div',temp(c.temperature_2m),'hero-temp');
    const line=node(sky,'div',null,'condition');
    drawMark(line,cond);node(line,'span',cond.description);
    const detail=node(box,'div',null,'details'), m=fields();
    if(profile.showNote!==false)node(detail,'div',{cloud:'Abe. I left the cloud on.',cold:'Abe. I put the world in the ©LD drawer.',fire:'Abe. I may have set it to broil.',clear:'Abe. I’m leaving the big light on.'}[cond.kind],'note');
    if(profile.showMetrics!==false){
      const wu=profile.windUnits && profile.windUnits!=='auto'?profile.windUnits:unitF()?'mph':'km/h';
      const wind=Number.isFinite(c.wind_speed_10m)?Math.round(c.wind_speed_10m*({'mph':.621371,'m/s':1/3.6,'km/h':1}[wu]))+' '+wu:'—';
      const opts={feels:['Feels like',temp(c.apparent_temperature)],humidity:['Humidity',percent(c.relative_humidity_2m)],wind:['Wind',wind],rain:['Rain',percent(m.rain)],nextRain:['Rain · 8h',percent(m.nextRain)],low:['Low',temp(data.daily.temperature_2m_min[0])],high:['High',temp(data.daily.temperature_2m_max[0])]};
      const group=node(detail,'div',null,'metrics');
      for(const key of profile.dashboard||['feels','wind','humidity']){
        const item=node(group,'div');node(item,'small',opts[key][0]);node(item,'span',opts[key][1]);
      }
    }
    node(detail,'small','As of '+time(c.time,{month:'short',day:'numeric',hour:'numeric',minute:'2-digit'})+' local time');
  }
  function hourly(parent){
    const h=data.hourly, indices=hourIndices().slice(0,profile.hours||8);
    if(!indices.length)return;
    const section=node(parent,'section');
    node(section,'h2',profile.hourTitle||(indices.length===8?'Next eight hours':indices.length===1?'Next hour':'Next '+indices.length+' hours'));
    const strip=node(section,'div',null,'strip');
    for(const i of indices){
      const cell=node(strip,'div',null,'hour'), cond=condition(h.weather_code[i],h.temperature_2m[i]);
      node(cell,'small',time(h.time[i],{hour:'numeric'}));
      drawMark(cell,cond);
      node(cell,'div',temp(h.temperature_2m[i]));node(cell,'small',percent(h.precipitation_probability[i]),'rain');
    }
  }
  function daily(parent){
    const d=data.daily, count=Math.min(profile.days||7,d.time.length);
    const section=node(parent,'section',null,'card week');node(section,'h2',profile.dayTitle||(count===7?'Seven days':count===1?'Today':count+' days'));
    const table=node(section,'table'), head=node(node(table,'thead'),'tr');
    for(const label of ['','','Rain','Low','High'])node(head,'th',label);
    const rows=node(table,'tbody');
    d.time.slice(0,count).forEach((day,i)=>{
      const row=node(rows,'tr'), cond=condition(d.weather_code[i],d.temperature_2m_max[i]);
      node(row,'td',day===data.current.time.slice(0,10)?'Today':time(day,{weekday:'short'}));
      drawMark(node(row,'td'),cond);
      node(row,'td',percent(d.precipitation_probability_max[i]),'rain');
      node(row,'td',temp(d.temperature_2m_min[i]),'low');node(row,'td',temp(d.temperature_2m_max[i]),'high');
    });
  }
  function render(){
    const root=el('forecast');root.replaceChildren();
    const p=profile, rootStyle=document.documentElement.style;
    for(const k of ['background','panel','edge','accent','ink','muted','cloud','frost']){if(p[k])rootStyle.setProperty('--'+k,p[k]);else rootStyle.removeProperty('--'+k);}
    rootStyle.setProperty('--radius',(p.radius??16)+'px');rootStyle.setProperty('--degree',(p.temperatureSize??66)+'px');
    rootStyle.setProperty('--heading',p.font||'Georgia, serif');root.style.fontFamily=p.font||'';root.style.fontSize=(p.textScale||100)+'%';
    const header=node(root,'header');node(header,'h1',p.title||'YHWH Weather');
    button(header,unitF()?'°F':'°C',units).setAttribute('aria-label',unitF()?'Fahrenheit. Switch to Celsius':'Celsius. Switch to Fahrenheit');
    const styling=(p.ui||[]).filter(s=>!s.when||s.when==='always'||s.when===(connected?'connected':'disconnected')).at(-1)||{};
    const agent=button(root,'',openTools,'agent');
    const label=node(agent,'span',styling.title||(connected?'Agent connected':'Connect agent'));
    if(styling.color)label.style.color=styling.color;if(styling.size)label.style.fontSize=styling.size+'px';
    const sub=node(agent,'small',styling.subtitle??(connected?'Customize forecast and tools':'Personalize your forecast'));
    if(styling.subtitleColor)sub.style.color=styling.subtitleColor;if(styling.subtitleSize)sub.style.fontSize=styling.subtitleSize+'px';
    if(place){
      const line=node(root,'section',null,'row'),city=node(line,'div');node(city,'h2',place.name);
      node(city,'small',[place.admin1,place.country].filter(Boolean).join(', '));
      button(line,p.cityButton||'Change city',choose);
    }
    if(note||busy)node(root,'p',busy?'Updating forecast…':note,'help').setAttribute('role','status');
    if(note && place && !busy)button(root,'Try again',refresh);
    if(auto()&&place?.automatic)button(root,'Keep this city',()=>select({...place,automatic:false}));
    else {button(root,'Use my location',locate);node(root,'p','Uses approximate location while open. Open-Meteo receives rounded coordinates for your forecast.','help');}
    if(!place){
      const hero=node(root,'section',null,'scene empty');button(hero,p.cityButton||'Choose a city',choose,'primary');
      node(hero,'p','Abe. Give me a city or a postal code.');
    }
    if(data){
      const metrics=fields(),compare={'>':(a,b)=>a>b,'<':(a,b)=>a<b,'>=':(a,b)=>a>=b,'<=':(a,b)=>a<=b};
      for(const rule of p.alerts||[])if(compare[rule.op]?.(metrics[rule.metric],rule.value)){const b=node(root,'section',rule.text,'banner');b.style.color=rule.color||'var(--accent)';}
      for(const name of new Set([...(p.order||[]),'current','hourly','daily'])){
        if(p['show'+name[0].toUpperCase()+name.slice(1)]!==false)({current,hourly,daily})[name]?.(root);
      }
      const footer=node(root,'footer');const source=node(footer,'a','Open-Meteo');source.href='https://open-meteo.com/';source.target='_blank';source.rel='noopener noreferrer';
      button(footer,p.refreshButton||'Refresh',auto()?locate:refresh);
    }
    applySurface(root);
  }
  const styleProps=new Set(['color','backgroundColor','fontSize','fontWeight','fontStyle','textAlign','borderRadius','padding','display','opacity']);
  function applySurface(root){
    for(const item of surface)for(const rule of item.rules){
      for(const n of root.querySelectorAll(rule.selector)){
        if(rule.set.text!==undefined)n.textContent=rule.set.text;
        if(rule.set.description!==undefined)n.setAttribute('aria-label',rule.set.description);
        for(const [key,value] of Object.entries(rule.set.style||{}))if(styleProps.has(key))n.style[key]=value;
      }
    }
  }
  function choose(){lookup++;note='';el('results').replaceChildren();el('search-status').textContent='';el('city').showModal();el('query').focus();}
  function closeCity(){searchId++;el('city').close();}
  async function json(url,params) {
    const req=new URL(url);req.search=new URLSearchParams(params);
    const abort=new AbortController(),timer=setTimeout(()=>abort.abort(),12000);
    try{const response=await fetch(req,{signal:abort.signal,credentials:'omit'});if(!response.ok)throw Error();return await response.json();}
    finally{clearTimeout(timer);}
  }
  async function search(ev){
    ev.preventDefault();const id=++searchId, target=el('results');target.replaceChildren();el('search-status').textContent='Searching…';
    try{
      const {results=[]}=await json('https://geocoding-api.open-meteo.com/v1/search',{name:el('query').value.trim(),count:8,language:navigator.language.split('-')[0]});
      if(id!==searchId)return;el('search-status').textContent=results.length?'':'No places found.';
      for(const city of results)button(target,[city.name,city.admin1,city.country].filter(Boolean).join(', '),()=>{closeCity();select(city);});
    }catch{if(id===searchId)el('search-status').textContent='Could not search cities. Try again.';}
  }
  function select(city){
    lookup++;note='';save('locationMode',city.automatic?'auto':'manual');
    const changed=!place||place.latitude!==city.latitude||place.longitude!==city.longitude;place=city;
    if(changed){data=null;updated=0;}
    save('cache',{place,data,updated});render();refresh();
  }
  function locate(){
    const id=++lookup;lastLocate=Date.now();note='Locating…';render();
    const done=city=>{
      if(id!==lookup)return;
      if(!city){note='Location unavailable. Choose a city or allow location in Settings.';render();return;}
      select({...city,automatic:true});
    };
    if(window.webkit?.messageHandlers?.weatherHost){
      const receive=e=>{if(e.detail.id!==id)return;window.removeEventListener('weather-location',receive);done(e.detail.place);};
      window.addEventListener('weather-location',receive);
      window.webkit.messageHandlers.weatherHost.postMessage({op:'locate',id});
    }else if(navigator.geolocation){
      navigator.geolocation.getCurrentPosition(p=>done({name:'Current location',latitude:Math.round(p.coords.latitude*100)/100,longitude:Math.round(p.coords.longitude*100)/100}),()=>done(null),{maximumAge:120000,timeout:10000,enableHighAccuracy:false});
    }else done(null);
  }
  async function refresh(){
    if(!place){choose();return;}const id=++revision;busy=true;note='';render();
    try{
      const next=await json('https://api.open-meteo.com/v1/forecast',{latitude:place.latitude,longitude:place.longitude,current:'temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m',hourly:'temperature_2m,weather_code,precipitation_probability',daily:'weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max',timezone:'auto',forecast_days:7});
      if(!Number.isFinite(next.current?.temperature_2m)||!Array.isArray(next.hourly?.time)||!Array.isArray(next.daily?.time))throw Error();
      if(id!==revision)return;data=next;updated=Date.now();save('cache',{place,data,updated});
    }catch{if(id===revision)note=data?'Could not refresh. Showing the saved forecast.':'Could not load the forecast.';}
    finally{if(id===revision){busy=false;render();}}
  }
  function openTools(){el('forecast').hidden=true;el('agent-home').hidden=false;Workshop.refresh();if(!document.querySelector('[data-workshop] .ws-card'))Workshop.open();}
  function closeTools(){Workshop.back();el('agent-home').hidden=true;el('forecast').hidden=false;render();window.scrollTo(0,0);}
  const actions={units,refresh,city:choose,locate,locationMode:()=>{localStorage.removeItem(prefix+'locationMode');if(auto())locate();else render();}};
  window.SettingsHost={name:()=>'YHWH Weather',read:()=>JSON.stringify(fields()),apply(raw){
    const next=JSON.parse(raw);if(['showCurrent','showDaily','showHourly'].every(k=>next[k]===false))return false;
    if(next.units!==profile.units)localStorage.removeItem(prefix+'fahrenheit');
    if(next.locationMode!==profile.locationMode)localStorage.removeItem(prefix+'locationMode');
    save('options',next);profile=next;render();return true;
  },action(name){closeTools();actions[name]?.();},close:closeTools};
  window.NativeCapabilities={
    describe:()=>JSON.stringify({version:1,operations:['page'],surface:{root:'#forecast',selectors:['header h1','button.agent','.hero-temp','.note','.week','.strip']}}),
    setSurfaceRules(raw){try{const rules=JSON.parse(raw);for(const group of rules)for(const r of group.rules){if(r.kind!=='dom')return false;el('forecast').querySelectorAll(r.selector);}
      save('surface',rules);surface=rules;render();return true;}catch{return false;}},
    request(token,raw){
      let ok=false;try{const request=JSON.parse(raw);if(request.op==='page'&&typeof request.html==='string'&&request.html.length<=48000){
        const key='feature.'+String(request.featureId || '').slice(0,150);
        const frame=document.createElement('iframe');frame.setAttribute('sandbox','allow-scripts');frame.title=request.title||'Feature';
        const channel=new MessageChannel();
        channel.port1.onmessage=event=>{
          const entries=event.data;
          if(!Array.isArray(entries)||entries.length>512||!entries.every(e=>Array.isArray(e)&&e.length===2&&e.every(v=>typeof v==='string')))return;
          if(JSON.stringify(entries).length<=100000)save(key,entries);
        };
        const dialog=el('feature');
        dialog.addEventListener('close',()=>setTimeout(()=>channel.port1.close(),0),{once:true});
        frame.addEventListener('load',()=>frame.contentWindow?.postMessage({html:request.html,entries:read(key,[])},'*',[channel.port2]),{once:true});
        frame.src='feature.html';
        const dlg=el('feature');dlg.querySelector('iframe')?.remove();dlg.append(frame);dlg.showModal();ok=true;
      }}catch{}
      queueMicrotask(()=>window.dispatchEvent(new CustomEvent('native-capability',{detail:{token,ok,error:ok?undefined:{message:'Unavailable on iOS'}}})));
    }
  };
  return {render,openTools,closeTools,search,closeCity,choose,fields,condition,
    connection(state){connected=state;render();},
    resume(){if(auto()&&Date.now()-lastLocate>=120000)locate();else if(!busy&&place&&Date.now()-updated>=900000)refresh();}};
})();
