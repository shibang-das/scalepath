'use strict';
const $ = id => document.getElementById(id);
const esc = value => String(value).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const number = value => new Intl.NumberFormat('en', {maximumFractionDigits:2}).format(value);
let source = 'github', result = null;
const workload = () => ({dailyActiveUsers:Number($('users').value), requestsPerUserPerDay:Number($('requests').value), peakMultiplier:Number($('peak').value), latencyTargetMs:Number($('latency').value)});
function preview() { const w = workload(); $('demand').innerHTML = `${number(w.dailyActiveUsers * w.requestsPerUserPerDay / 86400 * w.peakMultiplier)} <small>req/s</small>`; }
['users','requests','peak'].forEach(id => $(id).addEventListener('input', preview));
document.querySelectorAll('[data-source]').forEach(button => button.addEventListener('click', () => {
  source = button.dataset.source;
  document.querySelectorAll('[data-source]').forEach(b => { b.classList.toggle('selected', b === button); b.setAttribute('aria-pressed', String(b === button)); });
  $('github-input').hidden = source !== 'github'; $('zip-input').hidden = source !== 'zip';
}));
$('archive').addEventListener('change', () => { $('file-name').textContent = $('archive').files[0]?.name || 'Files stay in memory during this request.'; });
$('analyze-form').addEventListener('submit', event => { event.preventDefault(); analyze(source); });
$('demo').addEventListener('click', () => { if ($('analyze-form').reportValidity()) analyze('demo'); });
function status(message, error = false) { $('status').hidden = false; $('status').classList.toggle('error', error); $('status').textContent = message; }
async function analyze(mode) {
  let options, endpoint;
  const w = workload();
  if (mode === 'zip') {
    const file = $('archive').files[0];
    if (!file) return status('Select a repository ZIP first.', true);
    if (file.size > 10 * 1024 * 1024) return status('The source ZIP must be at most 10 MB.', true);
    const form = new FormData(); form.append('file', file); Object.entries(w).forEach(([k,v]) => form.append(k,v));
    options = {method:'POST', body:form}; endpoint = '/api/analyze/zip';
  } else {
    let body = w;
    if (mode === 'github') {
      let repository = $('repository').value.trim().replace(/^https:\/\/github\.com\//, '').replace(/\/$/, '').replace(/\.git$/, '');
      if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repository)) return status('Enter owner/repository or a GitHub repository URL.', true);
      body = {repository, workload:w};
    }
    options = {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)}; endpoint = `/api/analyze/${mode}`;
  }
  $('analyze').disabled = $('demo').disabled = true;
  status('Reading source, mapping components, and retrieving relevant guidance…');
  const timeout = new AbortController(); const timer = setTimeout(() => timeout.abort(), 90000);
  try {
    const response = await fetch(endpoint, {...options, signal:timeout.signal});
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || `Analysis failed (HTTP ${response.status}).`);
    result = data; render(data); $('status').hidden = true;
  } catch (error) { status(error.name === 'AbortError' ? 'Analysis timed out. Try a smaller source ZIP.' : error.message, true); }
  finally { clearTimeout(timer); $('analyze').disabled = $('demo').disabled = false; }
}
function render(data) {
  const r = data.report, a = r.architecture;
  $('empty').hidden = true; $('results').hidden = false; $('repo-title').textContent = r.repository;
  $('metrics').innerHTML = [[a.filesAnalyzed,'source files'],[a.components.length,'components mapped'],[r.recommendations.length,'recommended next steps']].map(([n,label]) => `<div class="metric"><strong>${number(n)}</strong><span>${label}</span></div>`).join('');
  renderGraph(a);
  $('warnings').innerHTML = a.warnings.map(w => `<li>${esc(w)}</li>`).join('');
  $('scenarios').innerHTML = r.scenarios.map((s,i) => `<div class="scenario ${i===2?'selected':''}"><p>${esc(s.name)}</p><strong>${number(s.estimatedPeakRps)}</strong><small>ESTIMATED PEAK REQ/S</small></div>`).join('');
  $('recommendations').innerHTML = r.recommendations.length ? r.recommendations.map((rec,i) => `<article class="recommendation"><span class="confidence">${String(i+1).padStart(2,'0')} / ${esc(rec.confidence)}</span><h4>${esc(rec.title)}</h4><p>${esc(rec.guidance.recommendation)}</p><p>${rec.evidence.map(e=>`<code>${esc(e.path)}:${e.line}</code>`).join(' ')}</p><details><summary>Applicability, tradeoffs & validation</summary><p><strong>Applies when:</strong> ${esc(rec.guidance.appliesWhen)}</p><p><strong>Tradeoff:</strong> ${esc(rec.guidance.tradeoff)}</p><p><strong>Validate:</strong> ${esc(rec.guidance.validation)}</p><p><a href="${esc(rec.guidance.source)}" target="_blank" rel="noopener noreferrer">Engineering reference ↗</a></p><p>Retrieved context: ${rec.retrievedContext.map(c=>`${esc(c.rule.id)} (${c.score.toFixed(2)})`).join(', ')}</p></details></article>`).join('') : '<p class="help">No supported rule matched. This does not establish that the repository is ready to scale. Review coverage and runtime behavior.</p>';
  $('assumptions').innerHTML = r.assumptions.map(a => `<li>${esc(a)}</li>`).join(''); $('retrieval').textContent = r.retrievalMethod;
  $('change-notes').innerHTML = data.changeNotes.map(n=>`<li>${esc(n)}</li>`).join('');
  $('changed-files').innerHTML = data.changedFiles.map(f=>`<div>${esc(f)}</div>`).join(''); $('patch').textContent = data.patch;
  activateTab('architecture');
}
function renderGraph(a) {
  const graph = $('graph'); graph.replaceChildren();
  const web = a.components.some(c=>['client','external','library'].includes(c.kind));
  const kinds = web ? ['client','controller','service','external'] : ['controller','service','repository','database'];
  const nodes = [...a.components.filter(c=>kinds.includes(c.kind)),...a.components.filter(c=>!kinds.includes(c.kind))].slice(0,32);
  const columns = [[],[],[],[]];
  nodes.forEach(c=>{ let column=kinds.indexOf(c.kind); if(column<0)column=web?(c.kind==='library'?3:2):0; columns[column].push(c); });
  const height = Math.max(245, ...columns.map(c=>c.length*88+40)); graph.style.height = `${height}px`;
  const width = 650, positions = new Map();
  columns.forEach((items,col)=>items.forEach((c,row)=>positions.set(c.id,{x:18+col*160,y:25+row*88})));
  const ns = 'http://www.w3.org/2000/svg', svg = document.createElementNS(ns,'svg'); svg.setAttribute('width',width); svg.setAttribute('height',height); svg.setAttribute('aria-hidden','true');
  a.edges.forEach(e=>{const from=positions.get(e.from),to=positions.get(e.to);if(!from||!to)return;const path=document.createElementNS(ns,'path');const x1=from.x+135,y1=from.y+29,x2=to.x,y2=to.y+29;path.setAttribute('d',`M${x1},${y1} C${x1+25},${y1} ${x2-25},${y2} ${x2},${y2}`);path.setAttribute('stroke','#a6b99b');path.setAttribute('fill','none');path.setAttribute('stroke-width','1.3');svg.append(path);});
  graph.append(svg);
  if (!nodes.length) { const p=document.createElement('p');p.className='help';p.style.padding='25px';p.textContent='No supported Java class or interface declarations were mapped.';graph.append(p); }
  nodes.forEach(c=>{const p=positions.get(c.id),b=document.createElement('button');b.type='button';b.className=`graph-node ${c.kind}`;b.style.left=`${p.x}px`;b.style.top=`${p.y}px`;b.innerHTML=`<strong>${esc(c.name)}</strong><span>${esc(c.kind)}</span>`;b.addEventListener('click',()=>{
    $('evidence-detail').textContent=`${c.evidence.path}:${c.evidence.line} — ${c.evidence.detail}`;
    const repo=result.report.repository;
    if (/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repo)) { const link=document.createElement('a');link.href=`https://github.com/${repo}/blob/HEAD/${c.evidence.path.split('/').map(encodeURIComponent).join('/')}#L${c.evidence.line}`;link.textContent='Open source on GitHub (current HEAD) ↗';link.target='_blank';link.rel='noopener noreferrer';$('evidence-detail').append(link); }
  });graph.append(b);});
  $('evidence-detail').textContent = a.components.length > 32 ? 'Showing the first 32 components. Full graph is in the report.' : 'Select a component to inspect its evidence. Full graph is included in the report.';
}
function activateTab(name) { document.querySelectorAll('[data-tab]').forEach(b=>b.classList.toggle('active',b.dataset.tab===name)); ['architecture','scaling','changes'].forEach(t=>$(`tab-${t}`).hidden=t!==name); }
document.querySelectorAll('[data-tab]').forEach(b=>b.addEventListener('click',()=>activateTab(b.dataset.tab)));
function save(blob,name) { const url=URL.createObjectURL(blob),a=document.createElement('a');a.href=url;a.download=name;a.click();setTimeout(()=>URL.revokeObjectURL(url),1000); }
$('download').addEventListener('click',()=>{if(result)save(new Blob([Uint8Array.from(atob(result.bundleBase64),c=>c.charCodeAt(0))],{type:'application/zip'}),'scalepath-review.zip');});
$('download-mermaid').addEventListener('click',()=>{if(result)save(new Blob([result.report.architecture.mermaid],{type:'text/plain'}),'architecture.mmd');});
preview();
