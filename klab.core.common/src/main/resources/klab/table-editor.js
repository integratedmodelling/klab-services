// Shared by the Resources dashboard and the JavaFX resource editor. No network or storage access.
export function mountTableEditor(host, initial, changed, preview) {
  const root = host.attachShadow({mode: "open"})
  const adapter = initial.adapter.split("@")[0]
  const file = ["table.csv", "table.excel"].includes(adapter)
  const modes = {quality:"Quality", objects:"Individuals", codes:"Classification", lookup:"Lookup"}
  if (file) modes.dictionary = "Dictionary"
  let params = {...initial.parameters}, active = "", tab = "Source", revision = 0
  let schema = {}, columns = [], source, base, profiles, issue = "", pending = false
  let options = {}, readOnly = initial.readOnly, inactive = false, disposed = false
  const own = (o,k) => Object.prototype.hasOwnProperty.call(o,k)
  const aliases = /^[a-z][a-z0-9_]*$/
  const dict = () => Object.create(null)
  const parse = raw => {
    const obj = JSON.parse(raw || "{}", (_, value) => {
      if (typeof value === "number" && Number.isInteger(value) && !Number.isSafeInteger(value))
        throw Error("An integer exceeds the precision of the form. Keep this definition in advanced settings.")
      return value
    })
    if (!obj || Array.isArray(obj) || typeof obj !== "object") throw Error("Expected an object")
    return obj
  }
  try {
    schema = parse(initial.schema)
    columns = (schema.sourceLabels || schema.labels || []).map((label,i) => {
      const field = schema.fields?.find(f => f.position === i+1)
      return {position:i+1,label,candidate:field?.type,missing:field?.missing}
    })
  } catch { /* The saved schema is optional. */ }

  function load() {
    try {
      source = parse(params.source)
      base = {mode:params.mode || "quality",mapping:parse(params.mapping)}
      profiles = parse(params.profiles)
      for (const profile of [base,...Object.values(profiles)]) {
        if (!profile || !own(modes,profile.mode) || !profile.mapping || typeof profile.mapping !== "object"
            || Array.isArray(profile.mapping)) throw Error("Check the profile mode and mapping.")
      }
      issue = ""
    } catch (e) { issue = e.message; tab = "Advanced" }
  }
  load()
  function parameters() {
    return {...params,source:JSON.stringify(source),mode:base.mode,
      mapping:JSON.stringify(base.mapping),profiles:JSON.stringify(profiles)}
  }
  function commit() {
    revision++
    result.textContent = ""
    if (tab !== "Try selection" && !readOnly && !inactive) {
      options = {}
      params = parameters()
      changed(params)
    }
  }
  function el(tag, parent, text, cls) {
    const node = document.createElement(tag)
    if (text != null) node.textContent = text
    if (cls) node.className = cls
    parent.append(node)
    return node
  }
  el("style",root,`
    :host {display:block;min-width:0;color:var(--klab-ink,#24292f);font:14px/1.45 system-ui,sans-serif;
      --accent:var(--klab-primary,#0969da);--line:var(--klab-field-border,#a5b1bd);
      --paper:var(--klab-surface,#fff);--soft:var(--klab-surface-alt,#f6f8fa);--sub:var(--klab-muted,#52606e)}
    * {box-sizing:border-box;min-width:0} fieldset {border:0;margin:0;padding:0}
    label {display:grid;align-content:start;gap:4px;font-weight:600;overflow-wrap:anywhere}
    input,button,select,textarea {background:var(--paper);color:inherit;font:inherit;font-weight:400;
      border:1px solid var(--line);border-radius:5px;width:100%;padding:7px;min-height:36px}
    input,select,textarea {caret-color:var(--accent)}
    button {width:auto;cursor:pointer;font-weight:600;padding-inline:12px}
    button:hover:enabled,button[aria-pressed=true] {border-color:var(--accent);background:var(--soft)}
    button[aria-pressed=true] {box-shadow:inset 0 -3px var(--accent)}
    :disabled {cursor:default;opacity:.8} :focus-visible {outline:2px solid var(--accent);outline-offset:2px}
    h3 {font-size:15px;margin:17px 0 7px} p,small {color:var(--sub);margin:7px 0;overflow-wrap:anywhere}
    .row,nav {display:flex;align-items:end;gap:8px;flex-wrap:wrap;margin:8px 0}
    .row>label {flex:1 1 144px} nav {padding-block:8px;border-block:1px solid var(--line);gap:4px}
    nav button {border-color:transparent;padding-inline:9px}
    .grid {display:grid;grid-template-columns:repeat(auto-fit,minmax(min(180px,100%),1fr));gap:10px;margin:9px 0}
    details {border-bottom:1px solid var(--line);padding-block:8px}
    summary {cursor:pointer;font-weight:600;overflow-wrap:anywhere}
    .scroll {overflow:auto;max-height:260px;scrollbar-color:var(--line) var(--paper)}
    table {width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}
    th,td {padding:6px 8px;text-align:left;border-bottom:1px solid var(--line);overflow-wrap:anywhere}
    th {position:sticky;top:0;background:var(--soft)}
    textarea {font:13px/1.45 monospace;resize:vertical;min-height:105px}
    output {display:block;white-space:pre-wrap;overflow-wrap:anywhere;font-weight:600}
    output:not(:empty) {padding:10px 0} output.error {color:var(--klab-danger,#ae2019)}
    ::selection {background:#c9e6ff;color:#152735}
  `)
  const shell = el("div",root)
  const result = el("output",root)
  result.setAttribute("aria-live","polite")
  function message(text, error=false) {
    result.textContent = text
    result.className = error ? "error" : ""
  }
  const row = parent => el("div",parent,null,"row")
  const grid = parent => el("div",parent,null,"grid")
  const note = (parent,text) => el("p",parent,text)
  const title = (parent,text) => el("h3",parent,text)
  function action(parent,label,fn) {
    const button = el("button",parent,label)
    button.type = "button"
    button.onclick = fn
    return button
  }
  function change(fn) { fn(); commit(); render() }
  function field(parent,label,value,fn,choices=null,hint="",type="text") {
    const wrap = el("label", parent, label)
    const input = el(choices ? "select" : "input",wrap)
    if (choices) {
      const entries = Array.isArray(choices) ? choices.map(v=>[v,v]) : Object.entries(choices)
      for (const [k,v] of entries) input.add(new Option(v || "Choose…", k))
      if (value != null && !entries.some(([k])=>k===String(value))) input.add(new Option(value,value))
    } else {
      input.type = type
      input.placeholder = hint
    }
    input.value = value ?? ""
    input.setAttribute("aria-label",label)
    input[choices ? "onchange" : "oninput"] = () => {
      fn(input.value)
      commit()
      if (choices) render()
    }
    return input
  }
  const put = (obj,key,v) => { if (v === "" || v == null) delete obj[key]; else obj[key] = v }
  const text = (p,label,o,k,hint="") => field(p,label,o[k],v=>put(o,k,v),null,hint)
  const pick = (p,label,o,k,choices,def="") => field(p,label,o[k] ?? def,v=>put(o,k,v),choices)
  const flag = (p,label,o,k) => field(p,label,String(o[k] ?? false),v=>put(o,k,v==="true" ? true : null),{false:"No",true:"Yes"})
  const number = (p,label,o,k,def) => field(p,label,o[k] ?? def,v=>put(o,k,v==="" ? null : Number(v)),null,"","number")
  const split = v => v.split(",").map(x=>x.trim()).filter(Boolean)
  const list = (p,label,o,k) => field(p,label,(o[k] || []).join(", "),v=>put(o,k,split(v).length ? split(v) : null),null,"Separate with commas")
  function addName(p,label,obj,fn,strict=true) {
    const r = row(p)
    const name = field(r,label,"",()=>{})
    name.oninput = null
    action(r,"Add",()=>{
      const k=name.value.trim()
      if (!k || (strict && !aliases.test(k)) || own(obj,k) || own(Object.prototype,k) || k==="default")
        return message(strict ? "Choose an unused name starting with a lowercase letter. Use lowercase letters, digits and underscores." : "Choose another name.",true)
      change(()=>fn(k))
    })
  }
  function group(p,label,open=false) {
    const d = el("details",p)
    d.open = open
    el("summary",d,label)
    return d
  }
  const current = () => active ? profiles[active] : base
  const names = m => {
    const fields = m.fields || {}
    const used = new Set(Object.entries(fields).map(([k,f])=>f.from ?? k))
    return [...new Set([...Object.keys(fields),...columns.filter(c=>!used.has(c.position)&&!used.has(c.label))
      .map(c=>c.label).filter(n=>aliases.test(n)),m.unpivot?.into,m.unpivot?.value].filter(Boolean))]
  }
  function column(p,label,o,k,m) {
    const choices = names(m)
    if (choices.length) pick(p,label,o,k,["",...choices])
    else text(p,label,o,k,"Field alias")
  }
  function many(p,label,m,k,choices=names(m)) {
    const r=row(p)
    const entry=list(r,label,m,k)
    entry.onchange=()=>{
      if(k==="measures" && !m.measures?.includes(m.select)) {
        put(m,"select",m.measures?.[0])
        commit()
      }
      if (k==="measures" || k==="columns") render()
    }
    if (choices.length) field(r,"Add field","",v=>{
      if(v && !m[k]?.includes(v)) (m[k] ||= []).push(v)
      if(k==="measures" && m.measures?.length===1) m.select=m.measures[0]
    },["",...choices])
  }
  async function inspect(check) {
    if (pending || inactive || readOnly) return
    const id=revision
    pending=true
    message(check ? "Checking all profiles…" : "Reading columns…")
    try {
      const invocation = check ? {...options} : null
      if (check && tab!=="Try selection") for (const k of Object.keys(invocation)) delete invocation[k]
      if (check && active) invocation.profile = active
      if (invocation?.bind) invocation.bind=JSON.stringify(invocation.bind)
      const data = await preview(parameters(),invocation)
      if (disposed || id !== revision) return
      if (!data || data.problem) throw Error(data?.problem || "Preview unavailable")
      if (!check) {
        columns=data.columns
        render()
        message(columns.length+" columns · "+data.rows+(data.truncated ? " sample rows" : " rows"))
      } else {
        message(data.type+" · "+data.rows+" matching rows"+(data.coverage ? " · "+data.coverage : "")+
          "\n"+(data.invocation || "").replace(/^local:editor:draft:table/, "Your saved resource URN"))
      }
    } catch(e) { if (id===revision && !disposed) message(e.message,true) }
    finally { pending=false }
  }
  function addFields(m) {
    const fields=m.fields ||= dict()
    const used=new Set(Object.entries(fields).map(([k,f])=>f.from??k))
    for(const c of columns) {
      if (used.has(c.position)||used.has(c.label)) continue
      let k=c.label.toLowerCase().replace(/[^a-z0-9_]+/g,"_")
      if (!aliases.test(k)) k="col_"+c.position
      while(own(fields,k)||own(Object.prototype,k)) k+="_"+c.position
      const f=fields[k]={from:c.position}
      if (["number","integer","boolean"].includes(c.candidate)) f.type=c.candidate
    }
  }
  function suggest() {
    const m=current().mapping
    addFields(m)
    const keys=Object.keys(m.fields)
    const numeric=k=>["integer","number"].includes(m.fields[k]?.type)
    const x=keys.find(k=>["lon","longitude","x"].includes(k)&&numeric(k))
    const y=keys.find(k=>["lat","latitude","y"].includes(k)&&numeric(k))
    if (x && y) {
      m.space={x,y,crs:"EPSG:4326"}
      m.spread="sample"
    }
    const year=columns.find(c=>c.candidate==="year")
    if(year) m.time={year:keys.find(k=>m.fields[k].from===year.position)}
    const measures=keys.filter(k=>!["year","code","id",x,y].includes(k)
      && (numeric(k)||m.fields[k].type==="boolean"))
    if(measures.length) {m.measures=measures; m.select=measures[0]}
    tab="Mapping"
  }
  function sourcePage(p) {
    if (file) {
      note(p,initial.filename || "Attach a table file before reading columns.")
      const g=grid(p)
      if (adapter==="table.csv") {
        text(g,"Character set",source,"charset","UTF-8")
        field(g,"Delimiter",source.delimiter??",",v=>put(source,"delimiter",v),null,"Comma")
        text(g,"Quote character",source,"quote",'"')
        pick(g,"Decimal separator",source,"decimal",{".":"Point",",":"Comma"},".")
        action(row(p),"Use tab delimiter",()=>change(()=>source.delimiter="\t"))
      } else {
        field(g,"Worksheet by",typeof source.sheet==="string"?"name":"position",
          v=>{source.sheet=v==="position"?1:""},{position:"Position",name:"Name"})
        if (typeof source.sheet==="string") field(g,"Sheet name",source.sheet,v=>source.sheet=v)
        else number(g,"Sheet number",source,"sheet",1)
        text(g,"Cell range",source,"range","A1:F100")
        pick(g,"Formulas",source,"formulas",{reject:"Reject formulas",cached:"Use saved values"},"reject")
      }
      const layout=grid(p)
      number(layout,"Skip first rows",source,"skip",0)
      number(layout,"Header rows",source,"header",1)
      number(layout,"Ignore last rows",source,"footer",0)
      flag(layout,"Transpose",source,"transpose")
    } else {
      note(p,"Use names approved by the Resources administrator. Credentials stay on the service.")
      const g=grid(p)
      text(g,"Connection",source,"connection")
      if (adapter==="table.sdmx") {
        for(const k of ["agency","flow","version"]) text(g,k[0].toUpperCase()+k.slice(1),source,k)
        title(p,"Dimensions")
        for (const k of Object.keys(source.dimensions||{})) {
          const r=row(p)
          list(r,k,source.dimensions,k)
          action(r,"Remove",()=>change(()=>delete source.dimensions[k]))
        }
        addName(p,"Dimension code",source.dimensions||{},k=>(source.dimensions ||= dict())[k]=[],false)
      } else {
        if (adapter==="table.sql") field(g,"Operation",own(source,"view")?"view":"statement",v=>{
          delete source.view; delete source.statement; source[v]=""
        },{view:"View",statement:"Prepared statement"})
        const view=own(source,"view")
        field(g,view?"View name":"Statement name",source[view?"view":"statement"],v=>source[view?"view":"statement"]=v)
      }
    }
    action(row(p),"Read columns",()=>inspect(false))
    if (columns.length) {
      if (current().mode==="quality" && !Object.keys(current().mapping).some(k=>k!=="v")) {
        note(p,"Start with numeric and boolean measures. Check the proposed field types, year and coordinates. Point coordinates assume EPSG:4326.")
        action(row(p),"Suggest mapping",()=>change(suggest))
      } else note(p,"Check these columns before mapping. Reading again keeps your field choices.")
      const t=el("table",el("div",p,null,"scroll"))
      const h=el("tr",el("thead",t))
      for(const label of ["Position","Source column","Detected type","Missing"]) el("th",h,label)
      const b=el("tbody",t)
      for (const c of columns) {
        const tr=el("tr",b)
        for(const val of [c.position,c.label||"(blank)",c.candidate,c.missing]) el("td",tr,val??"—")
      }
    }
  }
  function fieldsPage(p,m) {
    note(p,"Aliases start with a lowercase letter. Use lowercase letters, digits and underscores. Choose a position for blank or duplicate headers.")
    if (columns.length && !m.unpivot) {
      action(row(p),"Add unmapped columns",()=>change(()=>{
        addFields(m)
      }))
    }
    for (const [k,f] of Object.entries(m.fields||{})) {
      const d=group(p,k+" · "+(f.type||"Automatic")+" · "+(f.from??k))
      const g=grid(d)
      field(g,"Match by",typeof f.from==="number"?"position":"label",v=>{
        if(v==="position") f.from=1; else delete f.from
      },{label:"Header",position:"Column number"})
      if (typeof f.from==="number") number(g,"Column number",f,"from",1)
      else text(g,"Header",f,"from",k)
      pick(g,"Field type",f,"type",{"":"Automatic",text:"Text",integer:"Integer",number:"Number",boolean:"Boolean",concept:"Concept URN",date:"Date",instant:"Instant"})
      pick(g,"Value kind",f,"kind",{value:"Value",rate:"Rate",total:"Total"},"value")
      text(g,"Unit",f,"unit")
      text(g,"Date format",f,"format","yyyy-MM-dd")
      field(g,"Allow missing",String(f.nullable??""),v=>put(f,"nullable",v===""?null:v==="true"),{"":"Automatic",true:"Yes",false:"No"})
      title(d,"Normalize in order")
      for(const [i,step] of (f.normalize||[]).entries()) {
        const r=row(d)
        field(r,"Step "+(i+1),typeof step==="string"?step:"map",v=>f.normalize[i]=v==="map"?{map:""}:v,
          {trim:"Trim spaces",upper:"Uppercase",map:"Apply dictionary"})
        if(typeof step==="object") text(r,"Dictionary name",step,"map")
        action(r,"Remove step",()=>change(()=>f.normalize.splice(i,1)))
      }
      const buttons=row(d)
      action(buttons,"Add step",()=>change(()=>(f.normalize||=[]).push("trim")))
      action(buttons,"Remove field",()=>change(()=>delete m.fields[k]))
    }
    addName(p,"Field alias",m.fields||{},k=>(m.fields ||= dict())[k]={})
    list(p,"Missing values",m,"missing")
    const dictionaries=group(p,"Dictionaries")
    for(const [name,spec] of Object.entries(m.dictionaries||{})) {
      title(dictionaries,name)
      const g=grid(dictionaries)
      field(g,"Source",spec.entries?"inline":"linked",v=>m.dictionaries[name]=v==="inline"?{entries:dict()}:{},
        {inline:"Enter pairs",linked:"Dictionary resource"})
      if(spec.entries) {
        for(const k of Object.keys(spec.entries)){
          const r=row(dictionaries)
          text(r,k,spec.entries,k)
          action(r,"Remove pair",()=>change(()=>delete spec.entries[k]))
        }
        addName(dictionaries,"Source value",spec.entries,k=>spec.entries[k]="",false)
      } else {
        text(g,"Resource URN",spec,"resource")
        text(g,"Key column",spec,"key")
        text(g,"Value column",spec,"value")
      }
      action(row(dictionaries),"Remove dictionary",()=>change(()=>delete m.dictionaries[name]))
    }
    addName(dictionaries,"Dictionary name",m.dictionaries||{},k=>(m.dictionaries ||= dict())[k]={entries:dict()})
  }
  function axis(p,m,spatial,quality) {
    const key=spatial?"space":"time", a=m[key]
    title(p,spatial?"Space":"Time")
    const kind = !a ? "" : a.join ? "join" : spatial ? a.bbox?"bbox":a.wkt!=null?"wkt":"xy"
        : a.year!=null?"calendar":a.instant!=null?"instant":"period"
    const choices=spatial?{"":"Unbound",xy:"Point coordinates",wkt:"WKT geometry",bbox:"Bounding box",join:"Linked resource"}
        : {"":"Unbound",calendar:"Calendar",instant:"Instant or date",period:"Start and end",join:"Linked resource"}
    const g=grid(p)
    field(g,spatial?"Spatial match":"Time match",kind,v=>{
      if(!v) {delete m[key]; if(spatial) delete m.spread; return}
      if(m.broadcast) m.broadcast=m.broadcast.filter(b=>b!==key)
      if(v==="join") m[key]={join:{on:[["",""]]}}
      else if(spatial) m.space={crs:"EPSG:4326",...(v==="bbox"?{bbox:["","","",""]}:v==="wkt"?{wkt:""}:{x:"",y:""})}
      else m.time=v==="calendar"?{year:""}:v==="instant"?{instant:""}:{start:"",end:""}
    },choices)
    if(!a) {
      if(quality) field(g,"Broadcast across "+key,m.broadcast?.includes(key)?"yes":"no",v=>{
        const values=new Set(m.broadcast)
        if(v==="yes") values.add(key); else values.delete(key)
        put(m,"broadcast",values.size?[...values]:null)
      },{no:"No",yes:"Yes"})
      return
    }
    if(kind==="join") {
      const join=a.join
      text(g,"Resource URN",join,"resource")
      pick(g,"No match",join,"unmatched",{inner:"Skip",error:"Report error"},"inner")
      if(spatial) pick(g,"Multiple matches",join,"multiple",{unique:"Require one",union:"Combine shapes"},"unique")
      for(const [i,pair] of (join.on||[]).entries()) {
        const r=row(p)
        column(r,"Table field",pair,0,m)
        text(r,"Feature property",pair,1)
        action(r,"Remove pair",()=>change(()=>join.on.splice(i,1)))
      }
      action(row(p),"Add join pair",()=>change(()=>(join.on||=[]).push(["",""])))
    } else if (spatial) {
      text(g,"Coordinate system",a,"crs","EPSG:4326")
      if(kind==="bbox") ["West","South","East","North"].forEach((label,i)=>column(g,label,a.bbox,i,m))
      else if(kind==="xy") {column(g,"X / longitude",a,"x",m); column(g,"Y / latitude",a,"y",m)}
      else column(g,"Geometry field",a,"wkt",m)
    } else {
      for(const k of kind==="calendar"?["year","month","day"]:kind==="instant"?["instant"]:["start","end"])
        column(g,k[0].toUpperCase()+k.slice(1),a,k,m)
      if(kind!=="calendar") text(g,"Time format",a,"format")
      pick(g,"Time policy",a,"policy",{physical:"Physical",logical:"Logical"},"physical")
      if(a.policy==="logical") list(g,"Series fields",a,"series")
    }
    if(!spatial) {
      text(g,"Time zone",a,"zone","UTC")
      if(quality&&a.policy!=="logical") flag(g,"Repeat within period",a,"repeat")
    } else if(quality) pick(g,"Spatial distribution",m,"spread",{exact:"Exact",sample:"Sample",intersect:"Intersect",allocate:"Allocate totals"},"exact")
  }
  function mappingPage(p,m,mode) {
    const quality=mode==="quality"
    if(quality) {
      many(p,"Measures",m,"measures")
      const g=grid(p)
      pick(g,"Default measure",m,"select",["",...(m.measures||[])])
      pick(g,"Reduce overlapping values",m,"reduce",{unique:"Require one",sum:"Sum",mean:"Mean",min:"Minimum",max:"Maximum",areaMean:"Area-weighted mean",durationMean:"Time-weighted mean"},"unique")
      note(p,"Declare boolean and concept measures under Fields. They require one value per cell and no unit.")
    }
    if(mode==="objects"||quality) {
      many(p,quality?"Row key":"Identifier fields",m,"key")
      if(!quality) {
        column(p,"Name field",m,"name",m)
        many(p,"Metadata fields",m,"metadata")
        flag(p,"Clip to context",m,"clip")
      }
      axis(p,m,true,quality); axis(p,m,false,quality)
      const d=group(p,"Reshape wide columns")
      if(m.unpivot) {
        text(d,"Header pattern with one capture",m.unpivot,"pattern","^rain_([0-9]+)$")
        text(d,"Field for captured label",m.unpivot,"into")
        text(d,"Field for values",m.unpivot,"value")
        action(row(d),"Keep original columns",()=>change(()=>delete m.unpivot))
      } else action(row(d),"Unpivot columns",()=>change(()=>m.unpivot={}))
    } else if(mode==="dictionary") {
      many(p,"Single key field",m,"key")
      column(p,"Value field",m,"value",m)
    } else if(mode==="lookup") {
      many(p,"Ordered columns",m,"columns")
      text(p,"Wildcard token",m,"wildcard")
      const g=grid(p)
      for (const k of m.columns||[]) {
        field(g,k+" classifier",m.classifiers?.[k]||"",v=>put(m.classifiers ||= dict(),k,v),
          {"":"Field type",concept:"Concept",interval:"Interval"})
      }
    } else {
      const g=grid(p)
      column(g,"Numeric code",m,"code",m)
      column(g,"Concept URN",m,"concept",m)
      column(g,"Color",m,"color",m)
      text(g,"Root concept",m,"root")
    }
  }
  function filters(p,m,o,k,allowed=names(m)) {
    const values=o[k]||{}
    for(const [name,value] of Object.entries(values)) {
      const r=row(p), type=m.fields?.[name]?.type || (m.measures?.includes(name)||[m.time?.year,m.time?.month,m.time?.day,m.space?.x,m.space?.y,...(m.space?.bbox||[])].includes(name)?"number":"text")
      const convert=v=>["integer","number"].includes(type)&&v.trim()&&Number.isFinite(+v)?+v:
          type==="boolean"&&["true","false"].includes(v)?v==="true":v
      const op=Array.isArray(value)?"any":typeof value==="object"?"range":"eq"
      field(r,name,op,v=>values[name]=v==="any"?[]:v==="range"?{}:"",{eq:"Equals",any:"One of",range:"Range"})
      if(op==="range") for(const [key,label] of [["gt","Above"],["gte","At least"],["lt","Below"],["lte","At most"]])
        field(r,label,value[key],v=>put(value,key,convert(v)))
      else field(r,op==="eq"?"Value":"Values",op==="any"?value.join(", "):value,
        v=>values[name]=op==="any"?split(v).map(convert):convert(v),null,op==="any"?"Separate with commas":type)
      action(r,"Remove",()=>change(()=>delete values[name]))
    }
    const add=name=>{if(name&&!own(values,name)) (o[k] ||= dict())[name]=""}
    if(allowed.length) field(row(p),"Filter field","",add,["",...allowed.filter(name=>!own(values,name))])
    else if(k!=="bind") addName(p,"Filter field",values,add)
  }
  function filterPage(p,m,mode) {
    if(mode!=="codes") many(p,"Fields available to models",m,"bindable")
    title(p,"Always apply")
    filters(p,m,m,"where")
    title(p,"Named selections")
    const slices=Object.keys(m.slices||{})
    for(const name of slices) {
      const d=group(p,name)
      filters(d,m,m.slices,name)
      action(row(d),"Remove selection",()=>change(()=>{
        delete m.slices[name]; if(m.slice===name) delete m.slice
      }))
    }
    addName(p,"Selection name",m.slices||{},k=>{(m.slices ||= dict())[k]=dict(); m.slice ||= k})
    if(slices.length) pick(p,"Default selection",m,"slice",["",...slices])
  }
  function render() {
    const open = Array.from(shell.querySelectorAll("details"),d=>d.open)
    const previous=shell.dataset.page
    shell.replaceChildren()
    const header=row(shell)
    if(!issue) {
      const currentProfile=current()
      field(header,"Profile",active,v=>{active=v;options={};revision++;message("")},
        {"":"Default",...Object.fromEntries(Object.keys(profiles).map(n=>[n,n]))}).onchange = e=>{
          active=e.target.value; options={}; revision++; message(""); tab="Mapping"; render()
        }
      const mode=field(header,"Use as",currentProfile.mode,()=>{},modes)
      mode.disabled=readOnly||inactive
      mode.onchange=()=>{
        const next=mode.value
        const update=()=>change(()=>{
          currentProfile.mode=next
          currentProfile.mapping={}
          options={}; tab="Mapping"
        })
        mode.value=currentProfile.mode
        if(Object.keys(currentProfile.mapping).length===0) return update()
        const confirm=row(shell)
        note(confirm,"Switching to "+modes[next]+" clears this profile’s mapping.")
        action(confirm,"Switch and clear",update)
        action(confirm,"Keep mapping",()=>confirm.remove())
        shell.insertBefore(confirm,header.nextSibling)
        mode.disabled=true
        confirm.lastChild.onclick=()=>{mode.disabled=false;confirm.remove()}
      }
      if(!readOnly && !inactive) {
        const d=group(shell,"Manage profiles")
        note(d,"Add another interpretation of the same source. Each profile has its own fields, mapping and filters.")
        addName(d,"Profile name",profiles,k=>{
          profiles[k]={mode:"quality",mapping:{}}
          active=k;tab="Mapping";options={}
        })
        if(active) {
          const remove=action(row(d),"Remove "+active,()=>{
            remove.textContent="Confirm removal"
            remove.onclick=()=>change(()=>{delete profiles[active];active="";options={};tab="Mapping"})
          })
        }
      }
    }
    const nav=el("nav",shell)
    nav.setAttribute("aria-label","Table setup")
    const tabs=issue?["Advanced"]:["Source",...(current().mode==="dictionary"?[]:["Fields"]),"Mapping",
        ...(current().mode==="dictionary"?[]:["Filters"]),"Try selection","Advanced"]
    if(!tabs.includes(tab)) tab="Mapping"
    for(const name of tabs) {
      const b=action(nav,name,()=>{tab=name;render()})
      b.setAttribute("aria-pressed",String(name===tab))
    }
    const body=el("fieldset",shell)
    body.disabled=inactive||readOnly
    shell.dataset.page=active+"/"+tab
    if(tab==="Advanced") {
      note(body,"Stored settings for all profiles. Apply edits here before returning to the form.")
      if(issue) note(body,issue)
      const inputs={}
      for(const key of ["mode","source","mapping","profiles"]) {
        const wrap=el("label",body,key[0].toUpperCase()+key.slice(1))
        const input=inputs[key]=el(key==="mode"?"input":"textarea",wrap)
        input.value=params[key]??(key==="mode"?"quality":"{}")
        input.spellcheck=false
      }
      action(row(body),"Apply settings",()=>{
        const original=params
        params={...params,...Object.fromEntries(Object.entries(inputs).map(([k,v])=>[k,v.value]))}
        load()
        if(issue) {params=original;message(issue,true);load();return}
        active="";options={};commit();tab="Mapping";render()
      })
    } else {
      const {mapping:m,mode}=current()
      try {
        if(tab==="Source") sourcePage(body)
        if(tab==="Fields") fieldsPage(body,m)
        if(tab==="Mapping") mappingPage(body,m,mode)
        if(tab==="Filters") filterPage(body,m,mode)
        if(tab==="Try selection") {
          note(body,"Try a model call without changing the saved defaults. Check the selection to see its resource URN.")
          const g=grid(body)
          if(mode==="quality") pick(g,"Measure",options,"select",{"":"Profile default",...Object.fromEntries((m.measures||[]).map(k=>[k,k]))})
          if(m.slices) pick(g,"Selection",options,"slice",["",...Object.keys(m.slices)])
          if(m.bindable?.length) filters(body,m,options,"bind",m.bindable)
        }
        if(!readOnly) {
          const check=action(row(body),tab==="Try selection"?"Check selection":"Check table",()=>inspect(true))
          check.disabled=inactive
        }
      } catch {
        note(body,"This definition could not be displayed. Review the advanced settings before editing.")
      }
    }
    if(previous===shell.dataset.page) shell.querySelectorAll("details").forEach((d,i)=>{if(open[i]) d.open=true})
  }
  render()
  if(initial.autoRead && !readOnly && file && !issue) inspect(false)
  return {
    lock(value) { inactive=value; shell.inert=value },
    setFile(name) {
      revision++
      initial.filename=name
      columns=[]
      if(!issue && source.file && source.file!==name) {delete source.file;params=parameters();changed(params)}
      message("");render()
    },
    destroy() { disposed=true; revision++;root.replaceChildren() }
  }
}
