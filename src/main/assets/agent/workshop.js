/* Agent workshop. Plugin code runs in a disposable worker. */
window.Workshop=(()=>{
'use strict';
const own=(o,k)=>o!=null&&Object.prototype.hasOwnProperty.call(o,k);
const object=o=>!!o&&typeof o==='object'&&!Array.isArray(o);
const clone=x=>JSON.parse(JSON.stringify(x));
const bytes=x=>new TextEncoder().encode(x).length;
const id=()=>Array.from(crypto.getRandomValues(new Uint32Array(4)),v=>v.toString(16).padStart(8,'0')).join('');
const check=(ok,message)=>{if(!ok)throw Error(message||'That definition is incomplete.')};
const string=(v,max=80)=>typeof v==='string'&&!!v.trim()&&v.length<=max&&!/[\x00-\x08\x0b-\x1f\u202a-\u202e\u2066-\u2069]/.test(v);
const color=v=>typeof v==='string'&&/^#[\da-f]{6}$/i.test(v);
const number=n=>Number.isFinite(n)&&Math.abs(n)<=1e12;
const bounded=n=>number(n)?n:0;
const fmt=n=>String(Math.round(bounded(n)*10000)/10000);
function fields(o,names){
  check(object(o),'Expected a JSON object.');
  for(const k of Object.keys(o))check(names.split(' ').includes(k),'Unsupported field “'+k.slice(0,35)+'”.');
}
function conforms(value,spec){
  if(Array.isArray(spec))return spec.includes(value);
  if(typeof spec==='string'&&own(cfg.check,spec))return cfg.check[spec](value);
  if(spec==='color')return color(value);
  if(spec==='symbols')return typeof value==='string'&&Array.from(value).length>=1&&Array.from(value).length<=10&&!/[\s\p{C}\p{M}]/u.test(value);
  return object(spec)&&number(value)&&value>=spec.min&&value<=spec.max;
}
const ops={
  '+':(a,b)=>a+b,'-':(a,b)=>a-b,'*':(a,b)=>a*b,'/':(a,b)=>b?a/b:0,'%':(a,b)=>b?a%b:0,
  min:(a,b)=>Math.min(a,b),max:(a,b)=>Math.max(a,b),abs:a=>Math.abs(a),round:a=>Math.round(a),ceil:a=>Math.ceil(a),floor:a=>Math.floor(a),
  '>':(a,b)=>+(a>b),'<':(a,b)=>+(a<b),'=':(a,b)=>+(a===b),'!=':(a,b)=>+(a!==b),'>=':(a,b)=>+(a>=b),'<=':(a,b)=>+(a<=b),
  and:(a,b)=>+(!!a&&!!b),or:(a,b)=>+(!!a||!!b),not:a=>+!a,if:(a,b,c)=>a?b:c
};
let cfg,key,items=[],undo=null,dialog,pending='',draft=null,editing='',importing=null,account=null,
    selected=-1,online=false,lastModel='',loadProblem='',family,loom;
const inputs=['number','stepper','check','slider','note','list'];
const numeric=b=>inputs.includes(b.type)&&b.type!=='note'&&b.type!=='list';
/* mini-programs v1 */
// A program is an expression tree with a persistent private store. No generated
// code, network, native bridge calls or ambient JavaScript names are evaluated.
const Mini=(()=>{
 const require=(ok,msg='Check the program definition.')=>{if(!ok)throw Error(msg)};
 const dict=x=>x!==null&&typeof x==='object'&&!Array.isArray(x);
 const has=(v,k)=>v!=null&&Object.prototype.hasOwnProperty.call(v,k);
 const key=k=>typeof k==='string'&&/^[A-Za-z][A-Za-z0-9_]{0,31}$/.test(k)&&!(k in {})&&!['item','index','step'].includes(k);
 const atom=x=>typeof x==='string'||typeof x==='boolean'||typeof x==='number';
 const str=x=>atom(x)?String(x).slice(0,4000):'';
 const num=x=>atom(x)&&Number.isFinite(Number(x))?Number(x):0;
 const list=x=>Array.isArray(x)?x:[];
 const size=x=>Array.isArray(x)?x.length:str(x).length;
 function value(x){
   let budget=5000;
   function walk(n,d){
    require(--budget>=0&&d<=10,'Use smaller records.');
    if(typeof n==='string')require(n.length<=4000,'Shorten this text.');
    else if(typeof n==='number')require(Number.isFinite(n)&&Math.abs(n)<1e15,'This number is out of range.');
    else if(Array.isArray(n)){require(n.length<=400,'This list is full.');for(const v of n)walk(v,d+1)}
    else if(dict(n)){for(const [k,v] of Object.entries(n)){require(key(k),'Check record field names.');walk(v,d+1)}}
    else require(typeof n==='boolean');
   }
   walk(x,0);require(JSON.stringify(x).length<=48000,'Use less than 48,000 characters per program.');return x;
 }
 function restore(b,data){
   const out={};
   for(const [k,v] of Object.entries(b.init)){
    const x=dict(data)&&has(data,k)?data[k]:v;
    out[k]=typeof x===typeof v&&Array.isArray(x)===Array.isArray(v)?x:v;
   }
   return value(out);
 }
 const arity={
   '+':2,'-':2,'*':2,'/':2,'%':2,min:2,max:2,abs:1,round:1,ceil:1,floor:1,
   '<':2,'>':2,'<=':2,'>=':2,'=':2,'!=':2,and:2,or:2,not:1,if:3,
   cat:-1,len:1,trim:1,upper:1,lower:1,number:1,contains:2,split:2,join:2,
   list:-1,get:2,at:2,append:2,remove:2,replace:3,put:3,slice:3,
   map:2,filter:2,reduce:3,scan:3,call:-1,let:3,
   sum:1,range:1,reverse:1,sort:1,now:0,date:0,random:0,literal:1
 };
 const types='text heading input number check choice button group row each meter bars'.split(' ');
 function validate(b){
  fields(b,'type key init view wide functions');
  require(key(b.key)&&dict(b.init)&&Object.keys(b.init).length<=64,'Give this program a key and initial values.');
  value(b.init);
  let remaining=1900;
  const funcs=has(b,'functions')?b.functions:{};
  require(dict(funcs)&&Object.keys(funcs).length<=16,'Use at most 16 named functions.');
  const calls=new Map();
  for(const [name,fn] of Object.entries(funcs)){
   fields(fn,'params body');
   require(key(name)&&Array.isArray(fn.params)&&fn.params.length<=8&&fn.params.every(key)&&
     new Set(fn.params).size===fn.params.length,'Give each function a name and up to 8 distinct parameters.');
   calls.set(name,new Set());
  }
  // Legacy views permit these names at top level. Functions only receive
  // their arguments and global state/metrics, never the caller's row or step.
  const implicit=new Set(['item','index','step']);
  function expr(e,d=0,scope=implicit,owner=null){
   require(--remaining>0&&d<22,'Simplify this program.');
   const nested=(x,...names)=>expr(x,d+1,names.length?new Set([...scope,...names]):scope,owner);
   if(atom(e)){
    if(typeof e==='string'&&/^\$\w+$/.test(e)){
     const k=e.slice(1);
     require(has(b.init,k)||has(cfg.metrics,k)||scope.has(k),'Unknown variable '+e);
    }
    return;
   }
   if(dict(e)){for(const [k,x] of Object.entries(e)){require(key(k));nested(x)}return}
   require(Array.isArray(e)&&typeof e[0]==='string'&&has(arity,e[0]),'Unknown formula. Use ["list"] for an empty list.');
   const n=arity[e[0]];
   require(n<0||e.length===n+1,'Check the arguments for '+e[0]+'.');
   switch(e[0]){
    case 'literal':value(e[1]);return;
    case 'call':{
     const name=e[1];
     require(typeof name==='string'&&has(funcs,name),'Call a declared function by name.');
     require(e.length===funcs[name].params.length+2,'Check the arguments for '+name+'.');
     if(owner)calls.get(owner).add(name);
     for(let i=2;i<e.length;i++)nested(e[i]);
     return;
    }
    case 'let':
     require(key(e[1]),'Give this local value a name.');
     nested(e[2]);nested(e[3],e[1]);return;
    case 'map':case 'filter':nested(e[1]);nested(e[2],'item','index');return;
    case 'reduce':case 'scan':nested(e[1]);nested(e[2]);nested(e[3],'item','index','acc');return;
    default:for(let i=1;i<e.length;i++)nested(e[i]);
   }
  }
  for(const [name,fn] of Object.entries(funcs))expr(fn.body,0,new Set(fn.params),name);
  const checked=new Set(),active=new Set();
  function visit(name){
   if(checked.has(name))return;
   require(!active.has(name),'Functions cannot call themselves, even indirectly.');
   active.add(name);
   for(const next of calls.get(name))visit(next);
   active.delete(name);checked.add(name);
  }
  for(const name of calls.keys())visit(name);
  function patch(p){
   require(dict(p)&&Object.keys(p).length,'Specify the values to change.');
   for(const [k,e] of Object.entries(p)){require(has(b.init,k),'Declare '+k+' in init.');expr(e)}
  }
  function view(nodes,depth){
    require(depth<=6&&Array.isArray(nodes)&&nodes.length>0&&nodes.length<=60);
    for(const n of nodes){
     require(--remaining>0&&dict(n)&&types.includes(n.type),'Check the program view.');
     const t=n.type;
     fields(n,'type show color background size '+({text:'text',heading:'text',button:'label set steps repeat until disabled',input:'label key',number:'label key',choice:'label key choices',check:'label key',each:'items view',row:'view',group:'view',meter:'label value max',bars:'label values'})[t]);
     if(n.size!==undefined)require(Number.isInteger(n.size)&&n.size>=10&&n.size<=52);
     for(const k of ['color','background'])if(has(n,k))require(color(n[k]));
     for(const k of ['show','disabled','repeat','until'])if(has(n,k))expr(n[k]);
     if(t==='heading'||t==='text')expr(n.text);
     else if(['each','row','group'].includes(t)){
       if(t==='each')expr(n.items);
       view(n.view,depth+1);
     }else{
       expr(n.label);
       if(t==='button'){
        require(!!n.set!==!!n.steps,'Use set or steps on a button.');
        const ps=n.steps||[n.set];require(Array.isArray(ps)&&ps.length&&ps.length<=24);
        ps.forEach(patch);
       }else if(t==='meter'){expr(n.value);expr(n.max)}
       else if(t==='bars')expr(n.values);
       else{
        require(has(b.init,n.key)&&atom(b.init[n.key]),'Bind the field to an initial value.');
        if(t==='choice')require(Array.isArray(n.choices)&&n.choices.length>0&&n.choices.length<=60&&n.choices.every(x=>typeof x==='string'));
       }
     }
    }
  }
  view(b.view,0);
 }
 // The evaluator's budget is shared across nested expressions and all rows.
 function evaluator(state,metrics,funcs={}){
  let budget=36000,space=160000,depth=0;
  function inner(e,local={}){
   require(--budget>0,'This calculation needs too many steps.');
   if(typeof e==='string'&&/^\$\w+$/.test(e)){
    const k=e.slice(1);
    return has(local,k)?local[k]:has(state,k)?state[k]:has(metrics,k)&&typeof metrics[k]==='number'?metrics[k]:0;
   }
   if(atom(e))return e;
   if(dict(e))return Object.fromEntries(Object.entries(e).map(([k,v])=>[k,run(v,local)]));
   const op=e[0],arg=i=>run(e[i],local);
   if(op==='literal')return e[1];
   if(op==='let')return run(e[3],{...local,[e[1]]:arg(2)});
   if(op==='call'){
    const fn=funcs[e[1]],frame={};
    for(let i=0;i<fn.params.length;i++)frame[fn.params[i]]=arg(i+2);
    return run(fn.body,frame);
   }
   if(op==='if')return arg(1)?arg(2):arg(3);
   if(op==='and')return Boolean(arg(1)&&arg(2));
   if(op==='or')return Boolean(arg(1)||arg(2));
   const a=e.length>1?arg(1):0;
   if(op==='map'||op==='filter'||op==='reduce'||op==='scan'){
    const rows=list(a);
    require(rows.length<=400,'Process at most 400 rows.');
    if(op==='map'||op==='filter')return rows[op]((item,index)=>run(e[2],{...local,item,index}));
    let acc=arg(2);
    const out=[];
    for(let index=0;index<rows.length;index++){
     acc=run(e[3],{...local,acc,item:rows[index],index});
     if(op==='scan')out.push(acc);
    }
    return op==='scan'?out:acc;
   }
   const b=e.length>2?arg(2):0,c=e.length>3?arg(3):0;
   if(['>','<','>=','<='].includes(op))require(atom(a)&&atom(b),'Compare numbers or text.');
   switch(op){
    case '+':return num(a)+num(b);case '-':return num(a)-num(b);case '*':return num(a)*num(b);
    case '/':return num(b)?num(a)/num(b):0;case '%':return num(b)?num(a)%num(b):0;
    case 'min':case 'max':return Math[op](num(a),num(b));
    case 'abs':case 'floor':case 'round':case 'ceil':return Math[op](num(a));
    case '=':return a===b;case '!=':return a!==b;case '>':return a>b;case '<':return a<b;
    case '>=':return a>=b;case '<=':return a<=b;case 'not':return !a;
    case 'number':return num(a);case 'trim':return str(a).trim();case 'len':return size(a);
    case 'upper':return str(a).toUpperCase();case 'lower':return str(a).toLowerCase();
    case 'contains':return Array.isArray(a)?a.includes(b):str(a).includes(str(b));
    case 'split':return str(a).split(str(b),400);case 'join':return list(a).map(str).join(str(b).slice(0,32)).slice(0,4000);
    case 'list':case 'cat':{
     const vals=[a,b,c].slice(0,e.length-1);
     for(let i=4;i<e.length;i++)vals.push(arg(i));
     return op==='cat'?vals.map(str).join('').slice(0,4000):vals;
    }
    case 'range':return Array.from({length:Math.max(0,Math.min(400,num(a)))},(_,i)=>i);
    case 'at':case 'get':return atom(b)&&has(a,b)&&!(b in {})?a[b]:'';
    case 'put':require(dict(a)&&key(b));return {...a,[b]:c};
    case 'append':return [...list(a),b];case 'remove':return list(a).filter((v,i)=>i!==num(b));
    case 'replace':return list(a).map((v,i)=>i===num(b)?c:v);
    case 'slice':return (Array.isArray(a)?a:str(a)).slice(num(b),num(c));
    case 'sum':return list(a).reduce((n,x)=>n+num(x),0);
    case 'reverse':return [...list(a)].reverse();
    case 'sort':return [...list(a)].sort((x,y)=>typeof x==='number'&&typeof y==='number'?x-y:str(x).localeCompare(str(y)));
    case 'now':return Date.now();case 'date':return new Date().toLocaleDateString();case 'random':return Math.random();
    default:throw Error('Check the formula.');
   }
  }
  function run(e,local){
   require(++depth<=96,'Use fewer nested calculations.');
   const v=inner(e,local);depth--;
   space-=typeof v==='string'?v.length:Array.isArray(v)?v.length:dict(v)?Object.keys(v).length:1;
   require(space>=0,'Use less output.');return v;
  }
  return run;
 }
 function bind(root,b,read,metrics,save){
   let typing=null,rendering=false;
   // Update controls and conditionals on each keystroke without detaching the
   // current input. Moving that input would cancel Android IME composition.
   function reconcile(next){
    const focus=typing;
    if(!focus||!root.contains(focus)){root.replaceChildren(next);return}
    const idx=[...root.querySelectorAll('[data-field]')].filter(n=>n.dataset.field===focus.dataset.field).indexOf(focus);
    const peer=[...next.querySelectorAll('[data-field]')].filter(n=>n.dataset.field===focus.dataset.field)[idx];
    if(!peer){root.replaceChildren(next);return}
    let old=focus,replacement=peer;
    while(old!==root.firstElementChild&&replacement!==next){
      const parent=old.parentNode,source=replacement.parentNode;
      for(const n of [...parent.childNodes])if(n!==old)n.remove();
      const kids=[...source.childNodes],at=kids.indexOf(replacement);
      old.before(...kids.slice(0,at));old.after(...kids.slice(at+1));
      old=parent;replacement=source;
    }
   }
   const fail=e=>{const n=E('div',e.message||'Review this formula.','ws-message');n.setAttribute('role','alert');root.querySelector('[role=alert]')?.remove();root.append(n)};
   const redraw=()=>{
    if(rendering)return;
    rendering=true;
    try{
     const state=read(),m=metrics()||{},run=evaluator(state,m,b.functions);
     let nodes=0;
     const frame=E('div',null,'program-view');
     function display(parent,view,vars={}){
      for(const n of view){
       require(++nodes<=800,'Limit the visible rows with slice.');
       const ev=x=>run(x,vars);
       if(has(n,'show')&&!ev(n.show))continue;
       const t=n.type;
       let el;
       if(t==='each'){
         const rows=list(ev(n.items));
         for(let index=0;index<rows.length;index++)display(parent,n.view,{...vars,item:rows[index],index});
         continue;
       }else if(t==='group'||t==='row'){
         el=E('div');
         if(t==='row')Object.assign(el.style,{display:'flex',gap:'8px',alignItems:'center',flexWrap:'wrap'});
         display(el,n.view,vars);
       }else if(t==='text'||t==='heading'){
         el=E(t==='heading'?'strong':'div',str(ev(n.text)));
         Object.assign(el.style,{whiteSpace:'pre-wrap',overflowWrap:'anywhere'});
       }else if(t==='button'){
         el=B(str(ev(n.label)),()=>{
          try{
           // All steps run in an isolated copy. No partial writes on failure.
           const next={...read()},calc=evaluator(next,metrics()||{},b.functions);
           const count=n.repeat===undefined?1:Math.floor(num(calc(n.repeat,vars)));
           require(count>=0&&count<=512,'Choose 0 to 512 iterations.');
           for(let step=0;step<count;step++){
            const local={...vars,step};
            if(has(n,'until')&&calc(n.until,local))break;
            for(const patch of n.steps||[n.set]){
             const diff={};
             for(const [k,x] of Object.entries(patch)){
               const v=calc(x,local);
               require(typeof v===typeof b.init[k]&&Array.isArray(v)===Array.isArray(b.init[k]),'Keep the type of '+k+' consistent.');
               diff[k]=v;
             }
             Object.assign(next,diff);value(next);
            }
           }
           save(next);
          }catch(e){fail(e)}
         });
         el.disabled=has(n,'disabled')&&!!ev(n.disabled);
       }else if(t==='meter'||t==='bars'){
         el=E('div');el.append(E('span',str(ev(n.label))));
         const values=t==='meter'?[num(ev(n.value))]:list(ev(n.values)).slice(-64).map(num);
         const max=t==='meter'?num(ev(n.max)):Math.max(1,...values);
         const bars=E('div');
         Object.assign(bars.style,{display:'flex',alignItems:'end',height:t==='meter'?'12px':'72px',gap:'2px',background:'var(--ws-tint)'});
         for(const v of values){
           const bar=E('div'),extent=Math.round(100*Math.max(0,Math.min(1,v/Math.max(.0001,max))))+'%';
           Object.assign(bar.style,{width:t==='meter'?extent:'100%',height:t==='meter'?'100%':extent,background:n.color||'var(--ws-accent)'});
           bars.append(bar);
         }
         bars.setAttribute('role','img');bars.setAttribute('aria-label',values.join(', '));el.append(bars);
       }else{
         const k=n.key,label=str(ev(n.label));
         el=E('label');el.append(E('span',label));
         const input=E(t==='choice'?'select':'input');
         input.setAttribute('aria-label',label);
         if(t==='choice')for(const option of n.choices)input.append(new Option(option,option));
         else input.type=t==='check'?'checkbox':t==='number'?'number':'text';
         if(t==='check')input.checked=!!state[k];else input.value=String(state[k]);
         if(t==='input')input.maxLength=4000;
         if(t==='number')input.step='any';
         const commit=()=>{
           try{
            const v=t==='check'?(typeof b.init[k]==='boolean'?input.checked:+input.checked):t==='number'?num(input.value):input.value;
            save(value({...read(),[k]:v}));
           }catch(e){fail(e)}
         };
         if(t==='input'||t==='number'){
           input.dataset.field=k;
           input.oninput=()=>{typing=input;try{commit()}finally{typing=null}};
           input.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();input.blur();redraw()}};
         }else input.onchange=commit;
         if(t!=='check')Object.assign(input.style,{width:'100%',display:'block'});
         el.append(input);
       }
       el.style.minWidth='0';el.style.maxWidth='100%';el.style.margin='4px 0';
       if(n.color)el.style.color=n.color;
       if(n.size)el.style.fontSize=n.size+'px';
       if(n.background){el.style.background=n.background;el.style.padding='8px';el.style.borderRadius='8px'}
       parent.append(el);
      }
     }
     display(frame,b.view);reconcile(frame);
    }catch(e){fail(e)}
    finally{rendering=false}
   };
   return redraw;
 }

 
 return {validate,bind,restore};
})();
/* end mini-programs */

// File listings live only in this view. The snippet contains a glob and
// presentation rules. Native file handles, rows and paths never enter state.
const FolderCards=(()=>{
 const pageSize=50;
 
 function validate(b){
  fields(b,'type label glob title subtitle action wide');
  if(b.glob===undefined)b.glob='*';
  if(b.label===undefined)b.label='Files';
  check(string(b.label,90)&&string(b.glob,256)&&!/^\//.test(b.glob)&&!/[\\\x00-\x1f\x7f]/.test(b.glob)&&
   !b.glob.split('/').some(x=>x==='..'||x==='.'),'Use a relative file filter such as *.mp4.');
  if(b.wide!==undefined)check(typeof b.wide==='boolean');
  if(b.action!==undefined)check(string(b.action,32),'Use a short label for opening files.');
  for(const k of ['title','subtitle'])if(b[k]!==undefined){
   check((k==='subtitle'&&b[k]==='')||string(b[k],240)&&
     !/[{}]/.test(b[k].replace(/\{(name|path|mime|size|sizeHuman)\}/g,'')),'Choose valid file row fields.');
  }
 }
 function readable(n){
  if(n<0)return 'Size unknown';
  const unit=Math.min(4,Math.floor(Math.log2(Math.max(1,n))/10));
  return (n/1024**unit).toFixed(unit?1:0)+' '+['B','KiB','MiB','GiB','TiB'][unit];
 }
 function render(template,file){
  return template.replace(/\{(name|path|mime|size|sizeHuman)\}/g,(_,k)=>
   k==='sizeHuman'?readable(file.size):k==='size'&&file.size<0?'Unknown':String(file[k]));
 }
 let active=null;
 function mount(root,b,preview){
  root.classList.add('ws-wide');
  const host=window.FolderStream;
  const tag=(el,k)=>{el.dataset.files=k;return el};
  const button=(s,k,fn)=>tag(B(s,fn),k);
  const choose=button('Choose folder','choose',begin);
  const cancel=button('Cancel','cancel',()=>stop('Cancelled'));
  const previous=button('Previous','previous',()=>move(-1));
  const next=button('Next','next',()=>move(1));
  const rows=tag(E('div'),'rows'),status=tag(E('div'),'status');
  const heading=E('div',null,'ws-line'),pager=E('div',null,'ws-line');
  const detail=E('small',b.glob+' · All subfolders');
  const message=tag(E('small'),'message');
  status.setAttribute('role','status');
  status.setAttribute('aria-live','polite');
  for(const el of [root,rows,status,heading,pager,detail,message]){
   Object.assign(el.style,{minWidth:'0',maxWidth:'100%',overflowWrap:'anywhere'});
  }
  Object.assign(rows.style,{maxHeight:'48vh',overflowY:'auto',overscrollBehavior:'contain'});
  Object.assign(root.style,{display:'grid',gridTemplateColumns:'minmax(0,1fr)',gap:'8px'});
  Object.assign(status.style,{fontSize:'.9em',fontVariantNumeric:'tabular-nums'});
  heading.append(E('strong',b.label),detail);
  heading.style.flexWrap='wrap';
  pager.append(previous,next);
  root.append(heading,choose,cancel,status,message,rows,pager);
  let token='',phase='',page=0,files=[],skipped=0,observer=null,scheduled=false;
  function busy(){return phase==='Choosing folder'||phase==='Scanning'}
  function controls(){
   choose.disabled=preview||!host||busy();
   cancel.hidden=!busy();
   choose.hidden=busy();
   rows.hidden=!files.length;pager.hidden=files.length<=pageSize;
   previous.disabled=page===0;next.disabled=(page+1)*pageSize>=files.length;
   const n=files.length;
   status.textContent=preview?'Install to choose a folder.':!host?'Open this tool in the Android app.':
    !phase?'Choose a folder to list its files here.':phase+' · '+n+(n===1?' file':' files')+
     (skipped?' · '+skipped+' skipped':'')+(n>pageSize?' · '+(page*pageSize+1)+'–'+Math.min((page+1)*pageSize,n):'');
   message.hidden=!message.textContent;
  }
  function draw(){
   scheduled=false;
   if(!token)return;
   const first=page*pageSize,end=Math.min(first+pageSize,files.length);
   const fragment=document.createDocumentFragment();
   for(let i=first+rows.childElementCount;i<end;i++){
    const f=files[i],session=token;
    const item=E('div',null,'ws-file-row');
    Object.assign(item.style,{display:'grid',gap:'4px',padding:'10px 0',borderTop:'1px solid var(--ws-edge)',minWidth:'0'});
    const title=E('strong',render(b.title||'{name}',f));
    title.dir='auto';item.append(title);
    if(b.subtitle!==''){
     const subtitle=E('small',render(b.subtitle??'{path} · {sizeHuman}',f));
     subtitle.dir='auto';subtitle.style.color='var(--ws-sub)';item.append(subtitle);
    }
    const open=button(b.action||'Open','open',()=>{
     if(!token||session!==token||!item.isConnected)return;
     message.textContent='';
     try{host.open(token,f.key)}catch{message.textContent='Could not open this file.'}
     controls();
    });
    open.setAttribute('aria-label',(b.action||'Open')+' '+f.name);
    item.append(open);fragment.append(item);
   }
   rows.append(fragment);controls();
  }
  function move(delta){
   const target=page+delta;
   if(target<0||target*pageSize>=files.length)return;
   page=target;rows.replaceChildren();rows.scrollTop=0;draw();
  }
  function stop(reason){
   const old=token,n=files.length;
   token='';phase=reason;files=[];page=0;skipped=0;rows.replaceChildren();
   if(active===stop)active=null;
   observer?.disconnect();observer=null;
   window.removeEventListener('folder-result',receive);
   message.textContent='';controls();
   status.textContent=reason+(n?' · '+n+' found':'');
   if(old)try{host.cancel(old)}catch{}
  }
  function receive({detail:d}){
   if(!token||!d||d.id!==token)return;
   if(!root.isConnected){stop('Closed');return}
   if(d.type==='error'&&(d.opening||phase==='Done')){
    message.textContent=String(d.message||'Could not open this file.');controls();return;
   }
   if(!busy())return;
   if(d.type==='cancelled'){stop('Cancelled');return}
   if(d.type==='error'){stop('Folder unavailable');message.textContent=String(d.message||'Try another folder.');message.hidden=false;return}
   if(!['start','batch','done'].includes(d.type))return;
   if(Number.isSafeInteger(d.skipped)&&d.skipped>=0)skipped=d.skipped;
   if(Array.isArray(d.files))for(const f of d.files){
    if(!f||typeof f.key!=='string'||!f.key||typeof f.name!=='string')continue;
    files.push({key:f.key,name:f.name,path:typeof f.path==='string'?f.path:f.name,
     size:Number.isFinite(f.size)?f.size:-1,mime:typeof f.mime==='string'?f.mime:'application/octet-stream'});
   }
   phase=d.type==='done'?'Done':'Scanning';
   if(phase==='Done'&&active===stop)active=null;
   if(!scheduled){scheduled=true;requestAnimationFrame(draw)}
  }
  function begin(){
   if(preview||!host||busy()||!root.isConnected)return;
   if(active)active('Previous list closed');
   if(token)stop('Previous list closed');
   active=stop;token=id();phase='Choosing folder';message.textContent='';
   observer=new MutationObserver(()=>{if(!root.isConnected)stop('Closed')});
   observer.observe(document.body,{childList:true,subtree:true});
   window.addEventListener('folder-result',receive);controls();
   try{host.pick(token,b.glob)}catch{stop('Could not open the folder picker.')}
  }
  controls();
 }
 return {mount,validate};
})();
// A portable plugin is a JS function from private state and an event to a view.
// Code runs in a disposable worker. Only plain validated JSON returns to the UI.
// No generated code is evaluated by the page that owns the Android interfaces.
// A feature page owns its HTML, scripts and browser storage. Only its launch button runs here.
const FeaturePages=(()=>{
 const ident=value=>typeof value==='string'&&/^[a-zA-Z][a-zA-Z0-9_]{0,47}$/.test(value);
 const valid=b=>{
   fields(b,'type key html label wide');
   check(ident(b.key)&&typeof b.html==='string'&&b.html.trim().length>0&&b.html.length<=48000,'A page needs a key and an HTML document up to 48,000 characters.');
   if(b.label!==undefined)check(string(b.label,90),'Use a short feature label.');
 };
 function capabilities(){
   try{
     const result=JSON.parse(window.NativeCapabilities.describe());
     return {version:result.version,operations:result.operations,schemas:result.schemas,
       permissions:result.permissions,services:result.services,providers:result.providers,
       sensors:(result.sensors||[]).map(s=>({type:s.type,name:s.name})),intents:result.intents,surface:typeof window.NativeCapabilities.surfaceCatalog==='function'?JSON.parse(window.NativeCapabilities.surfaceCatalog()):result.surface};
   }catch{return {operations:[]}}
 }
 function request(req){
   return new Promise((resolve,reject)=>{
     const bridge=window.NativeCapabilities;
     if(!bridge||typeof bridge.request!=='function'){reject(Error('The installed app does not have the Android feature host.'));return}
     const token=id();
     const finish=(result)=>{
       clearTimeout(timer);
       window.removeEventListener('native-capability',receive);
       resolve(result);
     };
     function receive({detail}){
       if(detail?.token===token)finish(detail);
     }
     const timer=setTimeout(()=>finish({ok:false,error:{code:'timeout',message:'Android did not return a result.'}}),300000);
     window.addEventListener('native-capability',receive);
     try{bridge.request(token,JSON.stringify(req))}
     catch(e){finish({ok:false,error:{code:'unavailable',message:e.message||'Android request failed.'}})}
   });
 }
 function mount(row,b,item,preview){
   const button=E('button',b.label||item.tool.title);
   button.type='button';button.disabled=preview;
   const message=E('small','');message.setAttribute('role','status');
   button.onclick=async()=>{
     if(button.disabled||!item.id)return;
     button.disabled=true;message.textContent='';
     try{
       const result=await request({op:'page',featureId:item.id+':'+b.key,title:item.tool.title,html:b.html});
       if(!result.ok)throw Error(result.error?.message||'Could not open this feature.');
     }catch(e){message.textContent=e.message}
     finally{button.disabled=preview}
   };
   row.append(button,message);
 }
 // Compile inline classic scripts without executing them in the app or in the worker.
 async function preflight(blocks){
   const scripts=[];
   for(const block of blocks){
     const template=document.createElement('template');
     template.innerHTML=block.html;
     for(const script of template.content.querySelectorAll('script')){
       if(script.src)continue;
       if(!['','text/javascript','application/javascript','text/ecmascript','application/ecmascript'].includes((script.type||'').trim().toLowerCase()))continue;
       if(script.textContent)scripts.push(script.textContent);
     }
   }
   for(const script of scripts){
     // The JS parser reads the entire script first. A unique first-statement throw
     // proves parsing succeeded; no generated statement is executed by this worker.
     const marker='feature_parse_'+id();
     const strict=/^\s*(?:"use strict"|'use strict')\s*;/.test(script)?'"use strict";\n':'';
     const source=strict+'throw '+JSON.stringify(marker)+';\n'+script;
     const url=URL.createObjectURL(new Blob([source],{type:'text/javascript'}));
     let worker,timer;
     try{
       worker=new Worker(url);
       await new Promise((ok,bad)=>{
         timer=setTimeout(()=>bad(Error('Feature script check timed out.')),5000);
         worker.onerror=e=>{
           e.preventDefault();
           if(String(e.message).includes(marker))ok();
           else bad(Error('Feature JavaScript: '+String(e.message||'Syntax error').slice(0,200)));
         };
       });
     }finally{clearTimeout(timer);worker?.terminate();URL.revokeObjectURL(url)}
   }

 }
 return {valid,capabilities,request,mount,preflight};
})();

const Plugins=(()=>{
 const MAX=360000;
 const fail=(ok,why)=>{if(!ok)throw Error(why||'Invalid plugin result.')};
 const cloneJSON=value=>{
   const raw=JSON.stringify(value);
   fail(raw&&raw.length<=MAX,'Plugin data too large. Save a smaller set.');
   return JSON.parse(raw,(key,val)=>{
     fail(!['__proto__','prototype','constructor'].includes(key),'Use plain data keys.');
     return val;
   });
 };
 const ident=k=>typeof k==='string'&&/^[A-Za-z][a-zA-Z0-9_]{0,47}$/.test(k)&&!(k in {});
 const device={location:'Use approximate location',readText:'Choose text file',saveText:'Save text file',shareText:'Review and share text',scanFolder:'Choose folder to scan'};
 
 function validateBlock(b){
   fields(b,'type key init code wide');
   fail(ident(b.key)&&typeof b.code==='string'&&b.code.trim().length>0&&b.code.length<=48000,'A plugin needs a unique key and a JS function body under 48,000 characters.');
   if(b.init===undefined)b.init={};
   fail(object(b.init),'Use an object for initial plugin values.');
   cloneJSON(b.init);
 }
 function restore(b,s){
   try{return cloneJSON({...b.init,...(object(s)?s:{})})}catch{return cloneJSON(b.init)}
 }
 function run(b,state,event){
   return new Promise((resolve,reject)=>{
     let worker,url,timer;
     const finish=(err,out)=>{
       clearTimeout(timer);worker?.terminate();if(url)URL.revokeObjectURL(url);
       if(err)reject(err);else resolve(out);
     };
     try{
       // The worker is never given file handles, credentials, callbacks or host objects.
       const source='"use strict";\n'+
        'for(const k of ["Worker","SharedWorker","WebSocket","WebTransport","EventSource","XMLHttpRequest","fetch","importScripts","indexedDB","caches","BroadcastChannel","navigator","WebAssembly","Notification","FileReaderSync","RTCPeerConnection"]){try{Object.defineProperty(self,k,{value:undefined,writable:false,configurable:false})}catch{}}\n'+
        'self.onmessage=({data})=>{try{const {state,event,metrics,app,now}=data; const result=(function(state,event,metrics,app,now){\n'+b.code+
        '\n})(state,event,metrics,app,now);const output=Array.isArray(result)?{view:result,state}:{view:result?.view,state:result?.state??state};const text=JSON.stringify(output);postMessage(text.length<=360000?text:JSON.stringify({error:"Result too large"}));}catch(e){postMessage(JSON.stringify({error:String(e.message||e).slice(0,180)}))}};';
       url=URL.createObjectURL(new Blob([source],{type:'text/javascript'}));
       worker=new Worker(url);
       timer=setTimeout(()=>finish(Error('Plugin took too long. Simplify the calculation.')),2400);
       worker.onerror=e=>{e.preventDefault();finish(Error('Plugin could not start. '+String(e.message||'Check its JavaScript.').slice(0,140)))};
       worker.onmessage=e=>{
         try{
           fail(typeof e.data==='string'&&e.data.length<=MAX);
           const out=cloneJSON(JSON.parse(e.data));
           if(out.error)throw Error(String(out.error).slice(0,180));
           fail(object(out.state)&&Array.isArray(out.view)&&out.view.length>0,'Return at least one control and a state object.');
           finish(null,out);
         }catch(err){finish(err)}
       };
       let metrics={};try{metrics=cfg.read()||{}}catch{}
       worker.postMessage({state:restore(b,state),event,metrics:cloneJSON(metrics),app:{name:cfg.name,places:cfg.places,actions:Object.keys(cfg.actions),options:Object.keys(cfg.options)},now:Date.now()});
     }catch(e){finish(e)}
   });
 }
 const text=v=>String(v??'').slice(0,50000);
 const label=v=>text(v).slice(0,160);
 const col=v=>/^#[0-9a-fA-F]{6}$/.test(v)?v:'#387e7e';
 const num=(v,def=0)=>Number.isFinite(v)?Math.max(-8192,Math.min(8192,v)):def;
 function draw(d){
   const canvas=E('canvas'),chart=d.type==='chart';
   canvas.width=Math.max(1,Math.min(1200,num(d.width,640)));
   canvas.height=Math.max(1,Math.min(1000,num(d.height,300)));
   canvas.style.width='100%';canvas.style.height='auto';
   canvas.setAttribute('aria-label',label(d.label)||d.type);
   const ctx=canvas.getContext('2d');
   if(chart){
     fail(Array.isArray(d.values)&&d.values.length<=2000&&d.values.every(Number.isFinite),'Chart needs a list of numbers.');
     const lo=Math.min(0,...d.values),hi=Math.max(1,...d.values),step=canvas.width/Math.max(1,d.values.length);
     ctx.fillStyle=col(d.color);
     d.values.forEach((v,i)=>ctx.fillRect(i*step,(hi-v)*canvas.height/(hi-lo),Math.max(.5,step*.85),v*canvas.height/(hi-lo)));
   }else{
     fail(Array.isArray(d.shapes)&&d.shapes.length<=3000,'A drawing takes up to 3,000 shapes.');
     for(const s of d.shapes){
       const x=num(s.x),y=num(s.y);
       ctx.strokeStyle=ctx.fillStyle=col(s.color);
       if(s.type==='rect')ctx.fillRect(x,y,num(s.w),num(s.h));
       else if(s.type==='circle'){ctx.beginPath();ctx.arc(x,y,Math.abs(num(s.r)),0,Math.PI*2);ctx.fill()}
       else if(s.type==='line'){ctx.beginPath();ctx.lineWidth=Math.max(1,num(s.width,2));ctx.moveTo(x,y);ctx.lineTo(num(s.x2),num(s.y2));ctx.stroke()}
       else if(s.type==='text'){ctx.font=Math.max(5,Math.min(128,num(s.size,18)))+'px sans-serif';ctx.fillText(label(s.text),x,y)}
       else throw Error('Unknown drawing shape.');
     }
   }
   return canvas;
 }
 function enableDrawingInput(canvas,send){
   let active=null,points=[];
   canvas.style.touchAction='none';
   function addPoint(event){
     const bounds=canvas.getBoundingClientRect();
     if(!bounds.width||!bounds.height)return;
     const x=Math.max(0,Math.min(canvas.width-1,Math.floor((event.clientX-bounds.left)*canvas.width/bounds.width)));
     const y=Math.max(0,Math.min(canvas.height-1,Math.floor((event.clientY-bounds.top)*canvas.height/bounds.height)));
     const previous=points[points.length-1];
     if(previous&&previous.x===x&&previous.y===y)return;
     if(points.length===128)points=points.filter((_,index)=>index%2===0);
     points.push({x,y});
   }
   canvas.onpointerdown=event=>{
     if(active!==null||!event.isPrimary||event.button!==0)return;
     active=event.pointerId;points=[];addPoint(event);
     try{canvas.setPointerCapture(active)}catch{}
   };
   canvas.onpointermove=event=>{
     if(event.pointerId===active)addPoint(event);
   };
   canvas.onpointercancel=canvas.onlostpointercapture=event=>{
     if(event.pointerId===active){active=null;points=[]}
   };
   canvas.onpointerup=event=>{
     if(event.pointerId!==active)return;
     addPoint(event);active=null;
     const stroke=points;points=[];
     if(stroke.length)send({...stroke[stroke.length-1],points:stroke});
   };
 }
 function render(view,preview,dispatch){
   const wrap=E('div'),inputs=new Map();
   let left=600;
   function fieldsNow(){return Object.fromEntries(Array.from(inputs,([k,el])=>[k,el.type==='checkbox'?el.checked:el.type==='number'?Number(el.value):el.value]))}
   function node(d,depth=0){
     fail(--left>=0&&depth<=12,'Break the view into pages.');
     if(['string','number'].includes(typeof d))d={type:'text',text:d};
     fail(object(d));const kind=d.type,key=d.id;
     function send(value){dispatch({id:key,value,fields:fieldsNow()})}
     if(kind==='row'||kind==='group'){
       const div=E('div');Object.assign(div.style,{display:'flex',gap:'8px',flexWrap:'wrap',flexDirection:kind==='row'?'row':'column',minWidth:'0'});
       fail(Array.isArray(d.children));
       for(const item of d.children)div.append(node(item,depth+1));
       return div;
     }
     if(kind==='heading'||kind==='text'){
       const p=E(kind==='text'?'div':'strong',text(d.text));p.style.whiteSpace='pre-wrap';p.style.overflowWrap='anywhere';
       if(d.color)p.style.color=col(d.color);
       return p;
     }
     if(kind==='drawing'||kind==='chart'){
       const canvas=draw(d);
       if(kind==='drawing'&&key!==undefined){
         fail(typeof key==='string'&&key.length>0&&key.length<=100&&!(key in {}),'A touch drawing needs a valid id.');
         enableDrawingInput(canvas,send);
       }
       return canvas;
     }
     if(kind==='table'){
       const box=E('div'),table=E('table');box.style.overflowX='auto';box.append(table);
       fail(Array.isArray(d.rows));for(const cells of d.rows){
         const row=E('tr');table.append(row);fail(Array.isArray(cells)&&cells.length<=50);
         for(const value of cells){fail(--left>=0,'Table too large.');const c=E('td',text(value));c.style.padding='5px';row.append(c)}
       }
       return box;
     }
     if(kind==='native'){
       fail(ident(key)&&object(d.request)&&typeof d.request.op==='string'&&d.request.op!=='page','Invalid Android operation.');
       const btn=E('button',label(d.label)||key);btn.type='button';btn.disabled=preview;
       btn.onclick=()=>dispatch({id:key,fields:fieldsNow()},d);
       return btn;
     }
     if(kind==='device'){
       fail(own(device,d.action)&&ident(key),'Unknown phone action.');
       if(d.action==='scanFolder')FolderCards.validate({type:'files',glob:d.glob??'*'});
       const btn=E('button',device[d.action]+(d.label?' · '+label(d.label):''));btn.type='button';btn.disabled=preview;
       btn.onclick=()=>dispatch({id:key,fields:fieldsNow()},d);
       return btn;
     }
     if(kind==='action'){
       const a=cfg.actions[d.action];fail(own(cfg.actions,d.action)&&a,'Unknown app action.');
       const args=d.args||{},spec=a.args||{};
       fail(object(args)&&Object.keys(args).every(k=>own(spec,k))&&Object.entries(spec).every(([k,v])=>conforms(args[k],v)),'Check app action values.');
       const btn=E('button',(d.label?label(d.label)+' · ':'')+a.label);btn.disabled=preview;btn.type='button';
       btn.onclick=safe(()=>a.run(args));return btn;
     }
     if(kind==='change'){
       fail(object(d.change));
       const btn=E('button','Review · '+(label(d.label)||'Apply change'));btn.disabled=preview;btn.type='button';
       btn.onclick=safe(()=>{open();propose(cloneJSON(d.change),'Local plugin')});
       return btn;
     }
     fail(typeof key==='string'&&key.length>0&&key.length<=100&&!(key in {}),'Each field or button needs an id.');
     if(kind==='button'){const btn=E('button',label(d.label)||key);btn.type='button';btn.disabled=!!d.disabled;btn.onclick=()=>send(d.value??true);return btn}
     fail(['input','number','check','note','select'].includes(kind)&&!inputs.has(key),'Unknown or duplicate field '+key);
     const box=E('label'),el=E(kind==='note'?'textarea':kind==='select'?'select':'input');
     box.append(E('span',label(d.label)||key),el);inputs.set(key,el);
     if(kind==='select'){fail(Array.isArray(d.options)&&d.options.length<=300);for(const value of d.options)el.add(new Option(label(value),String(value)))}
     if(kind==='check'){el.type='checkbox';el.checked=!!d.value}
     else{
       if(kind==='number'){el.type='number';el.step='any'}
       else if(kind==='input')el.type='text';
       el.value=text(d.value);el.style.width='100%';
     }
     // Wait for a deliberate button press on forms. This keeps typing stable.
     if(d.live===true||['check','select'].includes(kind))el.onchange=()=>send(fieldsNow()[key]);
     return box;
   }
   Object.assign(wrap.style,{display:'grid',gap:'10px',minWidth:'0',gridTemplateColumns:'minmax(0,1fr)'});
   for(const d of view)wrap.append(node(d));
   return wrap;
 }
 function bind(container,b,preview,read,write){
   let last,seq=0,waiting=null;
   const screen=E('div'),note=E('small','Starting tool…');note.setAttribute('role','status');container.append(screen,note);
   function scanFolder(event, control) {
     const host = window.FolderStream;
     if (preview || !host || typeof host.pickForTool !== 'function') {
       note.textContent = 'Open the installed tool in an updated Android app to choose a folder.';
       return;
     }

     const token = id();
     waiting = token;
     const serial = ++seq;
     let state = restore(b, read());
     let count = 0;
     let queue = Promise.resolve();
     const cancel = B('Cancel scan', () => close('Folder scan cancelled.'));
     const observer = new MutationObserver(() => {
       if (!container.isConnected) close('');
     });
     function close(message) {
       if (waiting !== token) return;
       waiting = null;
       window.removeEventListener('folder-result', receive);
       observer.disconnect();
       cancel.remove();
       note.textContent = message;
       try { host.cancel(token); } catch {}
     }
     async function consume(detail) {
       if (waiting !== token) return;
       if (serial !== seq || !container.isConnected) { close(''); return; }
       const files = detail.files || [];
       const value = {phase:detail.type, files, skipped:detail.skipped || 0};
       const out = await run(b, state, {...event, value});
       if (waiting !== token || serial !== seq || !container.isConnected) { close(''); return; }
       state = out.state;
       count += files.length;
       if (detail.type === 'done') {
         const result = render(out.view, false, invoke);
         close('');
         last = JSON.stringify(state);
         write(state);
         if (serial === seq) screen.replaceChildren(result);
       } else {
         note.textContent = 'Scanning folder · ' + count + ' matching files';
         if (detail.type === 'batch') host.acknowledgeBatch(token);
       }
     }
     function receive({detail}) {
       if (waiting !== token || detail?.id !== token) return;
       if (detail.type === 'cancelled') { close('Folder scan cancelled.'); return; }
       if (detail.type === 'error') { close(detail.message || 'Could not read this folder.'); return; }
       if (!['start', 'batch', 'done'].includes(detail.type)) return;
       queue = queue.then(() => consume(detail)).catch(error => close('Folder scan stopped. ' + label(error.message)));
     }
     container.append(cancel);
     note.textContent = 'Choose a folder in Android Files.';
     observer.observe(document.body, {childList:true, subtree:true});
     window.addEventListener('folder-result', receive);
     try { host.pickForTool(token, control.glob ?? '*'); }
     catch { close('Could not open the folder picker.'); }
   }
   // Apply each tap to the state committed by its predecessor.
   let nextEvent=Promise.resolve();
   function invoke(event,d){
     if(!container.isConnected||waiting)return;
     nextEvent=nextEvent.then(()=>{
       if(container.isConnected&&!waiting)return dispatchEvent(event,d);
     }).catch(error=>{
       if(container.isConnected)note.textContent='Tool stopped. '+text(error.message).slice(0,180);
     });
   }
   function dispatchEvent(event,d){
     if(d?.type==='native'){
       if(preview)return;
       waiting=id();
       note.textContent='Waiting for Android…';
       return FeaturePages.request(d.request).then(result=>{
         if(container.isConnected)return evaluate({...event,value:{ok:result.ok,value:result.value,error:result.error}});
       }).catch(error=>{if(container.isConnected)note.textContent=String(error.message||error)})
         .finally(()=>{waiting=null});
     }
     if(d?.action==='scanFolder'){scanFolder(event,d);return}
     if(d){
       if(preview||!window.DeviceTools){note.textContent='Install and open the tool on Android to use this action.';return}
       const token=id();
       const done=({detail})=>{
         if(!detail||detail.token!==token)return;
         clearTimeout(timer);window.removeEventListener('tool-result',done);waiting=null;
         if(!container.isConnected)return;
         if(detail.error){note.textContent=text(detail.error);return}
         invoke({...event,value:detail.value});
       };
       const timer=setTimeout(()=>done({detail:{token,error:'Request timed out. Try again.'}}),180000);
       waiting=token;window.addEventListener('tool-result',done);
       note.textContent='Waiting for Android…';
       try{window.DeviceTools.request(token,d.action,String(d.text??''),label(d.name))}
       catch{done({detail:{token,error:'Phone action unavailable.'}})}
       return;
     }
     return evaluate(event);
   }
   async function evaluate(event){
     const serial=++seq, before=read();
     last=JSON.stringify(before);
     try{
       const out=await run(b,before,event);
       if(serial!==seq||!container.isConnected)return;
       const result=render(out.view,preview,invoke);
       if(event.id){
         last=JSON.stringify(out.state);write(out.state);
         if(serial!==seq)return;
       }
       screen.replaceChildren(result);note.textContent='';
     }catch(e){
       if(serial===seq)note.textContent='Tool stopped. '+text(e.message).slice(0,180)+' Edit it or use Undo.';
     }
   }
   return ()=>{if(last!==JSON.stringify(read()))evaluate({id:'',value:null,fields:{}})};
 }
 function guard(fn){
   const tool=draft,buttons=tool?.blocks?.filter(b=>b.type==='plugin')||[];
   const pages=tool?.blocks?.filter(b=>b.type==='page')||[];
   if(!buttons.length&&!pages.length)return fn();
   const who=selected,entry=editing,previous=items;
   tell('Checking the new tool…');
   const old=items.find(i=>i.id===entry);
   const data=old?.states?.[scopeOf(tool)];
   Promise.all([FeaturePages.preflight(pages),...buttons.map(async b=>{
     const out=await run(b,restore(b,data?.[b.key]),{id:'',fields:{},value:null});
     render(out.view,true,()=>{});
   })]).then(()=>{
     if(dialog?.open&&draft===tool&&items===previous&&selected===who&&!pending&&editing===entry)fn();
   }).catch(err=>{
     if(dialog?.open&&draft===tool)tell('No changes made. '+text(err.message).slice(0,180)+' Revise and try again.');
   });
 }
 return {bind,validateBlock,restore,guard};
})();

function validateSurface(rules){
  check(Array.isArray(rules)&&rules.length<=40,'Use up to 40 interface changes.');
  for(const rule of rules){
    fields(rule,'kind selector set');
    check(object(rule.set)&&Object.keys(rule.set).length>0,'Choose properties to change.');
    if(rule.kind==='native'){
      fields(rule.selector,'id type path text description activity');
      check(Object.values(rule.selector).length>0&&Object.values(rule.selector).every(v=>string(v,256)),'Choose a native view selector.');
      fields(rule.set,'text description visible enabled textColor textSizeSp alpha paddingDp');
    }else if(rule.kind==='dom'){
      check(string(rule.selector,256),'Choose a CSS selector.');
      fields(rule.set,'text description style');
    }else throw Error('Unknown app surface.');
  }
}
function syncSurface(all){
  const values=all.filter(i=>i.enabled&&i.tool.surface?.length).map(i=>({id:i.id,rules:i.tool.surface}));
  const bridge=window.NativeCapabilities;
  if(!bridge||typeof bridge.setSurfaceRules!=='function'){check(!values.length,'This app cannot update its interface.');return}
  check(bridge.setSurfaceRules(JSON.stringify(values))===true,'Android could not apply these interface changes.');
}

function validate(t){
  fields(t,'place title blocks options accent columns surface');
  if(t.surface!==undefined)validateSurface(t.surface);
  check(string(t.title,60)&&string(t.place)&&own(cfg.places,t.place),'Use a title and a supported screen.');
  if(t.accent!=null)check(color(t.accent),'Use a #RRGGBB accent.');
  if(t.columns!=null)check([1,2].includes(t.columns));
  if(t.options!=null){
    check(object(t.options));
    for(const [k,v] of Object.entries(t.options))
      check(own(cfg.options,k)&&conforms(v,cfg.options[k]),'Unsupported setting or value for “'+k.slice(0,36)+'”.');
  }
  if(t.blocks===undefined)t.blocks=[];
  check(Array.isArray(t.blocks)&&t.blocks.length<=32&&(t.blocks.length||t.surface?.length||Object.keys(t.options||{}).length),'Add settings or 1–32 blocks.');
  const keys=new Set(),stateKeys=new Set(),refs=new Set(Object.keys(cfg.metrics));
  for(const b of t.blocks){
    check(object(b));
    if(inputs.includes(b.type)){
      check(typeof b.key==='string'&&/^[a-z][a-zA-Z0-9_]{0,31}$/.test(b.key)&&!(b.key in {})&&!keys.has(b.key)&&!refs.has(b.key),'Each input needs a unique key distinct from metrics.');
      keys.add(b.key);
      if(numeric(b)){stateKeys.add(b.key);refs.add(b.key)}
    }
  }
  let budget=500;
  function expr(e,depth=0){
    check(--budget>=0&&depth<=12,'That formula is too complex.');
    if(number(e)||refs.has(e))return;
    check(Array.isArray(e)&&typeof e[0]==='string'&&own(ops,e[0])&&ops[e[0]].length===e.length-1,'Unknown variable or invalid formula.');
    for(let i=1;i<e.length;i++)expr(e[i],depth+1);
  }
  for(const b of t.blocks){
    if(b.type==='page'){
      check(!keys.has(b.key)&&!refs.has(b.key),'Choose a unique page key.');
      FeaturePages.valid(b);keys.add(b.key);continue;
    }
    if(b.type==='plugin'){
      check(!keys.has(b.key)&&!refs.has(b.key),'Choose a unique plugin key.');
      Plugins.validateBlock(b);keys.add(b.key);continue;
    }
    if(b.type==='files'){FolderCards.validate(b);continue}
    if(b.type==='program'){
      check(!keys.has(b.key)&&!refs.has(b.key),'Choose a unique program key.');
      Mini.validate(b);keys.add(b.key);continue;
    }
    const extras={
      text:'text',heading:'text',value:'label unit expr',meter:'label expr max',
      number:'label key start',stepper:'label key start step',slider:'label key start min max step',
      check:'label key start',button:'label action args set',note:'label key',list:'label key',pixel:'label rows palette'
    };
    check(own(extras,b.type)&&typeof b.type==='string','Unsupported type of control.');
    fields(b,'type when wide '+extras[b.type]);
    if(b.when!==undefined)expr(b.when);
    if(b.wide!==undefined)check(typeof b.wide==='boolean');
    if(['text','heading'].includes(b.type))check(string(b.text,480),'Provide the text to show.');
    else check(string(b.label,90),'A control needs a label.');
    if(b.unit!==undefined)check(string(b.unit,24));
    if(b.type==='value'||b.type==='meter')expr(b.expr);
    if(b.type==='meter')expr(b.max);
    if(numeric(b)){
      if(b.start===undefined)b.start=b.type==='slider'?b.min:0;
      if(b.type==='check'&&typeof b.start==='boolean')b.start=+b.start;
      check(number(b.start));
      if(b.step!==undefined)check(number(b.step)&&b.step>0);
      if(b.type==='slider')check(number(b.min)&&number(b.max)&&b.min<b.max&&b.start>=b.min&&b.start<=b.max);
    }
    if(b.type==='button'){
      if(b.action!==undefined){
        check(!b.set&&string(b.action)&&own(cfg.actions,b.action),'Choose an available app action.');
        const spec=cfg.actions[b.action].args||{};
        b.args=b.args||{};
        check(object(b.args)&&Object.keys(b.args).every(k=>own(spec,k)),'Unknown action argument.');
        for(const [k,s] of Object.entries(spec)){
          if(object(s)&&typeof b.args[k]!=='number')expr(b.args[k]);
          else check(conforms(b.args[k],s),'Check the value of '+k+'.');
        }
      }else{
        check(!b.args&&object(b.set)&&Object.keys(b.set).length,'A button needs an action or variables to set.');
        for(const [k,v] of Object.entries(b.set)){check(stateKeys.has(k),'Only a local input can be updated.');expr(v)}
      }
    }
    if(b.type==='pixel'){
      check(Array.isArray(b.palette)&&b.palette.length>=1&&b.palette.length<=10&&b.palette.every(color));
      check(Array.isArray(b.rows)&&b.rows.length>=1&&b.rows.length<=48&&b.rows.every(s=>string(s,48)&&s.length===b.rows[0].length&&Array.from(s).every(v=>v==='.'||(/[0-9]/.test(v)&&+v<b.palette.length))),'Use equal width pixel rows, digits from the palette, and dots for transparent pixels.');
    }
  }
  check(JSON.stringify(t).length<=64000,'Make a smaller snippet.');
  return t;
}
function calc(e,v){
  if(number(e))return e;
  if(typeof e==='string')return bounded(v[e]);
  return bounded(ops[e[0]](...e.slice(1).map(x=>calc(x,v))));
}
function clean(b,x){
  if(b.type==='list')return Array.isArray(x)?x.filter(z=>object(z)&&string(z.text,140)&&typeof z.done==='boolean').slice(0,100).map(({text,done})=>({text,done})):[];
  if(b.type==='note')return typeof x==='string'?x.slice(0,2000):'';
  if(!number(x))return b.start;
  return b.type==='check'?+!!x:b.type==='slider'?Math.min(b.max,Math.max(b.min,x)):x;
}
function stateOf(tool,data){
  const v={};
  for(const b of tool.blocks)if(b.type==='plugin')v[b.key]=Plugins.restore(b,data?.[b.key]);
  for(const b of tool.blocks)if(b.type==='program')v[b.key]=Mini.restore(b,data?.[b.key]);
  for(const b of tool.blocks)if(inputs.includes(b.type))v[b.key]=clean(b,data?.[b.key]);
  return v;
}
function decode(raw){
  check(typeof raw==='string'&&bytes(raw)<=1450000,'Choose a snippet bundle under 1.45 MB.');
  const p=JSON.parse(raw);
  check(p?.format==='agent-snippets'&&p.version===1&&p.app===cfg.name&&Array.isArray(p.items),'Choose an exported '+cfg.name+' snippets file.');
  check(p.items.length<=150,'This version supports 150 snippets.');
  const seen=new Set();
  return p.items.map(i=>{
    fields(i,'id enabled tool states');
    check(typeof i.id==='string'&&/^[a-f0-9]{32}$/.test(i.id)&&!seen.has(i.id)&&typeof i.enabled==='boolean'&&object(i.states),'Invalid or repeated snippet.');
    seen.add(i.id);
    const tool=validate(i.tool),states={};
    for(const [k,v] of Object.entries(i.states)){
      check(k.startsWith('@')&&k.length<260&&object(v),'Unrecognized saved value.');
      states[k]=stateOf(tool,v);
    }
    return {id:i.id,enabled:i.enabled,tool,states};
  });
}
function pack(all){return JSON.stringify({format:'agent-snippets',version:1,app:cfg.name,items:all})}
function merged(all){
  const values={};
  for(const i of all)if(i.enabled&&i.tool.options)cfg.merge?cfg.merge(values,i.tool.options):Object.assign(values,i.tool.options);
  return values;
}
// Keep the previous bundle in the original undo slot for older installations.
// Extra snapshots are device-local, bounded and excluded from prompts and exports.
let versions=[];
function loadVersions(){
  try{
    const old=localStorage.getItem(key+'.undo');
    if(old){
      undo=decode(old);
      versions=[{at:0,saved:undo}];
    }
    const raw=localStorage.getItem(key+'.versions');
    if(!raw||bytes(raw)>900000)return;
    const data=JSON.parse(raw);
    if(!Array.isArray(data?.older))return;
    if(undo&&Number.isSafeInteger(data.at))versions[0].at=data.at;
    for(const v of data.older.slice(0,9)){
      try{
        if(Number.isSafeInteger(v.at))versions.push({at:v.at,saved:decode(JSON.stringify(v.bundle))});
      }catch{} // A bad snapshot cannot make other versions inaccessible.
    }
  }catch{} // A legacy undo point can still be used without the archive.
}
function checkpoint(previous){
  undo=previous;
  versions.unshift({at:Date.now(),saved:previous});
  const archive={at:versions[0].at,older:[]};
  let remaining=899900;
  for(const v of versions.slice(1,10)){
    const raw=pack(v.saved);
    remaining-=bytes(raw)+50;
    if(remaining<0)break;
    archive.older.push({at:v.at,bundle:JSON.parse(raw)});
  }
  // If the phone is low on storage, retain the newest versions that fit.
  for(;;){
    try{
      localStorage.setItem(key+'.versions',JSON.stringify(archive));
      break;
    }catch{
      if(!archive.older.length){
        try{localStorage.removeItem(key+'.versions')}catch{}
        break;
      }
      archive.older.pop();
    }
  }
  versions.length=1+archive.older.length;
}
function showVersions(){
  const box=$('versions');
  box.hidden=!versions.length;
  box.replaceChildren(E('summary','Version history ('+versions.length+')'));
  if(box.hidden)return;
  box.append(E('p','Up to 10 previous snippet sets and their saved values are kept on this device. Restore replaces the whole set. You can undo it.'));
  versions.forEach(({at,saved},n)=>{
    const row=E('div',null,'ws-entry'),line=E('div',null,'ws-line');
    const label=at?new Date(at).toLocaleString():'Previous version';
    const names=saved.slice(0,4).map(i=>i.tool.title+(i.enabled?'':' (off)')).join(' · ');
    const restore=B('Restore',safe(()=>{
      if(pending==='extend')return;
      const restored=decode(pack(saved));
      clearProposal();importing=restored;
      $('restore').hidden=false;
      $('restore').scrollIntoView({block:'nearest'});
      $('import-note').textContent='Restore '+label+'? This replaces your current snippets and their saved values with '+saved.length+' from this version. '+names;
    }));
    restore.setAttribute('aria-label','Restore version '+(n+1)+' · '+label);
    line.append(E('small',label),restore);
    row.append(line,E('p',saved.length?(names+(saved.length>4?' …':'')):'No snippets'));
    box.append(row);
  });
  const clear=B('Clear history',()=>{
    if(pending==='extend')return;
    const confirm=E('div',null,'ws-line');
    confirm.append(E('small','Remove all previous versions and Undo? Current snippets stay.'),
      B('Clear',safe(()=>{
        if(pending==='extend')return;
        localStorage.removeItem(key+'.versions');
        localStorage.removeItem(key+'.undo');
        versions=[];undo=null;importing=null;manage();tell('Version history cleared.');
      })),B('Cancel',()=>confirm.replaceWith(clear)));
    clear.replaceWith(confirm);
  },'ws-link');
  box.append(clear);
}
function transact(next,history=true){
  check(!loadProblem,'Resolve the stored bundle first.');
  const raw=pack(next);
  check(next.length<=150&&bytes(raw)<=1450000,'Out of snippet space. Export and remove unused snippets first.');
  const old=pack(items);
  let previousUndo;
  if(history)try{
    previousUndo=localStorage.getItem(key+'.undo');
    localStorage.setItem(key+'.undo',old);
  }catch{throw Error('No room to save an undo point. Clear history or free up space.')}
  try{
    localStorage.setItem(key,raw);
    check(localStorage.getItem(key)===raw);
    if(history)syncSurface(next);
    if(history&&cfg.apply)check(cfg.apply(merged(next))!==false,'This app could not save the new settings.');
  }catch(e){
    try{localStorage.setItem(key,old);if(history)syncSurface(items);if(cfg.apply)cfg.apply(merged(items))}catch{}
    if(history)try{
      if(previousUndo==null)localStorage.removeItem(key+'.undo');
      else localStorage.setItem(key+'.undo',previousUndo);
    }catch{}
    throw Error('Could not verify this change on the forecast screen. Check storage or try a smaller change.');
  }
  if(history)checkpoint(items);
  items=next;
}
function E(tag,text,cl){
  const el=document.createElement(tag);
  if(text!=null)el.textContent=text;
  if(cl)el.className=cl;
  return el;
}
function B(text,fn,cl=''){
  const b=E('button',text,cl);b.type='button';b.onclick=fn;return b;
}
function safe(f){return (...args)=>{try{return f(...args)}catch(err){showError(err)}}}
function showError(err){tell(err instanceof SyntaxError?'Check the JSON formatting.':err.message||'Unable to apply that snippet.')}
function scopeOf(t){return '@'+String(cfg.scope?.(t.place)||'').slice(0,250)}
function dataFor(i){return stateOf(i.tool,i.states[scopeOf(i.tool)])}
function card(item,preview=false){
  const t=item.tool,card=E('div',null,'ws-card'),title=E('div',null,'ws-title');
  const grid=E('div',null,'ws-grid'+(t.columns===2?' ws-two':''));
  if(t.accent)card.style.setProperty('--ws-accent',t.accent);
  title.append(E('strong',t.title));
  if(!preview)title.append(B('Edit',()=>open(item.id),'ws-link'));
  const error=E('div','','ws-message');
  card.append(title,grid,error);
  let state=dataFor(item);
  const updates=[];
  function update(){
    let m={};try{m=cfg.read()}catch{}
    const v={...m,...state};
    for(const run of updates)run(v);
  }
  function save(keys){
    try{
      state=stateOf(t,{...state,...keys});
      if(!preview){
        const index=items.findIndex(o=>o.id===item.id);
        check(index>=0,'This snippet was removed.');
        const next=items.slice(),i=next[index];
        next[index]={...i,states:{...i.states,[scopeOf(t)]:state}};
        transact(next,false);
      }
      error.textContent='';
    }catch(err){error.textContent=err.message;state=dataFor(items.find(i=>i.id===item.id)||item)}
    update();
  }
  const sub=(text,v)=>text.replace(/\{([a-z]\w*)\}/g,(s,k)=>own(v,k)&&number(v[k])?fmt(v[k]):s);
  for(const b of t.blocks){
    const row=E('div',null,'ws-field ws-'+b.type+(b.wide?' ws-wide':'')),k=b.key;
    grid.append(row);
    if(b.type==='page'){FeaturePages.mount(row,b,item,preview);continue}
    if(b.type==='plugin'){
      row.classList.add('ws-wide');
      updates.push(Plugins.bind(row,b,preview,()=>state[k],value=>save({[k]:value})));continue;
    }
    if(b.type==='files'){FolderCards.mount(row,b,preview);continue}
    if(b.type==='program'){
      row.classList.add('ws-wide');
      updates.push(Mini.bind(row,b,()=>state[k],()=>cfg.read(),value=>save({[k]:value})));
      continue;
    }
    if(b.when!==undefined)updates.push(v=>row.hidden=!calc(b.when,v));
    const label=E('span',b.label);
    if(b.label)updates.push(v=>label.textContent=sub(b.label,v));
    const out=E('output');
    if(b.type==='value'){
      row.append(label,out);
      updates.push(v=>out.textContent=fmt(calc(b.expr,v))+(b.unit?' '+b.unit:''));
    }else if(b.type==='text'||b.type==='heading'){
      updates.push(v=>row.textContent=sub(b.text,v));
    }else if(b.type==='pixel'){
      const c=E('canvas');c.width=b.rows[0].length;c.height=b.rows.length;
      c.setAttribute('aria-label',b.label);c.setAttribute('role','img');
      const ctx=c.getContext('2d');
      b.rows.forEach((r,y)=>Array.from(r,(n,x)=>{if(n!=='.'){ctx.fillStyle=b.palette[+n];ctx.fillRect(x,y,1,1)}}));
      row.append(c);
    }else if(b.type==='meter'){
      const m=E('progress');m.setAttribute('aria-label',b.label);
      row.append(label,out,m);
      updates.push(v=>{
        const n=calc(b.expr,v),max=calc(b.max,v);m.max=max>0?max:1;m.value=Math.max(0,n);
        out.textContent=fmt(n)+' / '+fmt(max);
      });
    }else if(b.type==='stepper'){
      const change=d=>save({[k]:state[k]+d*(b.step||1)});
      const minus=B('−',()=>change(-1)),plus=B('+',()=>change(1));
      minus.setAttribute('aria-label','Decrease '+b.label);plus.setAttribute('aria-label','Increase '+b.label);
      const controls=E('div',null,'ws-step');controls.append(minus,out,plus);
      row.append(label,controls);updates.push(()=>out.textContent=fmt(state[k]));
    }else if(b.type==='list'){
      const box=E('div'),input=E('input');input.maxLength=140;input.placeholder='New item';input.setAttribute('aria-label',b.label);
      function change(rows){save({[k]:rows});draw()}
      function add(){
        if(state[k].length>=100){error.textContent='Up to 100 items.';return}
        if(input.value.trim()){change([...state[k],{text:input.value.trim(),done:false}]);input.value=''}
      }
      input.onkeydown=e=>{if(e.key==='Enter'&&!e.isComposing){e.preventDefault();add()}};
      function draw(){
        box.replaceChildren();
        state[k].forEach((r,j)=>{
          const line=E('div',null,'ws-line'),cb=E('input');cb.type='checkbox';cb.checked=r.done;
          cb.setAttribute('aria-label',r.text);cb.onchange=()=>change(state[k].map((q,l)=>l===j?{...q,done:cb.checked}:q));
          line.append(cb,E(r.done?'s':'span',r.text),B('Remove',()=>change(state[k].filter((_,l)=>l!==j)),'ws-link'));
          box.append(line);
        });
      }
      const line=E('div',null,'ws-line');line.append(input,B('Add',add));row.append(label,box,line);draw();
    }else if(inputs.includes(b.type)){
      const input=E(b.type==='note'?'textarea':'input');input.setAttribute('aria-label',b.label);
      if(b.type==='check')input.type='checkbox';
      else if(b.type==='note'){input.rows=3;input.maxLength=2000}
      else if(b.type==='slider'){input.type='range';input.min=b.min;input.max=b.max;input.step=b.step||1}
      else{input.type='number';input.step='any';input.inputMode='decimal'}
      updates.push(()=>{
        if(b.type==='check')input.checked=!!state[k];
        else if(document.activeElement!==input||b.type==='slider')input.value=state[k];
        if(b.type==='slider')out.textContent=fmt(state[k]);
      });
      input.oninput=()=>{
        if(b.type==='number'&&!number(input.valueAsNumber))return;
        save({[k]:b.type==='check'?+input.checked:b.type==='note'?input.value:+input.value});
      };
      if(b.type==='number')input.onblur=()=>input.value=state[k];
      if(b.type==='check'){const l=E('label');l.append(input,label);row.append(l)}
      else if(b.type==='slider')row.append(label,out,input);
      else row.append(label,input);
    }else if(b.type==='button'){
      const btn=B('',()=>{
        try{
          const v={...cfg.read(),...state};
          if(b.set){
            const patch={};for(const [k,e] of Object.entries(b.set))patch[k]=calc(e,v);
            save(patch);
          }else{
            const a=cfg.actions[b.action],args={};
            for(const [k,s] of Object.entries(a.args||{})){
              args[k]=object(s)?calc(b.args[k],v):b.args[k];
              check(conforms(args[k],s),'Check the value of '+k+'.');
            }
            a.run(args);
          }
        }catch(err){error.textContent=err.message||'Try again.'}
      });
      btn.append(label);btn.disabled=preview&&!!b.action;
      row.append(btn);
    }
  }
  update();return card;
}
const theme={paper:'color',ink:'color',green:'color',muted:'color',background:'color',header:'color',navigation:'color',
  font:['serif','sans-serif','monospace'],textSize:{min:12,max:22},corners:{min:0,max:24}};
const regions=['welcome','stats','household','ventures','tasks'];
const names=s=>s[0].toUpperCase()+s.slice(1);
function styleConfig(){
  if(!(family||loom))return;
  cfg.options={...theme};
  if(family){
    Object.assign(cfg.options,{light:'color',pale:'color',wood:'color',heroHeight:{min:72,max:320},showHearts:[true,false]});
    for(const r of regions){cfg.options['show'+names(r)]=[true,false];cfg.options['order'+names(r)]={min:0,max:10}}
  }else Object.assign(cfg.options,{mint:'color',blue:'color',canvas:'color',showCounter:[true,false],showTutorial:[true,false],canvasPercent:{min:25,max:68}});
  const tabs=family?['Home','Ideas','Family','Messages','About']:['Design','Draw','Weave','Inspect','Export'];
  for(const t of tabs)cfg.options['orderTab'+t]={min:0,max:10};

}
const styles=new Map();
function restyle(){
  if(!(family||loom))return;
  for(const [el,original] of styles)for(const [prop,value] of original)el.style.setProperty(prop,value);
  styles.clear();
  const opt=merged(items);
  if(!Object.keys(opt).length&&!family)return;
  function put(sel,prop,value){
    if(value===undefined)return;
    for(const el of document.querySelectorAll(sel)){
      if(!styles.has(el))styles.set(el,new Map());
      const prev=styles.get(el);
      if(!prev.has(prop))prev.set(prop,el.style.getPropertyValue(prop));
      el.style.setProperty(prop,value);
    }
  }
  for(const k of ['ink','paper','green','muted','pale','wood','light','blue','mint'])put('html','--'+k,opt[k]);
  put('body','background-color',opt.background);put('header','background-color',opt.header);put('nav','background-color',opt.navigation);
  const root=family?'#main':'#panel';
  put(root,'font-family',opt.font);
  if(opt.textSize)put(root+', '+root+' button, '+root+' p','font-size',opt.textSize+'px');
  if(opt.corners!==undefined)put(root+' button, '+root+' .panel','border-radius',opt.corners+'px');
  function show(sel,k){if(opt[k]===false)put(sel,'display','none')}
  if(family){
    show('[data-region="hearts"]','showHearts');
    if(opt.heroHeight)put('.hero-art','height',opt.heroHeight+'px');
    const rootEl=document.getElementById('main');
    for(const r of regions)show('[data-region="'+r+'"]','show'+names(r));
    if(rootEl.querySelector('[data-region="welcome"]')){
      const children=Array.from(rootEl.children);
      children.sort((a,b)=>(opt['order'+names(a.dataset.region||'tool')]??(a.dataset.workshop?2.5:regions.indexOf(a.dataset.region)+1))-
        (opt['order'+names(b.dataset.region||'tool')]??(b.dataset.workshop?2.5:regions.indexOf(b.dataset.region)+1)));
      if(children.some((el,i)=>el!==rootEl.children[i]))for(const el of children)rootEl.append(el);
    }
  }else{
    show('#counter','showCounter');show('#panel .hello','showTutorial');
    put('#stage','background-color',opt.canvas);
    if(opt.canvasPercent!==undefined&&window.innerWidth<740)put('#work','flex-basis',opt.canvasPercent+'vh');
  }
  document.querySelectorAll('nav button').forEach((b,i)=>{
    const t=family?names(b.dataset.tab||'tab'):b.dataset.act;
    if(Object.keys(opt).some(k=>k.startsWith('orderTab')))put('nav button:nth-child('+(i+1)+')','order',String(opt['orderTab'+t]??i+1));
  });
}
function refresh(){
  if(!cfg)return;
  for(const slot of document.querySelectorAll('[data-workshop]')){
    slot.replaceChildren();
    for(const i of items)if(i.enabled&&i.tool.place===slot.dataset.workshop&&i.tool.blocks.length){
      try{slot.append(card(i))}catch{slot.append(B('Review '+i.tool.title,()=>open(i.id)))}
    }
  }
  restyle();
}
function applyToolEdits(reply, base){
  if(!object(reply)||!own(reply,'edits'))return reply;
  fields(reply,'edits');
  check(base&&Array.isArray(base.blocks),'Choose an existing tool to edit.');
  check(Array.isArray(reply.edits)&&reply.edits.length>0&&reply.edits.length<=32,'Use 1–32 edits.');
  const updated=clone(base);
  for(const edit of reply.edits){
    check(object(edit),'Invalid tool edit.');
    if(edit.op==='appendBlock'){
      fields(edit,'op block');
      check(object(edit.block)&&updated.blocks.length<32,'Cannot add this block.');
      updated.blocks.push(edit.block);
    }else if(edit.op==='replaceBlock'){
      fields(edit,'op index block');
      check(Number.isInteger(edit.index)&&edit.index>=0&&edit.index<updated.blocks.length&&object(edit.block),'Choose a valid block to replace.');
      updated.blocks[edit.index]=edit.block;
    }else if(edit.op==='replaceHtml'){
      fields(edit,'op key before after');
      const page=updated.blocks.find(b=>b.type==='page'&&b.key===edit.key);
      check(page&&typeof edit.before==='string'&&edit.before&&typeof edit.after==='string','Missing page or source fragment.');
      const pos=page.html.indexOf(edit.before);
      check(pos>=0&&page.html.indexOf(edit.before,pos+1)===-1,'The original HTML must match exactly once.');
      page.html=page.html.slice(0,pos)+edit.after+page.html.slice(pos+edit.before.length);
    }else if(edit.op==='replaceCode'){
      fields(edit,'op key before after');
      const plugin=updated.blocks.find(b=>b.type==='plugin'&&b.key===edit.key);
      check(plugin&&typeof edit.before==='string'&&edit.before.length>0&&typeof edit.after==='string','Missing plugin or code fragment.');
      const pos=plugin.code.indexOf(edit.before);
      check(pos>=0&&plugin.code.indexOf(edit.before,pos+1)===-1,'The old code must match exactly once. The installed tool is unchanged.');
      check(plugin.code.length-edit.before.length+edit.after.length<=48000,'The revised plugin is too large.');
      plugin.code=plugin.code.slice(0,pos)+edit.after+plugin.code.slice(pos+edit.before.length);
    }else throw Error('Unsupported tool edit.');
  }
  // All normal schema checks and plugin preview checks still run before installation.
  return updated;
}

function appContracts(){
  const lines=[];
  if(cfg.options && Object.keys(cfg.options).length){
    lines.push('Persistent changes to existing app settings go in options. Include only changed keys. Array schemas list allowed values; min/max are integer bounds. Installed option schemas: '+JSON.stringify(cfg.options));
  }
  if(cfg.metrics && Object.keys(cfg.metrics).length){
    lines.push('These named metrics are evaluated locally by embedded tools; only descriptions are supplied: '+JSON.stringify(cfg.metrics));
  }
  if(typeof FolderCards!=='undefined')lines.push('The files block lists files recursively in a user-selected Android folder. Fields are label, glob, title, subtitle and action. glob matches filenames or relative paths with * and ?. Row text can use {name}, {path}, {mime}, {size} and {sizeHuman}. Its action opens the selected file in an installed Android viewer.');
  if(typeof Mini!=='undefined')lines.push('Existing tools may use a program block with key, init and view. Button set or steps updates its saved fields. A functions map declares named non-recursive formulas with params and body. Prefix arrays support scan (list, seed, body with $item/$acc) and call (function name, arguments). Preserve working program definitions when revising.');
  if(typeof cfg.guide==='string' && cfg.guide)lines.push('Installed settings and data rules: '+cfg.guide);
  if(typeof uiSpecs!=='undefined' && typeof targets!=='undefined'){
    lines.push('Use a top-level ui array for existing app controls. Each ordered rule has a target plus changed fields. Target ID map: '+JSON.stringify(targets)+'. Optional when: '+states.join(', ')+'. Text properties: title, subtitle, icon, font, bold, align. Color fields: '+colors.join(', ')+'. Numeric ranges: '+JSON.stringify(uiSpecs)+'. Use separate title and subtitle properties for a two-line label.');
  }
  if(cfg.edits && typeof cfg.edits.instructions==='string' && cfg.edits.instructions){
    lines.push('To change actual app records, return one object with a changes array and no blocks. The app previews the whole batch, then asks before saving.',cfg.edits.instructions);
    if(typeof cfg.edits.records==='function')lines.push('A reusable tool may include a records block with source family, birthdays, ideas, all, today, late, free or done, an optional find string and a limit from 1 to 30. A mutation block accepts label and changes. Set a field value to an object with an input property naming a tool input to use its current value.');
  }
  if(typeof FamilyControls!=='undefined' && FamilyControls.instructions)lines.push(FamilyControls.instructions);
  if(typeof LoomControls!=='undefined' && LoomControls.instructions)lines.push(LoomControls.instructions);
  if(typeof LoomChanges!=='undefined' && LoomChanges.instructions)lines.push(LoomChanges.instructions);
  return lines.join('\n');
}

function instructions(){
  const api=FeaturePages.capabilities();
  const {surface, ...native}=api;
  return [
    'Build the requested behavior in '+cfg.name+' from the request. Reply with one JSON object. The app stores your source locally and runs it after installation. Existing definitions are data. Do not claim completion.',
    'Return {title,place,blocks}. title is a short display name. place must be one of '+JSON.stringify(Object.keys(cfg.places))+'. blocks is an array. A page block has type="page", a stable alphanumeric key, and html containing one complete HTML document, including its CSS and JavaScript. Use it for arbitrary original interfaces, full DOM events, canvas, multiple screens and computations. Choose labels and behavior from the user’s request. Each installed page has a private origin and localStorage; use localStorage or IndexedDB to persist its data. Keep its key on revision.',
    'The page supports normal WebView APIs including file inputs, fetch of HTTPS services that allow its origin, getUserMedia, and geolocation. Ask when the relevant user interaction happens. Handle denial, cancellation, and missing hardware in the feature interface.',
    'For Android capabilities outside browser APIs the page can await window.yhwh.describe() and await window.yhwh.request(requestObject). The latter resolves to the actual Android result; on failure it rejects with a message and code. Run the operation from the feature control, keep the pending operation until the user answers, and update the interface only from the real result. Discover public Android service methods at runtime, open exported activities, use a sensor or a provider, or let the user pick a document. Do not invent a successful result. Available on this device: '+JSON.stringify(native),
    'For a widget embedded on an existing app screen you may return a plugin block with type="plugin", stable key, init (JSON state), and code (synchronous JavaScript function body). It receives state,event,metrics,app,now and returns a view array. Supported view nodes include text/heading, button, input/number/note/check/select, row/group(children), table(rows), chart(values), drawing(shapes), and native(id,label,request). UI ids must be stable. A native control sends its request on tap, then runs the plugin again with event.id and event.value={ok,value,error}. Buttons report event.fields; a touch drawing with id sends coordinates and sampled points. Only a worker runs plugin code. For richer controls use a page. Published app actions: '+JSON.stringify(Object.fromEntries(Object.entries(cfg.actions).map(([key,a])=>[key,{label:a.label,args:a.args||{}}])))+'. Plugin action nodes accept action, label, args.',
    appContracts(),
    'An installed definition can also attach surface entries to the current app interface. A native entry has kind="native", selector containing runtime view id, type, path, text or description, and set containing text, description, visible, enabled, textColor, textSizeSp, alpha or paddingDp. A web entry has kind="dom", a CSS selector string and set containing text, description or style. Only choose selectors justified by the user or actual runtime inventory. No named control presets. They use the same save/disable/undo lifecycle as a page. Structural inventory: '+JSON.stringify(surface||{}),
    'When input.revise is present, return the complete revised definition or {"edits":[...]} using appendBlock(block), replaceBlock(index,block), replaceHtml(key,before,after), or replaceCode(key,before,after). Each entry includes op. The before text must occur exactly once. Preserve working behavior and stable keys. Return {"explanation":"reason"} only when the requested outcome really is outside the capabilities or you need essential information.'
  ].join('\n');
}

const $=k=>dialog.querySelector('#ws-'+k);
function tell(message){
  $('message').textContent=message||'';
  if(message&&dialog.open)$('message').scrollIntoView({block:'nearest'});
}
function clearReceipt(){
  $('receipt').hidden=true;
  $('receipt').removeAttribute('data-result');
  $('receipt').textContent='';
}
function showReceipt(result){
  const r=JSON.parse(result),model=$('model').value;
  if(!online||!model||r.model!==model||r.matched!==true||!Number.isSafeInteger(r.completedAt)||r.completedAt<=0)throw Error();
  const details=['Live reply verified · '+model,new Date(r.completedAt).toISOString()];
  const counts=['input','output','total'].filter(k=>Number.isSafeInteger(r[k+'_tokens'])&&r[k+'_tokens']>=0)
    .map(k=>r[k+'_tokens']+' '+k);
  if(counts.length)details.push('Tokens · '+counts.join(' / '));
  if(typeof r.requestId==='string'&&/^[A-Za-z0-9_:-]{1,128}$/.test(r.requestId))details.push('Request · '+r.requestId);
  details.push('Billing source unknown. Check '+cfg.name+' under Manage usage for credit activity.');
  $('receipt').textContent=details.join('\n');
  $('receipt').dataset.result='passed';
  $('receipt').hidden=false;
  if($('account-box').open)$('receipt').scrollIntoView({block:'nearest'});
}
// Only a deliberate Apply request can install the matching model reply.
let applyNext=false,applyReply=false;
let requestedBase=null;
function confirmTool(title){
  const note=E('div',title+' saved. Undo in My snippets.');
  note.setAttribute('role','status');
  Object.assign(note.style,{position:'fixed',bottom:'16px',left:'5%',right:'5%',background:'#172e32',color:'#fff',padding:'12px',borderRadius:'12px',textAlign:'center',pointerEvents:'none',zIndex:2147483646});
  document.body.append(note);
  setTimeout(()=>note.remove(),3600);
}
// The model may surround its one JSON answer with a Markdown fence and a short
// introduction. Multiple blocks and unfinished objects have no unique answer.
function parseModelProposal(result){
  if(typeof result!=='string')throw Error('The model returned no text.');
  const raw=result.trim();
  let json=raw;
  if(!raw.startsWith('{')&&!raw.startsWith('[')){
    const bareFence=raw.match(/^```(?:json)?\s*([\s\S]*?)\s*```$/i);
    if(bareFence)json=bareFence[1];
    else{
      const lines=raw.split(/\r?\n/);
      const fences=lines.map((line,index)=>({line:line.trim(),index}))
        .filter(({line})=>line.startsWith('```'));
      if(fences.length!==2||!/^\x60{3}(?:json)?$/i.test(fences[0].line)||fences[1].line!=='```')
        throw Error('The model must return one complete JSON change.');
      const before=lines.slice(0,fences[0].index).join('\n');
      const after=lines.slice(fences[1].index+1).join('\n');
      if(/[{}\[\]]/.test(before+after))throw Error('The model returned more than one possible change.');
      json=lines.slice(fences[0].index+1,fences[1].index).join('\n');
    }
  }
  const proposal=JSON.parse(json);
  if(!object(proposal))throw Error('The model must return a JSON object describing a change.');
  return proposal;
}
function command(op,payload={}){
  if(!window.Plan||pending&&op!=='cancel')return;
  applyReply=op==='extend'&&applyNext;
  if(['checkPlan','status','login','signOut','select','textModels'].includes(op))clearReceipt();
  pending=op;
  try{
    controls();
    $('status').textContent=({checkPlan:'Checking available models and sending one test…',login:'Approve access in your browser, then return here.',extend:'Designing a change…',textModels:'Checking available models…',cancel:'Canceling…'})[op]||'Checking account…';
    window.Plan.command(op,JSON.stringify(payload));
  }catch{pending='';controls();$('status').textContent='The connection is unavailable. Try reopening this screen.'}
}
function controls(){
  const busy=!!pending;
  for(const b of dialog.querySelectorAll("#ws-install,#ws-check,#ws-discard,#ws-new,#ws-export,#ws-import,#ws-keep,#ws-replace,#ws-versions button,#ws-items button,#ws-items input,#ws-ask,#ws-json"))b.disabled=pending==='extend'||(b.dataset.edge==='1');
  $('undo').disabled=pending==='extend'||!undo;
  $('reset').disabled=pending==='extend'||!items.length;
  for(const el of dialog.querySelectorAll('[data-net]'))el.disabled=busy;
  $('cancel').hidden=!busy;
  $('login').hidden=!window.Plan||online||pending==='login';
  $('login').textContent=account?.signedIn?'Enable plan access':account?.pending?'Retry sign-in':'Continue with ChatGPT';
  $("renew").hidden=!online;$("add").hidden=!$("account").length;
  $('logout').hidden=!account?.signedIn&&!online;
  $('reload').hidden=!online;
  $('model').hidden=!online||!$('model').length;
  $('account').hidden=!$('account').length;
  $('net').hidden=!window.Plan;
  $('send').hidden=!online;
  $('test-info').hidden=!online||!$('model').value;
  $('test').textContent='Test connection · '+($('model').selectedOptions[0]?.textContent||'ChatGPT');
  if($('test-info').hidden)clearReceipt();
  $('send').disabled=busy||!$('model').value||!$('ask').value.trim();
  $('apply-chat').hidden=!online;
  $('apply-chat').disabled=$('send').disabled;
  $('account-name').textContent=online?'ChatGPT connected':window.Plan?'Connect ChatGPT':'Offline workshop';
  // Keep account and progress together in reading and keyboard order.
  const accountBox=$('account-box'), progress=$('status').parentElement;
  const anchor=online?($('app-updates')||$('source')):$('target');
  if(accountBox.nextElementSibling!==progress||progress.nextElementSibling!==anchor)
    anchor.before(accountBox,progress);
}
function receive({detail:d}){
  if(!dialog?.open||!d)return;
  if(d.type==='progress'){if(pending==='login')$('status').textContent=d.message;return}
  if(!pending||d.type!==pending)return;
  const replyingAccount=d.accounts?.[d.selected];
  const email=a=>String(a?.email||'').trim().toLowerCase();
  const differentAccount=d.type==='extend'&&
    (d.selected!==selected||!replyingAccount?.connected||!!email(account)&&email(account)!==email(replyingAccount));
  const applying=applyReply&&d.type==='extend'&&!differentAccount;
  applyReply=false;
  pending='';
  selected=d.selected??-1;
  account=d.accounts?.[selected]||null;
  online=!!account?.connected;
  cfg.connection?.(online);
  $('account').replaceChildren(...(d.accounts||[]).map((a,i)=>new Option(a.email||'Account '+(i+1),String(i))));
  $('account').value=String(selected);
  const available=d.textModels||[];
  const last=$('model').value||lastModel;
  $('model').replaceChildren(...available.map(m=>new Option(m.display||m.slug,m.slug)));
  if(available.some(m=>m.slug===last))$('model').value=last;
  $('status').textContent=[d.message,d.stage,d.reason].filter(Boolean).join(' · ');
  controls();
  const exceeded=String(d.reason||'').includes('subscription_sharing_usage_limit_exceeded');
  if(exceeded){
    $('credits').open=true;
    $('retry').hidden=d.type!=='extend'||!online;
    $('status').textContent='ChatGPT reached a plan or app limit. Check the app limit and credit settings, then retry. No changes applied.';
    if($('account-box').open)$('credits').scrollIntoView({block:'start'});
    return;
  }
  if(d.type==='usage'&&!d.message&&$('credits').open){
    $('status').textContent='After checking your settings, return here and retry when ready.';
    return;
  }
  if(d.type!=='usage'){
    $('retry').hidden=true;
    $('credits').open=false;
  }
  if(d.message)return;
  if(d.type==='checkPlan'){
    try{showReceipt(d.result)}
    catch{clearReceipt();$('status').textContent='Could not verify the test reply. Check usage before retrying.'}
    return;
  }
  if(d.type==='extend'){
    if(differentAccount){
      clearProposal();
      tell('The connected account changed. Send the request again with the intended account.');
      return;
    }
    try{
      const response=applyToolEdits(parseModelProposal(d.result),requestedBase);
      if(string(response.explanation,500)){tell(response.explanation);return}
      propose(response);
      // Family records, project edits and external actions retain their reviews.
      if(applying&&draft&&!['changes','operations','op'].some(k=>own(response,k))
          && Array.isArray(draft.blocks)&&!draft.blocks.some(b=>b.type==='button'&&b.action)){
        Plugins.guard(()=>{
        const title=draft.title;
        const mode=draft.options?.locationMode;
        install();
        confirmTool(title);
        // Return to Weather only after a validated direct request has been saved.
        if(mode)window.SettingsHost.action('locationMode');
        });
      }
    }catch(e){tell('No changes made. '+(e instanceof SyntaxError?'The response was incomplete.':e.message)+' Try simplifying your request.')}
  }else if(online&&!available.length&&['status','login','select'].includes(d.type))command('textModels');
}
function propose(tool){
  const t=validate(clone(tool));
  const preview=$('preview');preview.replaceChildren();
  preview.append(E('div','Preview · '+cfg.places[t.place],'ws-kicker'));
  if(t.options){
    for(const [k,val] of Object.entries(t.options)){
      if(cfg.preview?.(preview,k,val))continue;
      const row=E('div',null,'ws-line');row.append(E('span',k),E('strong',String(val)));
      if(color(val)){const swatch=E('b',null,'ws-swatch');swatch.style.backgroundColor=val;row.append(swatch)}
      preview.append(row);
    }
  }
  if(t.surface?.length)preview.append(E('div',String(t.surface.length)+' interface change(s)'));
  const current=items.find(i=>i.id===editing);
  if(t.blocks.length)preview.append(card({tool:t,states:current?clone(current.states):{}},true));
  for(const b of t.blocks)if(b.type==='button'&&b.action)preview.append(E('small',b.label+' → '+cfg.actions[b.action].label+' '+Object.values(b.args).join(' · '),'ws-action'));
  draft=t;importing=null;
  $('json').value=JSON.stringify(t,null,2);
  $('install').textContent=editing?'Save changes':'Add to '+cfg.name;
  $('proposal').hidden=false;
  $('restore').hidden=true;
  tell('');
  $('proposal').scrollIntoView({block:'nearest'});
}
function clearProposal(){
  draft=null;importing=null;$('proposal').hidden=true;$('restore').hidden=true;$('preview').replaceChildren();
}
function edit(which=''){
  editing=which;clearProposal();tell('');
  const current=items.find(i=>i.id===which);
  $('ask').value='';$('ask').placeholder=current?'What should change in this tool?':'Describe what you would like to change.';
  $('target').textContent=current?'Editing '+current.tool.title:'What would you like to change?';
  $('send').textContent='Preview first';
  $('new').hidden=!current;$('json').value=current?JSON.stringify(current.tool,null,2):'';
  $('source').open=false;
  if(current)propose(current.tool);
  controls();dialog.scrollTop=0;
}
function changed(note){
  const receipt=document.getElementById('applied');
  if(receipt)receipt.textContent='';
  refresh();edit();manage();tell(note);
}
function install(){
  if(!draft||pending==='extend')return;
  const next=items.slice(),ix=next.findIndex(i=>i.id===editing);
  if(ix<0)next.push({id:id(),enabled:true,tool:draft,states:{}});
  else{
    const old=next[ix],states={};
    for(const [k,v] of Object.entries(old.states))states[k]=stateOf(draft,v);
    next[ix]={...old,enabled:true,tool:draft,states};
  }
  transact(next);
  const place=draft.place;
  const receipt=document.getElementById('applied');
  if(receipt)receipt.textContent=draft.title+' saved and checked. Return to the forecast to see the changes.';
  clearProposal();editing='';
  refresh();dialog.close();
  const box=Array.from(document.querySelectorAll('[data-workshop]')).find(s=>s.dataset.workshop===place);
  if(box)box.scrollIntoView({block:'nearest'});
}
function manage(){
  showVersions();
  const list=$('items');list.replaceChildren();
  $('count').textContent=String(items.length);
  $('undo').disabled=!undo;$('reset').disabled=!items.length;
  $('restore').hidden=true;
  if(!items.length)list.append(E('p',"No saved tools yet."));
  items.forEach((i,j)=>{
    const row=E('div',null,'ws-entry'),title=E('div',null,'ws-line');
    const toggle=E('input');toggle.type='checkbox';toggle.checked=i.enabled;toggle.setAttribute('aria-label','Enable '+i.tool.title);
    toggle.onchange=safe(()=>{
      const next=items.slice();next[j]={...i,enabled:toggle.checked};
      try{transact(next)}finally{toggle.checked=items[j].enabled}
      changed(i.tool.title+(toggle.checked?' is on.':' is off.'));
    });
    title.append(toggle,E('strong',i.tool.title),B('Edit',()=>edit(i.id),'ws-link'));
    const bar=E('div',null,'ws-line');
    bar.append(E('small',cfg.places[i.tool.place]));
    for(const [dir,name] of [[-1,'↑'],[1,'↓']]){
      const btn=B(name,safe(()=>{
        const next=items.slice();next.splice(j,1);next.splice(j+dir,0,i);transact(next);changed('Order saved.');
      }));
      btn.disabled=!items[j+dir];if(btn.disabled)btn.dataset.edge='1';btn.setAttribute('aria-label',(dir===1?'Move down ':'Move up ')+i.tool.title);bar.append(btn);
    }
    bar.append(B('Remove',safe(()=>{transact(items.filter(x=>x!==i));changed('Removed. Undo to bring it back.')}),'ws-link'));
    row.append(title,bar);list.append(row);
  });
}
function readImport(raw){
  try{
    const result=decode(raw);clearProposal();importing=result;
    $('import-note').textContent='Replace '+items.length+' snippets with '+result.length+' from this file? '+result.slice(0,8).map(i=>i.tool.title).join(' · ');
    $('restore').hidden=false;$('restore').scrollIntoView({block:'nearest'});
  }catch(e){showError(e)}
}
function exportAll(){
  const body=pack(items),name=cfg.name.replace(/\s+/g,'-')+'-snippets.json';
  if(window.Snippets)window.Snippets.exportFile(body);
  else if(loom)IO.output(name,'application/json',new TextEncoder().encode(body));
  else{
    const link=E('a');link.href=URL.createObjectURL(new Blob([body],{type:'application/json'}));link.download=name;
    link.click();setTimeout(()=>URL.revokeObjectURL(link.href),60000);
  }
}
function makeDialog(){
  dialog=E('dialog');dialog.id='ws-dialog';dialog.setAttribute('aria-labelledby','ws-name');
  // Static, packaged UI only. No user or model text is parsed as markup.
  dialog.innerHTML='<div class="ws-head"><div><div id="ws-name" class="ws-kicker"></div><strong>Agent workshop</strong></div><button id="ws-done" autofocus>Done</button></div>'+
    '<div class="ws-body"><details id="ws-account-box"><summary id="ws-account-name"></summary>'+
      '<div id="ws-net"><p>Sign in through your browser. Requests use your eligible plan limits and may use credits.</p>'+
      '<select data-net id="ws-account" aria-label="ChatGPT account"></select>'+
      '<button data-net class="ws-primary" id="ws-login">Continue with ChatGPT</button>'+
      '<div class="ws-line"><button data-net id="ws-add">Add account</button><button data-net id="ws-renew">Reconnect</button><button data-net id="ws-logout">Sign out</button></div>'+
      '<div class="ws-line"><button data-net id="ws-reload">Reload models</button><button data-net id="ws-usage">Manage usage</button></div>'+
      '<div id="ws-test-info" hidden><p>Send one random code to the selected model. Your request and saved data stay here. The test may use credits.</p>'+
      '<button data-net id="ws-test">Test connection</button></div>'+
      '<div id="ws-receipt" role="status" hidden></div></div></details>'+
    '<div class="ws-line"><div id="ws-status" role="status"></div><button id="ws-cancel" hidden>Cancel</button></div>'+
    '<label for="ws-ask" id="ws-target"></label><textarea id="ws-ask" rows="3" maxlength="3000"></textarea>'+
    '<select data-net id="ws-model" aria-label="Agent model" hidden></select>'+
    '<button data-net class="ws-primary" id="ws-apply-chat" hidden>Apply with ChatGPT</button>'+
    '<button data-net class="ws-link" id="ws-send" hidden>Preview first</button>'+
    '<p id="ws-disclosure">Only your request, app capabilities and the snippet you’re editing go to OpenAI. Saved input values stay here.</p>'+
    '<div id="ws-message" role="status" class="ws-message"></div>'+
    '<div id="ws-proposal" hidden><div id="ws-preview"></div><button id="ws-install" class="ws-primary"></button>'+
    '<button id="ws-discard" class="ws-link">Discard preview</button></div>'+
    '<details id="ws-source"><summary>Edit snippet JSON</summary><textarea rows="7" id="ws-json" spellcheck="false" aria-label="Snippet JSON"></textarea><button id="ws-check">Preview JSON</button></details>'+
    '<div class="ws-line ws-sub"><strong>My snippets <span id="ws-count"></span></strong><button id="ws-new">New</button><button id="ws-undo">Undo</button></div>'+
    '<p>Changes run in order. Later settings win. Undo restores your previous set.</p><details id="ws-versions" hidden></details><div id="ws-items"></div>'+
    '<div class="ws-line"><button id="ws-export">Export all</button><button id="ws-import">Import</button><button id="ws-reset">Reset</button></div>'+
    '<input type="file" id="ws-file" accept=".json,application/json" hidden>'+
    '<p>Move your snippets and their saved values to another device. Keep this file private. Sign in separately there.</p>'+
    '<div id="ws-restore" hidden><p id="ws-import-note"></p><div class="ws-line"><button id="ws-replace">Replace all</button><button id="ws-keep">Cancel</button></div></div></div>';
  document.body.append(dialog);
  if(typeof window.NativeCapabilities?.openSuiteUpdates==='function'){
    const updates=B('App updates',()=>window.NativeCapabilities.openSuiteUpdates(),'ws-link');
    updates.id='ws-app-updates';
    $('source').before(updates);
  }
  $('name').textContent=cfg.name;
  $('done').onclick=back;dialog.oncancel=e=>{e.preventDefault();back()};
  $('ask').oninput=controls;
  $('new').onclick=()=>edit();
  $('account').onchange=()=>command('select',{index:+$('account').value});
  $('add').onclick=()=>command('login',{index:-1});
  $('renew').onclick=$('login').onclick=()=>command('login',{index:selected,consent:!!account?.signedIn&&!online});
  $('logout').onclick=()=>command('signOut');
  $('reload').onclick=()=>command('textModels');
  $('usage').onclick=()=>command('usage');
  $('model').onchange=()=>{clearReceipt();controls()};
  $('test').onclick=()=>{
    if(!online||pending||!$('model').value)return;
    command('checkPlan',{model:$('model').value});
  };
  // ChatGPT controls eligibility and credit spending. No account switching,
  // silent resubmission, credit purchases or billing overrides in this app.
  const limits=E('details',null,'ws-credit-help');
  limits.id='ws-credits';
  limits.append(E('summary','Use credits after plan limits'),
    E('p','In ChatGPT Settings → Usage, allow apps to use credits. Under App limits → Manage limits, set '+cfg.name+' to 100% and save. A lower app limit blocks credits.'),
    E('p','This option affects all eligible apps at 100%. Check your credit balance and automatic purchases first. Extra requests can use paid credits. If the switch is missing, your account may be ineligible.'),
    B('Check account and usage',()=>{if(!pending)command('usage')},'ws-primary'));
  const again=B('Retry my request',()=>{
    if(pending)return;
    if(!$('ask').value.trim()){$('ask').focus();return}
    if(!$('model').value){command('textModels');return}
    $('send').click();
  });
  again.id='ws-retry';again.hidden=true;
  limits.append(again);
  $('account-box').append(limits);

  $('cancel').onclick=()=>command('cancel');
  $('apply-chat').onclick=()=>{
    if(pending||!online||$('send').disabled)return;
    applyNext=true;
    try{$('send').click()}finally{applyNext=false}
  };
  $('send').onclick=safe(()=>{
    const request=$('ask').value.trim();
    if(!request||pending)return;
    lastModel=$('model').value;
    const revision=draft||items.find(i=>i.id===editing)?.tool||null;
    const input=JSON.stringify({request,revise:revision});
    // Check both the input and the encoded Android message before dropping
    // the preview. Large imported tools may run locally but not fit in chat.
    const payload={model:lastModel,instructions:instructions(),input};
    if(input.length>74000||payload.instructions.length>49000||JSON.stringify(payload).length>150000){
      tell('This edit is too large to send. Shorten the request or split the tool into smaller parts. Nothing was sent.');
      return;
    }
    tell('');
    requestedBase=revision;
    command('extend',payload);
  });
  $('check').onclick=safe(()=>propose(JSON.parse($('json').value)));
  $('json').oninput=clearProposal;
  $('discard').onclick=()=>edit();
  $('install').onclick=safe(()=>Plugins.guard(install));
  $('undo').onclick=safe(()=>{if(undo){transact(undo);changed('Restored. Tap Undo again to switch back.')}});
  $('reset').onclick=()=>{
    importing=[];$('import-note').textContent='Remove all snippets and restore the original app layout?';
    $('restore').hidden=false;$('restore').scrollIntoView({block:'nearest'});
  };
  $('export').onclick=safe(exportAll);
  $('import').onclick=()=>window.Snippets?window.Snippets.importFile():$('file').click();
  $('file').onchange=async()=>{
    const file=$('file').files[0];$('file').value='';
    if(!file)return;
    try{check(file.size<=1450000,'This file is too large.');readImport(await file.text())}catch(e){showError(e)}
  };
  $('keep').onclick=()=>{importing=null;$('restore').hidden=true};
  $('replace').onclick=safe(()=>{if(importing){transact(importing);changed('Snippet set replaced.')}});
  window.addEventListener('snippet-file',({detail:d})=>{
    if(!dialog.open)return;
    if(d.json)readImport(d.json);else tell(d.message);
  });

  window.addEventListener('plan-result',receive);
}
function open(which=''){
  if(!dialog)makeDialog();
  if(!dialog.open){
    $('account-box').open=false;
    $('credits').open=false;
    dialog.showModal();
  }
  manage();edit(which);
  if(loadProblem)tell(loadProblem);
  if(!pending)command('status');
}
function back(){
  if(!dialog?.open)return false;
  if(pending){window.Plan?.command('cancel','{}');pending=''}
  dialog.close();return true;
}
function setup(config){
  if(cfg)return;
  cfg={options:{},metrics:{},actions:{},read:()=>({}),...config};
  family=cfg.name==='Ancestral';loom=cfg.name==='Optimal';
  document.body.classList.add(family?'ws-family':'ws-loom');
  styleConfig();

  key='workshop.v1.'+cfg.name;
  try{
    const raw=localStorage.getItem(key);
    if(raw)items=decode(raw);
    syncSurface(items);
    if(cfg.apply)check(cfg.apply(merged(items))!==false);
  }catch{loadProblem='Could not open the saved snippets. Your previous file remains on this device.'}
  loadVersions();
  refresh();
}
return {setup,open,back,refresh};
})();
