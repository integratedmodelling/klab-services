'use strict';
const $=id=>document.getElementById(id);
const utc=ms=>ms ? new Date(ms).toISOString().replace('T',' ').slice(0,19)+' UTC' : 'none';
const dimensions={
  month:'Execution month',day:'Execution day',hour:'Execution hour',year:'Execution year',
  modeledMonth:'Modeled month',project:'Project URN',revision:'Project revision',twin:'Executing twin',
  hierarchy:'Parent and instances',producer:'Runtime',epoch:'Database epoch',account:'User key',
  group:'Group',meter:'Meter',asset:'Asset',model:'Model',resource:'Resource',application:'Application',
  function:'Function',report:'Report',reportTemplate:'Report template',provider:'Provider',
  operation:'Operation',observable:'Observable',cell:'Map cell',kind:'Event type',outcome:'Outcome',
  status:'Credit status',policy:'Policy',receipt:'Receipt digest'
};
let token,role,current,selected,loading=false;
const historyStack=[];
function node(tag,text) {
  const el=document.createElement(tag);
  if (text!=null) el.textContent=text;
  return el;
}
function handler(fn) {
  return async event=>{
    event?.preventDefault();
    if (loading) return;
    loading=true;
    $('message').hidden=true;
    document.body.setAttribute('aria-busy','true');
    try { await fn(event); }
    catch (e) {
      $('message').textContent=e.message;
      $('message').hidden=false;
      $('message').scrollIntoView({block:'nearest'});
    } finally { loading=false; document.body.removeAttribute('aria-busy'); }
  };
}
function button(label,fn) {
  const el=node('button',label);
  el.type='button';
  el.onclick=handler(fn);
  return el;
}
async function request(path,body) {
  const response=await fetch('/v1/'+path,{method:body===undefined?'GET':'POST',
    headers:{Authorization:'Bearer '+token,'Content-Type':'application/json'},
    body:JSON.stringify(body),cache:'no-store',redirect:'error'});
  if (!response.ok) {
    const data=await response.json().catch(()=>({}));
    throw new Error(data.error||({400:'Check query fields, dates and limits.',401:'Check your access token.',
      403:'This credential cannot access that report.',409:'Reload the current issue before changing it.',
      503:'Statistics is unavailable. Try again shortly.'})[response.status]||'Unable to load this result.');
  }
  return path==='exports'?response.blob():response.json();
}
function download(name,blob) {
  const a=node('a');
  a.href=URL.createObjectURL(blob);
  a.download=name;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(()=>URL.revokeObjectURL(a.href),30000);
}
function options(el,blank=false) {
  if (blank) el.add(new Option('None',''));
  for (const [id,label] of Object.entries(dimensions)) el.add(new Option(label,id));
}
function addFilter() {
  const div=node('div');
  div.className='row';
  const dim=node('select'),value=node('input'),mode=node('select');
  options(dim);
  dim.value='project';
  mode.add(new Option('Include','include'));
  mode.add(new Option('Exclude','exclude'));
  value.required=true;
  for (const [caption,field] of [['Filter',mode],['Dimension',dim],['Exact value',value]]) {
    const label=node('label',caption);
    if (field===value) label.className='grow';
    label.append(field);
    div.append(label);
  }
  div.append(button('Remove',()=>div.remove()));
  $('filtersList').append(div);
}
function formQuery() {
  const query={by:[$('by').value,$('then').value].filter(Boolean),sort:$('sort').value,
    support:$('support').value,limit:30,include:{},exclude:{}};
  for (const id of ['from','to','analyzedFrom','analyzedTo']) {
    if ($(id).value) query[id]=Date.parse($(id).value);
  }
  for (const div of $('filtersList').children) {
    const [mode,dimension,value]=div.querySelectorAll('input,select');
    (query[mode.value][dimension.value]??=[]).push(value.value.trim());
  }
  if (role==='spatial') {
    query.crs=$('crs').value.trim();
    if ($('extent').value) query.extent=$('extent').value.split(',').map(Number);
    if ($('regions').value.trim()) query.areas=$('regions').value.trim().split(/\r?\n/).map(x=>x.trim());
  }
  return query;
}
async function run(query,mode='reset') {
  const data=await request('queries',query);
  $('native').hidden=true;
  for (const id of ['csv','json','saveQuery']) $(id).disabled=false;
  if (mode==='reset') historyStack.length=0;
  if (mode==='drill') historyStack.push(current.query);
  if (mode==='back') historyStack.pop();
  current=data;
  $('source').value=JSON.stringify(data.query,null,2);
  $('result').hidden=false;
  $('back').hidden=!historyStack.length;
  const labels=data.query.by.map(key=>dimensions[key]);
  const active=[];
  for (const type of ['include','exclude']) for (const [key,values] of Object.entries(data.query[type]))
    active.push(type+' '+dimensions[key]+' '+values.join(', '));
  for (const id of ['from','to','analyzedFrom','analyzedTo']) if (data.query[id]!=null)
    active.push(({from:'executed from',to:'executed until',analyzedFrom:'modeled from',analyzedTo:'modeled until'})[id]+' '+utc(data.query[id]));
  if (data.query.areas?.length) active.push(data.query.areas.length+' selected regions');
  $('fresh').textContent=[labels.join(' / ')||'All activity',...active,
    'Cutoff '+utc(data.cutoff),'Last receipt '+utc(data.latestReceived),'Last posting '+utc(data.latestPosted)].join(' · ');
  const total=data.total;
  $('metrics').replaceChildren();
  for (const [name,value] of [['Commits',total.commits],['Observations',total.observations],['Work lines',total.lines],
      ['Net credits',total.credits],['Pending',total.pending],['Queued',total.queued],
      ['Attempts',total.attempts],['Failed',total.failed],['Unknown',total.unknown],['Downloads',total.downloads]]) {
    const group=node('div');
    group.append(node('dt',name),node('dd',value));
    $('metrics').append(group);
  }
  const max=Math.max(1,...Object.values(data.timeline).map(t=>t.commits));
  $('timeline').replaceChildren();
  for (const [month,counts] of Object.entries(data.timeline)) {
    const item=button(month,()=>drill(['month'],[month],false));
    const meter=node('meter');
    meter.min=0;
    meter.max=max;
    meter.value=counts.commits;
    item.append(meter,node('span',counts.commits+' commits'));
    item.title=counts.credits+' credits';
    $('timeline').append(item);
  }
  if (!data.total.commits && !data.total.attempts && !data.total.downloads)
    $('timeline').append(node('p','No activity matches the current filters.'));
  const work=$('work');
  work.replaceChildren();
  for (const [meter,value] of Object.entries(total.quantities))
    work.append(node('p',value+' '+meter));
  if (!work.children.length) work.append(node('p','No measured quantities in this selection.'));
  work.append(node('small',total.elapsedMs+' ms of work · '+total.missingQuantity+' missing quantities'));
  if (total.attempts>total.unknown)
    work.append(node('small',(1000*total.failed/(total.attempts-total.unknown)).toFixed(2)+' failures per 1,000 known attempts'));
  map(data);
  breakdown(data,labels);
}
function drill(names,values,receipts=true) {
  const q=structuredClone(current.query);
  names.forEach((key,i)=>q.include[key]=[values[i]]);
  q.offset=0;
  if (receipts) q.by=['receipt'];
  return run(q,'drill');
}
function map(data) {
  const {extent:[west,south,east,north],columns,rows,crs}=data.grid;
  const scale=Math.max(1,...Object.values(data.cells).map(c=>c.commits));
  const svg=(tag,attrs)=>{
    const el=document.createElementNS('http://www.w3.org/2000/svg',tag);
    for (const [k,v] of Object.entries(attrs)) el.setAttribute(k,v);
    return el;
  };
  const plot=svg('svg',{viewBox:'0 0 760 395',role:'group','aria-label':'Usage by map cell'});
  const fmt=x=>Number(x.toPrecision(6));
  const label=(x,y,text,anchor='start')=>{
    const t=svg('text',{x,y,fill:'#18312d','text-anchor':anchor,'font-size':18});
    t.textContent=text;
    plot.append(t);
  };
  plot.append(svg('rect',{x:20,y:10,width:720,height:360,fill:'#e6efed'}));
  for (let x=0;x<=columns;x++) plot.append(svg('path',{d:'M'+(20+x*20)+' 10v360',stroke:'white'}));
  for (let y=0;y<=rows;y++) plot.append(svg('path',{d:'M20 '+(10+y*20)+'h720',stroke:'white'}));
  label(20,391,fmt(west)+', '+fmt(south));
  label(740,391,fmt(east)+', '+fmt(south),'end');
  label(20,26,'N '+fmt(north));
  for (let i=1;i<4;i++) {
    plot.append(svg('path',{d:'M'+(20+i*180)+' 10v360',stroke:'#97ada8'}));
    label(20+i*180,391,fmt(west+(east-west)*i/4),'middle');
  }
  plot.append(svg('path',{d:'M20 190h720',stroke:'#97ada8'}));
  $('bounds').textContent=Object.keys(data.cells).length ? 'Select a shaded cell to filter the report.' :
      'No matching supports in this extent and CRS.';
  for (const [id,counts] of Object.entries(data.cells)) {
    const [x,y]=id.split(',').map(Number);
    const dx=(east-west)/columns,dy=(north-south)/rows;
    const caption=[west+dx*x,south+dy*y,west+dx*(x+1),south+dy*(y+1)].map(fmt).join(', ')+
        ' · '+counts.commits+' commits · '+counts.credits+' credits';
    const cell=svg('rect',{x:20+x*20,y:10+(rows-1-y)*20,width:20,height:20,class:'cell',tabindex:0,
      role:'button','aria-label':caption,fill:'#196752','fill-opacity':0.36+0.64*counts.commits/scale});
    const title=svg('title',{});
    title.textContent=caption;
    cell.append(title);
    cell.onmouseenter=cell.onfocus=()=>$('bounds').textContent=caption;
    cell.onclick=handler(()=>drill(['cell'],[id],false));
    cell.onkeydown=e=>{if (e.key==='Enter'||e.key===' ') cell.onclick(e);};
    plot.append(cell);
  }
  $('legend').textContent=crs+' · '+data.query.support+' · darker cells have more commits. '+
    data.total.unlocated+' lines without a usable location, '+data.total.untimed+' without modeled time.';
  $('map').replaceChildren(plot);
}
function breakdown(data,labels) {
  const {offset,limit,by}=data.query;
  $('page').textContent=(data.rowCount?offset+1:0)+'–'+(offset+data.rows.length)+' of '+data.rowCount;
  $('prev').disabled=offset===0;
  $('next').disabled=offset+data.rows.length>=data.rowCount;
  const table=$('breakdown');
  table.replaceChildren();
  const head=table.createTHead().insertRow();
  for (const h of [...labels,'Commits','Observations','Work lines','Credits','Pending','Queued','Attempts','Failed',
      'Unknown','Downloads','Bytes','Work ms','Measured units']) head.append(node('th',h));
  const tbody=table.createTBody();
  for (const {keys,values:v} of data.rows) {
    const row=tbody.insertRow();
    keys.forEach((value,i)=>{
      const cell=row.insertCell();
      if (by[i]==='geometry' && value!=='(none)') cell.append(button(value,async()=>{
        const support=await request('geometries/'+value);
        $('encoding').textContent=support.encoding;
        $('native').hidden=false;
        $('native').open=true;
        $('native').scrollIntoView({block:'nearest'});
      }));
      else if (i===0 && !by.includes('receipt')) cell.append(button(value,()=>drill(by,keys)));
      else if (by[i]==='receipt' && role==='admin' && v.commits) {
        const a=node('a',value);
        a.href='/credits#'+value;
        cell.append(a);
      } else cell.textContent=value;
    });
    for (const value of [v.commits,v.observations,v.lines,v.credits,v.pending,v.queued,v.attempts,v.failed,
        v.unknown,v.downloads,v.bytes,v.elapsedMs]) {
      const field=row.insertCell();
      field.className='number';
      field.textContent=value;
    }
    row.insertCell().textContent=Object.entries(v.quantities).map(([k,v])=>v+' '+k).join(', ')||'—';
  }
}
async function investigate(preferred) {
  const params=new URLSearchParams();
  for (const [k,v] of new FormData($('investigate'))) if (v.trim())
    params.set(k,(k==='from'||k==='to')?Date.parse(v):v.trim());
  const list=await request('incidents'+(params.size?'?'+params:''));
  $('count').textContent=list.occurrences+' occurrences · '+list.rows.length+' fingerprint and build pairs · '+
    list.rows.filter(g=>g.alert==='RECURRENCE').length+' recurring after a fix';
  $('issues').replaceChildren();
  $('detail').replaceChildren(node('h2','Investigation'),node('p','No incidents match the current filters.'));
  let first;
  for (const g of list.rows) {
    const row=$('issues').insertRow();
    const choose=async()=>{
      for (const el of $('issues').children) el.classList.toggle('selected',el===row);
      await detail(g,g.examples[0].digest);
    };
    if (!first||g.signature.fingerprint===preferred) first=choose;
    const s=g.signature;
    row.insertCell().append(button(s.code,async()=>{
      await choose();
      if (innerWidth<=920) $('detail').scrollIntoView();
    }),node('small',s.phase+' · '+s.fingerprint.slice(0,10)),node('small',utc(g.last)));
    row.insertCell().textContent=s.build;
    row.insertCell().textContent=g.occurrences;
    const state=row.insertCell();
    if (g.alert) state.append(node('em',g.alert));
    if (g.decision) state.append(node('small',g.decision.state+' · '+g.decision.owner));
  }
  if (first) await first();
}
async function detail(g,digest) {
  const d=await request('incidents/'+digest);
  const event=d.incident,f=event.fault,panel=$('detail');
  panel.replaceChildren(node('h2',f.type),node('p',f.code+' · '+f.phase+' · '+f.build),
    node('small','Fingerprint '+f.fingerprint),node('p','First '+utc(g.first)+' · Last '+utc(g.last)),
    node('p',g.linked+' linked events · '+g.unlinked+' unlinked · '+g.commits+' confirmed commits · '+
      g.accounts+' known accounts'),button('Compare builds',async()=>{
        $('investigate').elements.build.value='';
        $('investigate').elements.fingerprint.value=f.fingerprint;
        await investigate();
    }));
  const days=node('details');
  days.append(node('summary','Daily occurrences (UTC)'));
  for (const [day,n] of Object.entries(g.days)) days.append(node('small',day+' · '+n));
  panel.append(days);
  const select=node('select');
  select.setAttribute('aria-label','Recent occurrences');
  for (const o of g.examples) select.add(new Option(utc(o.at)+' · '+o.runtime+' · '+o.digest.slice(0,8),o.digest));
  select.value=digest;
  select.onchange=handler(()=>detail(g,select.value));
  panel.append(node('h3','Recent occurrences'),select,node('small','Occurrence '+digest),
    node('p',event.twin.url),node('small','Runtime '+d.producer+' / '+d.epoch+' · '+(event.twin.project||'No project')),
    node('h3','Sanitized stack'));
  const frames=node('ol');
  for (const frame of f.frames) frames.append(node('li',frame));
  panel.append(f.frames.length?frames:node('p','No k.LAB frames recorded.'));
  if (d.receipt) {
    panel.append(node('h3','Surviving commit '+f.commit),node('small',d.receipt),
      node('p',(d.policy||'No policy')+' · '+(d.credits??'pending')+' credits'));
    for (const asset of d.assets) panel.append(node('small',asset.role+' · '+asset.urn+' @ '+(asset.revision||'unknown')));
  } else panel.append(node('p',f.commit?'Commit '+f.commit+' has no matching receipt.':'No confirmed commit link.'));
  const previous=d.decisions[0];
  const form=node('form');
  const owner=node('input'),state=node('select'),build=node('input');
  for (const s of ['OPEN','INVESTIGATING','FIXED']) state.add(new Option(s,s));
  state.value=previous?.state||'OPEN';
  owner.value=previous?.owner||'';
  owner.required=true;
  build.value=previous?.fixedBuild||'';
  for (const [caption,field] of [['Owner',owner],['Status',state],['Fixed build',build]]) {
    const label=node('label',caption);
    field.setAttribute('aria-label',caption);
    label.append(field);
    form.append(label);
  }
  state.onchange=()=>{
    build.required=state.value==='FIXED';
    build.parentElement.hidden=!build.required;
  };
  state.onchange();
  const save=node('button','Record decision');
  save.className='primary';
  form.append(save);
  form.onsubmit=handler(async()=>{
    await request('incidents/'+digest+'/triage',{expectedRevision:previous?.revision||0,
      owner:owner.value.trim(),state:state.value,fixedBuild:build.required?build.value.trim():null});
    await investigate(f.fingerprint);
  });
  panel.append(node('h3','Triage across builds'),form);
  for (const change of d.decisions) panel.append(node('small',utc(change.at)+' · '+change.actor+' · '+
    change.state+' · '+change.owner+' '+(change.fixedBuild||'')));
}
$('connect').onsubmit=handler(async()=>{
  token=$('token').value.trim();
  $('token').value='';
  role=(await request('reporting')).role;
  $('access').textContent=role+' · Shadow mode';
  $('logout').hidden=false;
  $('login').hidden=true;
  $('reports').hidden=role==='investigator';
  $('incidents').hidden=role!=='investigator';
  for (const id of ['csv','json','saveQuery']) $(id).disabled=true;
  if (role==='investigator') await investigate();
  else {
    if (role==='spatial') dimensions.geometry='Support digest';
    $('by').replaceChildren();
    $('then').replaceChildren();
    options($('by'));
    options($('then'),true);
    $('area').hidden=role!=='spatial';
    $('title').textContent=role==='account'?'My usage and credits':'Usage and credits';
    await run(formQuery());
  }
});
$('investigate').onsubmit=handler(()=>investigate());
$('logout').onclick=()=>location.reload();
$('query').onsubmit=handler(()=>run(formQuery()));
$('applySource').onclick=handler(()=>run(JSON.parse($('source').value)));
$('reset').onclick=handler(()=>{
  $('query').reset();
  $('filtersList').replaceChildren();
  return run(formQuery());
});
$('addFilter').onclick=addFilter;
$('back').onclick=handler(()=>run(historyStack.at(-1),'back'));
$('prev').onclick=handler(()=>run({...current.query,offset:Math.max(0,current.query.offset-current.query.limit)},'page'));
$('next').onclick=handler(()=>run({...current.query,offset:current.query.offset+current.query.limit},'page'));
$('csv').onclick=handler(async()=>download('usage.csv',await request('exports',current.query)));
function jsonDownload(name,value) {
  download(name,new Blob([JSON.stringify(value,null,2)],{type:'application/json'}));
}
$('saveQuery').onclick=()=>jsonDownload('query.json',current.query);
$('json').onclick=()=>jsonDownload('result-page.json',current);
