'use strict';
const $ = id => document.getElementById(id);
const meters = ['cellStep','memberStep','relationshipStep','scalarCall','deliveredByte','resourceUse','page','render'];
const kinds = ['model','resource','function','application','report','reportTemplate'];
let credential, access, versions, current, draft = false;
let selectedReceipt, selectionNumber = 0;
const utc = value => new Date(value).toISOString().replace('T',' ').replace('Z',' UTC');
const localField = value => value ? new Date(value).toISOString().slice(0,-1) : '';
const node = (tag, text, cls) => {
  const el = document.createElement(tag);
  if (text != null) el.textContent = text;
  if (cls) el.className = cls;
  return el;
};
function notice(text = '') {
  $('message').textContent = text;
  $('message').hidden = !text;
  if (text) $('message').scrollIntoView({block:'nearest'});
}
function run(action) {
  return async event => {
    event?.preventDefault();
    notice();
    try { await action(event); }
    catch (error) { notice(error.message); }
  };
}
async function request(path, body) {
  const response = await fetch('/v1/'+path,{
    method: body === undefined ? 'GET' : 'POST',
    headers: {Authorization:'Bearer '+credential, 'Content-Type':'application/json'},
    body: typeof body==='string' ? body : JSON.stringify(body), cache:'no-store', redirect:'error'
  });
  const result = await response.json();
  if (!response.ok) throw new Error(result.error || ({
    401:'Check your Statistics token.',403:'This credential cannot perform that action.',
    404:'No matching policy or ledger entry.',413:'The request exceeds 1 MiB.',
    503:'Statistics storage is unavailable. Try again.'
  })[response.status] || 'Check the supplied fields and try again.');
  return result;
}
function button(text, fn) {
  const b = node('button',text);
  b.type = 'button';
  b.onclick = run(fn);
  return b;
}
function options(select, choices, value) {
  select.replaceChildren(...choices.map(choice => {
    const [key,caption] = Array.isArray(choice) ? choice : [choice,choice];
    return new Option(caption,key);
  }));
  if (value != null) select.value = value;
}
function filters() {
  const q = new URLSearchParams();
  if ($('value').value) q.set($('field').value,$('value').value.trim());
  for (const id of ['from','to']) if ($(id).value) q.set(id,Date.parse($(id).value));
  return q.size ? '?'+q.toString() : '';
}
function tab(policy) {
  $('ledger').hidden = policy;
  $('policies').hidden = !policy;
  $(policy ? 'ledgerTab' : 'policyTab').removeAttribute('aria-current');
  $(policy ? 'policyTab' : 'ledgerTab').setAttribute('aria-current','page');
  document.title = (policy ? 'Cost policies' : 'Credit ledger')+' · k.LAB Statistics';
}
function describe(target, assessment) {
  if (!assessment) return;
  if (assessment.pending.length) target.append(node('p','Pending · '+assessment.pending.join(', ')));
  if (!assessment.lines.length && !assessment.pending.length) target.append(node('p','No measured work on this receipt.'));
  for (const line of assessment.lines) {
    const detail = node('details');
    detail.open = assessment.lines.length === 1;
    detail.append(node('summary',line.quantity+' '+line.meter+' · '+line.credits+' credits'));
    for (const asset of line.assets)
      detail.append(node('small',asset.role+' · '+asset.urn+' @ '+asset.revision));
    detail.append(node('p',line.rate.credits+' credits per '+line.rate.per+' '+line.meter));
    for (const factor of line.factors) {
      detail.append(node('div',factor.role+' × '+factor.factor+' · '+
        (factor.winner ? factor.winner+' ('+factor.matchedTarget+')' : 'default')));
      if (factor.matches.length>1) detail.append(node('small','Matched '+factor.matches.join(', ')));
    }
    detail.append(node('small','Exact microcredits '+line.exactMicros+
      (line.residual ? ' · received one rounding microcredit' : '')));
    target.append(detail);
  }
}
async function explain(receipt) {
  const requestId = ++selectionNumber;
  const panel = $('explanation');
  selectedReceipt = receipt;
  for (const row of $('entries').children) row.classList.toggle('selected',row.dataset.receipt===receipt);
  panel.replaceChildren(node('p','Loading receipt…'));
  const history = await request('events/'+receipt+'/credits');
  if (requestId !== selectionNumber) return;
  const latest = history.at(-1);
  panel.replaceChildren(node('h2','Commit '+latest.sourceId),node('p',
    (latest.amount == null ? 'Pending' : latest.amount+' credits')+' · '+utc(latest.at)));
  panel.append(node('small','Receipt '+receipt),node('small','Runtime '+latest.producer+' / '+latest.epoch),
    node('p',latest.twin.url),node('small','Project '+(latest.twin.project || 'unassigned')+
      (latest.twin.revision ? ' @ '+latest.twin.revision : '')));
  if (latest.twin.parentUrl) panel.append(node('small','Parent '+latest.twin.parentUrl));
  panel.append(node('p','Account '+(latest.account || 'unknown')),
    node('small','Groups '+(latest.authority?.groups?.join(', ') ?? 'unknown')),
    node('small','Actor '+(latest.authority?.actor || 'unknown')+(latest.authority?.automatic ? ' · automatic' : '')));
  for (const entry of history.toReversed()) {
    panel.append(node('h3',entry.kind+' · '+(entry.version || 'No policy')),
      node('small',utc(entry.postedAt)+' · '+entry.actor));
    if (entry.reason) panel.append(node('p',entry.reason));
    if (entry.kind==='REVERSAL') panel.append(node('p',entry.amount+' credits · reverses entry '+entry.linkedSequence));
    describe(panel,entry.assessment);
  }
  if (access==='publisher') correction(panel,latest);
}
function correction(panel,entry) {
  const published = versions.filter(v => v.publisher && v.policy.version !== entry.version);
  if (!published.length) return;
  const select = node('select');
  select.setAttribute('aria-label','Replacement policy');
  options(select,published.map(v => v.policy.version));
  const result = node('div');
  select.onchange = () => result.replaceChildren();
  panel.append(node('h3','Correction'),select,button('Preview replacement',async () => {
    const version = select.value;
    const preview = await request('policies/'+version+'/simulate?receipt='+entry.receipt,{});
    if (version !== select.value) return;
    const after = preview.rows[0].after;
    result.replaceChildren(node('p','Current '+(entry.amount ?? 'pending')+' → '+(after.credits ?? 'pending')));
    describe(result,after);
    if (!after.pending.length) {
      const reason = node('input');
      reason.placeholder = 'Reason for this correction';
      reason.setAttribute('aria-label',reason.placeholder);
      result.append(reason,button('Post correction',async () => {
        if (!reason.value.trim()) throw new Error('Enter a reason for the correction.');
        if (!confirm('Apply '+version+' to commit '+entry.sourceId+' and record the correction?')) return;
        await request('events/'+entry.receipt+'/credits/adjust',
          {version,expectedSequence:entry.sequence,reason:reason.value.trim()});
        await ledger();
      }));
    }
  }),result);
}
async function ledger() {
  const data = await request('credits'+filters());
  $('summary').textContent = data.netCredits+' net credits · '+data.receipts+' receipts · '+
    data.pending+' pending · '+data.queued+' queued'+(data.truncated ? ' · Latest 100 shown' : '');
  $('entries').replaceChildren();
  $('targets').replaceChildren();
  const targets = new Set();
  for (const entry of data.entries) {
    const row = node('tr');
    row.dataset.receipt = entry.receipt;
    const commit = node('td');
    commit.append(button(entry.sourceId,async () => {
      await explain(entry.receipt);
      if (innerWidth<=920) $('explanation').scrollIntoView();
    }),node('small',utc(entry.at).slice(0,19)));
    const project = node('td',entry.twin.project || 'Ordinary context');
    project.append(node('small',entry.twin.url.split('/').at(-1)));
    row.append(commit,project,node('td',entry.version || '—'),node('td',entry.amount ?? 'Pending','amount'));
    $('entries').append(row);
    for (const value of [entry.twin.url,entry.twin.parentUrl,entry.twin.project,entry.account,...(entry.authority?.groups || [])])
      if (value) targets.add(value);
    for (const line of entry.assessment.lines) for (const asset of line.assets) targets.add(asset.urn);
  }
  for (const value of targets) $('targets').append(new Option(value,value));
  $('empty').hidden = data.entries.length>0;
  $('empty').textContent = data.queued ? 'Receipts await assessment. Refresh shortly.' : 'No assessed receipts match this view.';
  if (data.entries.length) await explain(data.entries.find(e=>e.receipt===selectedReceipt)?.receipt || data.entries[0].receipt);
  else {
    selectionNumber++;
    $('explanation').replaceChildren(node('h2','Receipt details'),node('p','Choose a commit to inspect rates, factors and adjustments.'));
  }
}
function field(row,name,label,value,choices) {
  const wrap = node('label',label);
  const el = node(choices ? 'select':'input');
  el.name = name;
  if (choices) options(el,choices,value);
  else el.value = value ?? '';
  el.required = true;
  wrap.append(el);
  row.append(wrap);
  return el;
}
function rateRow(meter, rate = {}) {
  const row = node('div',null,'row');
  field(row,'meter','Meter',meter,meters);
  field(row,'per','Units',rate.per ?? '1').pattern = '[1-9][0-9]*';
  field(row,'credits','Credits',rate.credits);
  if (draft) row.append(button('Remove',()=>row.remove()));
  $('rates').append(row);
}
function ruleRow(rule = {}) {
  const row = node('div',null,'row');
  field(row,'id','Rule ID',rule.id).required = false;
  const kind = rule.asset?.[0].toLowerCase();
  const target = kind==='template' || kind==='reporttemplate' ? 'reportTemplate' : kind;
  const type = field(row,'target','Target',target || (rule.twin ? 'twin' : rule.project ? 'project' : 'subject'),
    ['subject','twin','project',...kinds]);
  const urn = field(row,'urn','URL or URN',rule.twin || rule.project || rule.asset?.[1]);
  urn.setAttribute('list','targets');
  urn.parentElement.className = 'wide';
  const revision = field(row,'revision','Revision (optional)',rule.asset?.[2]);
  revision.required = false;
  const inherit = field(row,'inherit','Include instances');
  inherit.type = 'checkbox';
  inherit.required = false;
  inherit.checked = !!rule.inherit;
  inherit.parentElement.className = 'check';
  const selector = field(row,'selector','Applies to',rule.user ? 'user' : rule.group ? 'group' : 'all',['all','user','group']);
  const who = field(row,'who','User key or group',rule.user || rule.group);
  who.setAttribute('list','targets');
  who.parentElement.className = 'wide';
  const priority = field(row,'priority','Priority',rule.priority);
  priority.type = 'number';
  field(row,'factor','Multiplier',rule.factor ?? '1');
  type.onchange = selector.onchange = () => {
    for (const [el,show] of [[urn,type.value!=='subject'],[revision,kinds.includes(type.value)],
        [inherit,type.value==='twin'],[who,selector.value!=='all'],[priority,selector.value==='group']]) {
      el.parentElement.hidden = !show;
      el.disabled = !show;
    }
  };
  type.onchange();
  if (draft) row.append(button('Remove',()=>row.remove()));
  $('rules').append(row);
}
function readPolicy() {
  const rates = {};
  for (const row of $('rates').children) {
    const [meter,per,credits] = row.querySelectorAll('input,select');
    if (rates[meter.value]) throw new Error('Each meter can have only one rate.');
    rates[meter.value] = {per:Number(per.value),credits:credits.value};
  }
  const factors = Array.from($('rules').children,row => {
    const fields = Object.fromEntries([...row.querySelectorAll('input,select')].map(e=>[e.name,e.value.trim()]));
    const rule = {factor:fields.factor};
    if (fields.id) rule.id = fields.id;
    if (kinds.includes(fields.target))
      rule.asset = [fields.target,fields.urn,...(fields.revision ? [fields.revision] : [])];
    else if (fields.target!=='subject') rule[fields.target] = fields.urn;
    if (fields.target==='twin') rule.inherit = row.querySelector('[name=inherit]').checked;
    if (fields.selector!=='all') rule[fields.selector] = fields.who;
    if (fields.selector==='group') rule.priority = fields.priority==='' ? null : Number(fields.priority);
    return rule;
  });
  const timestamp = id => $(id).value ? new Date($(id).value+'Z').toISOString() : null;
  return {version:$('version').value,validFrom:timestamp('start'),validUntil:timestamp('end'),rates,factors};
}
function show(info,editing=false) {
  current = info;
  draft = editing;
  const policy = info?.policy;
  $('settings').disabled = !editing;
  $('save').hidden = !editing;
  $('clone').hidden = editing || !policy || access!=='editor';
  $('definition').hidden = $('json').hidden = !policy;
  $('simulate').hidden = !policy || editing;
  $('comparison').hidden = true;
  $('publication').hidden = !policy || editing || !!info?.publisher || access!=='publisher';
  $('decision').value = '';
  $('policyInfo').textContent = editing ? 'Save a version to compare it with the filtered ledger. Saved versions cannot be edited.'
    : !policy ? 'No policies have been saved.' : 'Created by '+info.author+' · '+utc(info.createdAt)+
      (info.publisher ? ' · Published by '+info.publisher+' · '+utc(info.publishedAt)+' · '+info.reason : ' · Awaiting publication');
  $('versions').value = editing ? '' : policy?.version || '';
  if (!policy) return;
  $('version').value = policy.version;
  $('start').value = localField(policy.validFrom);
  $('end').value = localField(policy.validUntil);
  $('rates').replaceChildren();
  $('rules').replaceChildren();
  for (const [meter,rate] of Object.entries(policy.rates)) rateRow(meter,rate);
  for (const rule of policy.factors) ruleRow(rule);
  const last = versions.filter(v=>v.publisher).sort((a,b)=>Date.parse(b.policy.validFrom)-Date.parse(a.policy.validFrom))[0];
  const open = last && !last.policy.validUntil ? last.policy.version : '';
  $('successor').dataset.version = open;
  $('successor').textContent = open ? 'This version will end '+open+' when it takes effect.' : 'Publication applies prospectively.';
}
async function loadVersions(selected) {
  const data = await request('policies');
  access = data.access;
  versions = data.versions;
  $('access').textContent = access+' · Shadow mode';
  $('newPolicy').hidden = access!=='editor';
  options($('versions'),versions.map(v=>[v.policy.version,v.policy.version+(v.publisher?' · Published':' · Draft')]));
  show(versions.find(v=>v.policy.version===selected) || versions[0]);
}
function newDraft(base) {
  if (draft && !confirm('Discard the unsaved draft?')) return;
  show({policy:{version:'',validFrom:new Date(Date.now()+3600000).toISOString(),rates:base?.rates || {},factors:base?.factors || []}},true);
  if (!base) rateRow();
  $('version').focus();
}
if (/^#[0-9a-f]{64}$/.test(location.hash)) {
  $('field').value = 'receipt';
  $('value').value = location.hash.slice(1);
}
$('connect').onsubmit = run(async () => {
  credential = $('token').value.trim();
  $('token').value = '';
  await loadVersions();
  await ledger();
  $('login').hidden = true;
  $('workspace').hidden = $('logout').hidden = false;
  tab(false);
});
$('logout').onclick = () => location.reload();
$('ledgerTab').onclick = run(async () => {
  if (!$('workspace').hidden) {tab(false); await ledger();}
  else $('token').focus();
});
$('policyTab').onclick = run(async () => {
  if ($('workspace').hidden) return $('token').focus();
  if (!draft) await loadVersions(current?.policy.version);
  tab(true);
});
$('filters').onsubmit = run(async () => {tab(false); await ledger();});
$('clear').onclick = run(async () => { $('filters').reset(); tab(false); await ledger(); });
$('refresh').onclick = run(ledger);
$('newPolicy').onclick = () => newDraft();
$('clone').onclick = () => newDraft(current.policy);
$('versions').onchange = () => {
  if (draft && !confirm('Discard the unsaved draft?')) { $('versions').value = ''; return; }
  show(versions.find(v=>v.policy.version===$('versions').value));
};
$('addRate').onclick = () => rateRow(meters.find(m=>![...$('rates').querySelectorAll('select')].some(s=>s.value===m)));
$('addRule').onclick = () => ruleRow();
$('definition').onsubmit = run(async () => {
  if (!draft) return;
  const saved = await request('policies',readPolicy());
  await loadVersions(saved.policy.version);
  $('policies').scrollIntoView();
});
$('json').onclick = run(() => {
  $('code').value = JSON.stringify(draft ? readPolicy() : current.policy,null,2);
  $('code').readOnly = $('applySource').hidden = !draft;
  $('jsonError').textContent = '';
  $('source').showModal();
});
$('closeSource').onclick = () => $('source').close();
$('applySource').onclick = async () => {
  try {
    const source = $('code').value;
    const policy = await request('policies/validate',source);
    if (!$('source').open || source !== $('code').value) return;
    show({policy},true);
    $('source').close();
  } catch (error) { $('jsonError').textContent = error.message; }
};
$('simulate').onclick = run(async () => {
  const version = current.policy.version;
  const preview = await request('policies/'+version+'/simulate'+filters(),{});
  if (draft || current.policy.version!==version) return;
  const area = $('comparison');
  area.hidden = false;
  area.replaceChildren(node('h2','Policy comparison'),node('p',preview.truncated ?
    'Latest 100 shown. Narrow the ledger filters to inspect other receipts.' :
    preview.rows.length+' matching receipts. This comparison leaves the ledger unchanged.'));
  for (const row of preview.rows) {
    const d = node('details');
    d.append(node('summary',row.receipt.slice(0,12)+' · '+(row.before ?? 'pending')+' → '+(row.after.credits ?? 'pending')),
      node('small',row.receipt));
    describe(d,row.after);
    area.append(d);
  }
  area.scrollIntoView();
});
$('publication').onsubmit = run(async () => {
  const version = current.policy.version;
  if (!confirm('Publish '+version+' from '+utc(current.policy.validFrom)+'?')) return;
  await request('policies/'+version+'/publish',{reason:$('decision').value.trim(),supersedes:$('successor').dataset.version||null});
  await loadVersions(version);
  $('policies').scrollIntoView();
});
