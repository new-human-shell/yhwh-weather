(() => {
  'use strict';
  const host=window.SettingsHost;
  const bool=[true,false];
  const metrics={
    ready:'1 when cached local forecast exists, else 0. Gate forecast widgets on ready.',
    tempC:'current Celsius',tempF:'current Fahrenheit',feelsC:'apparent Celsius',feelsF:'apparent Fahrenheit',
    humidity:'relative humidity percent',windKph:'wind speed km/h',windMph:'wind speed mph',
    rain:'today precipitation chance percent',nextRain:'highest precipitation chance over next 8 hours',
    lowC:'daily low Celsius',highC:'daily high Celsius',lowF:'daily low Fahrenheit',highF:'daily high Fahrenheit',
    ageMinutes:'minutes since last forecast update',weatherCode:'Open-Meteo condition code',
    useF:'1 for Fahrenheit, 0 for Celsius',hourCount:'hourly forecast length',dayCount:'daily forecast length'
  };
  const limit=(min,max)=>({min,max});
  const options={
    title:'short',cityButton:'short',refreshButton:'short',hourTitle:'short',dayTitle:'short',
    background:'color',panel:'color',accent:'color',cloud:'color',frost:'color',ink:'color',muted:'color',edge:'color',
    font:['serif','sans-serif','monospace'],textScale:limit(85,125),radius:limit(0,30),temperatureSize:limit(36,84),
    locationMode:['auto','manual'],
    units:['C','F','system'],clock:['12h','24h','system'],windUnits:['auto','mph','km/h','m/s'],
    hours:limit(1,24),days:limit(1,7),showNote:bool,showMetrics:bool,showHourly:bool,showDaily:bool,showCurrent:bool,
    order:'sections',dashboard:'metrics',alerts:'alerts',ui:'ui'
  };
  const guide=[
    'Change the native forecast through options. For a native-only request use blocks:[] and never a tutorial. Widgets in blocks live in Weather tools, one tap from the forecast. Native alerts are conditional banners on the forecast. There are no background notifications.',
    'If the user wants local weather automatically, wants the phone to guess their position, or wants to avoid entering a city or ZIP unless the guess is wrong, set options.locationMode to "auto" with blocks:[]. Use "manual" for city or postal code entry instead. For a requested location button, use a button block with action:"locate" and args:{}.',
    'On return to Forecast, automatic mode asks Android for approximate location with permission. The user can choose a city or ZIP if the estimate is wrong, denied or unavailable. Android chooses the source. Never promise precise GPS, Wi-Fi or cell selection, IP lookup, background tracking, permission approval or a successful fix.',
    'Location stays outside these tools and ChatGPT. The native forecast uses the device geocoder for a label and sends rounded coordinates to Open-Meteo. Never ask for phone coordinates in chat or invent a location metric.',
    '"short" is a non-empty single-line string of up to 60 characters. Set only requested labels. Units apply as a default and can still be toggled. Hourly forecast supports 1-24 hours and daily supports 1-7 days.',
    'options.order is an ordered list of unique section names current,hourly,daily. Include all three; omitted sections follow in default order. To hide use the show booleans. options.dashboard orders up to 6 unique metrics from feels,wind,humidity,rain,nextRain,low,high. Colors #RRGGBB, sizes integers.',
    'options.alerts is an array of up to 6 {metric,op,value,text,color?}. metric is one of tempC,tempF,windKph,windMph,humidity,rain,nextRain,ageMinutes. op one of >=,>,<=,<. value integer -500..10000, text up to 100 characters. Choose meaningful thresholds. Only shows for matching cached data.',
    'options.ui is an array of up to 3 native agent button overrides {target:"agent",when?,title?,subtitle?,size?,subtitleSize?,color?,subtitleColor?}. when connected, disconnected or always. title up to 60 characters, subtitle up to 100 or empty. size 12..32, subtitleSize 10..24. Use separate fields for two lines.',
    'Example {"title":"Rain watch","place":"home","blocks":[],"options":{"alerts":[{"metric":"nextRain","op":">=","value":40,"text":"Pack an umbrella"}],"ui":[{"target":"agent","when":"connected","title":"Sky lab","size":24,"subtitle":"Ask about weather","subtitleSize":12}]}}'
  ].join('\n');
  const valid=(s,n)=>typeof s==='string'&&!!s.trim()&&Array.from(s).length<=n&&!/[\p{Cc}\p{Cs}\p{Zl}\p{Zp}\u202a-\u202e\u2066-\u2069]/u.test(s);
  const integer=(n,a,b)=>Number.isInteger(n)&&n>=a&&n<=b;
  const color=s=>typeof s==='string'&&/^#[0-9A-Fa-f]{6}$/.test(s);
  const array=(v,max)=>Array.isArray(v)&&v.length>0&&v.length<=max;
  const list=(v,set,max)=>array(v,max)&&new Set(v).size===v.length&&v.every(x=>set.includes(x));
  const fields=(o,spec)=>o&&typeof o==='object'&&!Array.isArray(o)&&Object.entries(o).every(([k,v])=>Object.prototype.hasOwnProperty.call(spec,k)&&spec[k](v));
  const ui={target:v=>v==='agent',when:v=>['connected','disconnected','always'].includes(v),
    title:v=>valid(v,60),subtitle:v=>v===''||valid(v,100),size:v=>integer(v,12,32),subtitleSize:v=>integer(v,10,24),color,subtitleColor:color};
  const alert={metric:v=>['tempC','tempF','windKph','windMph','humidity','rain','nextRain','ageMinutes'].includes(v),
    op:v=>['>=','>','<=','<'].includes(v),value:v=>integer(v,-500,10000),text:v=>valid(v,100),color};
  const check={
    short:v=>valid(v,60),sections:v=>list(v,['current','hourly','daily'],3),
    metrics:v=>list(v,['feels','wind','humidity','rain','nextRain','low','high'],6),
    ui:v=>array(v,3)&&v.every(u=>fields(u,ui)&&u.target&&Object.keys(u).some(k=>!['target','when'].includes(k))),
    alerts:v=>array(v,6)&&v.every(a=>fields(a,alert)&&a.metric&&a.op&&a.text&&Number.isInteger(a.value))
  };
  function merge(acc,next){
    const {ui,alerts,...fields}=next;
    Object.assign(acc,fields);
    if(alerts)acc.alerts=[...(acc.alerts||[]),...alerts].slice(-6);
    if(ui){
      const out=new Map();
      for(const r of [...(acc.ui||[]),...ui])for(const when of ['connected','disconnected']){
        if(r.when&&r.when!=='always'&&r.when!==when)continue;
        out.set(when,{...out.get(when),...r,when});
      }
      acc.ui=Array.from(out.values());
    }
  }
  function node(p,tag,text,css){
    const el=document.createElement(tag);el.textContent=text;if(css)el.className=css;p.append(el);return el;
  }
  function label(el,r){
    el.replaceChildren();
    const title=node(el,'strong',r.title||'Connect agent');
    if(r.size)title.style.fontSize=r.size+'px';
    if(r.color)title.style.color=r.color;
    if(r.subtitle){
      const sub=node(el,'small',r.subtitle);
      if(r.subtitleSize)sub.style.fontSize=r.subtitleSize+'px';
      if(r.subtitleColor)sub.style.color=r.subtitleColor;
    }
  }
  function preview(el,k,v){
    if(k==='ui')for(const r of v){
      node(el,'small','Agent · '+(r.when||'always'));
      label(node(el,'div','','custom-label'),r);
    }else if(k==='alerts')for(const a of v){
      node(el,'strong',a.text);
      node(el,'div',a.metric+' '+a.op+' '+a.value);
    }else if(k==='locationMode'){
      node(el,'strong',v==='auto'?'Use approximate location':'Choose a city or ZIP');
      if(v==='auto')node(el,'div','Forecast asks Android for permission. It uses the device geocoder for a place name and sends rounded coordinates to Open-Meteo. You can choose a city instead.');
    }else return false;
    return true;
  }
  let state={},connected=false;
  function connection(status){
    connected=status;
    const r=state.ui?.find(u=>u.when===(status?'connected':'disconnected'));
    label(document.getElementById('agent-connect'),r||{});
  }
  function apply(layer){
    if(!host.apply(JSON.stringify(layer)))return false;
    state=layer;
    connection(connected);
    const m=JSON.parse(host.read());
    const summary=[m.useF?'°F':'°C'];
    if(layer.showHourly!==false)summary.push((m.hourCount||8)+' hours');
    if(layer.showDaily!==false)summary.push((m.dayCount||7)+' days');
    if(layer.locationMode==='auto'){
      summary.push('Automatic location requested. Open Forecast to use Android’s approximate location or choose a city.');
    }else if(layer.locationMode==='manual'){
      summary.push(m.ready?'Manual location':'Choose a city or ZIP in Forecast');
    }else if(!m.ready)summary.push('Open Forecast to load weather');
    document.getElementById('effective').textContent=summary.join(' · ');
    return true;
  }
  const examples=[
    {ask:'Use Celsius and a 24-hour clock. Put the week first and show an umbrella reminder when the chance of rain in the next eight hours is at least 40%.',
     tool:{title:'Rain watch',place:'home',options:{units:'C',clock:'24h',order:['daily','current','hourly'],
       alerts:[{metric:'nextRain',op:'>=',value:40,text:'Pack an umbrella',color:'#9FD9FF'}]},
       blocks:[{type:'meter',label:'Rain in the next eight hours',expr:'nextRain',max:100,when:'ready'},
         {type:'button',label:'Refresh forecast',action:'refresh',args:{}}]}},
    {ask:'Show temperature, rain and wind on the main screen, drop the hourly strip, and make the connected button say Sky lab over Ask about weather.',
     tool:{title:'A simpler forecast',place:'home',options:{showHourly:false,dashboard:['rain','wind','feels'],ui:[
       {target:'agent',when:'connected',title:'Sky lab',subtitle:'Ask about weather',size:23,subtitleSize:12}]},blocks:[]}}
  ];
  Workshop.setup({name:host.name(),places:{home:'Weather tools'},metrics,options,examples,apply,merge,check,guide,connection,preview,
    read:()=>JSON.parse(host.read()),actions:{
      forecast:{label:'Return to forecast',run:()=>host.close()},
      refresh:{label:'Refresh local forecast',run:()=>host.action('refresh')},
      locate:{label:'Ask Android for approximate location',run:()=>host.action('locate')},
      city:{label:'Open city chooser',run:()=>host.action('city')},
      units:{label:'Switch °C / °F',run:()=>host.action('units')}
    }});
})();
