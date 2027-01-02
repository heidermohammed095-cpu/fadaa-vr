// واجهة المدير
const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => [...el.querySelectorAll(s)];
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const fmt = (n) => (n || 0).toLocaleString('ar-IQ');
const pw = () => localStorage.getItem('mudeer-pw') || '';

let state = null;
let currentJob = null;
let jobTimer = null;
let jobSubtab = 'result';
let attachment = '';

async function api(path, opts = {}) {
  const res = await fetch(path, {
    ...opts,
    headers: { 'Content-Type': 'application/json', 'x-mudeer-password': pw(), ...(opts.headers || {}) },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
  });
  if (res.status === 401) {
    const p = prompt('كلمة سر البرنامج:');
    if (p !== null) { localStorage.setItem('mudeer-pw', p); return api(path, opts); }
  }
  const data = await res.json().catch(() => ({}));
  if (!res.ok) throw new Error(data.error || res.statusText);
  return data;
}

function toast(msg) {
  const t = $('#toast');
  t.textContent = msg;
  t.classList.add('show');
  clearTimeout(t._h);
  t._h = setTimeout(() => t.classList.remove('show'), 3500);
}

// ---------------- التبويبات ----------------
function showTab(name) {
  $$('nav button').forEach((b) => b.classList.toggle('on', b.dataset.tab === name));
  $$('.tab').forEach((t) => t.classList.toggle('on', t.id === `tab-${name}`));
  if (name === 'jobs') { if (!currentJob) loadJobs(); }
  if (name === 'models') loadModels();
  if (name === 'settings') fillSettings();
  location.hash = name === 'jobs' && currentJob ? `job=${currentJob}` : name;
}
$$('nav button').forEach((b) => b.addEventListener('click', () => {
  if (b.dataset.tab === 'jobs') closeJob();
  showTab(b.dataset.tab);
}));

// ---------------- الحالة العامة ----------------
async function loadState() {
  state = await api('/api/state');
  const s = state.settings;
  const depthSel = [$('#depth'), $('#defDepth')];
  for (const sel of depthSel) {
    sel.innerHTML = Object.entries(s.depths).map(([k, d]) => `<option value="${k}">${esc(d.label)}</option>`).join('');
  }
  $('#depth').value = s.depth;
  $('#review').value = s.claudeReview;
  depthInfo();
  $('#headline').textContent = `${state.claude ? 'Claude' : 'مدير مجاني'} يدير ${fmt(state.readyModels)} نموذج جاهز`;
  const w = $('#setup-warning');
  const msgs = [];
  if (!state.readyModels) msgs.push('ماكو ولا نموذج مجاني جاهز. روح للإعدادات وحط مفتاح واحد على الأقل (أسهل شي Google AI Studio أو OpenRouter أو Groq)، أو شغّل الوضع التجريبي، وبعدين اضغط «اكتشاف النماذج».');
  if (!state.claude) msgs.push('ماكو مفتاح Claude، فراح يدير أقوى نموذج مجاني بمكانه. النتائج تكون أحسن مع Claude.');
  w.innerHTML = msgs.map((m) => `<p>⚠ ${esc(m)}</p>`).join('');
  w.classList.toggle('hidden', !msgs.length);
}

function depthInfo() {
  const d = state.settings.depths[$('#depth').value];
  if (!d) return;
  $('#depth-info').textContent = `كل قطعة يكتبها ${d.workers} نموذج، ${d.judges ? `ويحكّمها ${d.judges}` : 'بدون تحكيم'}، حجم القطعة ${d.chunkWords} كلمة${d.merge ? '، مع دمج أفضل النسخ' : ''}${d.refine ? `، و${d.refine} جولة نقد وتصحيح` : ''}.`;
}
$('#depth').addEventListener('change', depthInfo);

// ---------------- طلب جديد ----------------
$('#files').addEventListener('change', async (e) => {
  const parts = [];
  for (const f of e.target.files) {
    const text = await f.text();
    parts.push(`===== ملف: ${f.name} =====\n${text}`);
  }
  attachment = parts.join('\n\n');
  $('#files-info').textContent = e.target.files.length ? `${e.target.files.length} ملف، ${fmt(attachment.length)} حرف` : '';
});

$('#go').addEventListener('click', async () => {
  const request = $('#req').value.trim();
  if (!request) return toast('اكتب طلبك أولًا');
  $('#go').disabled = true;
  try {
    const r = await api('/api/jobs', { method: 'POST', body: { request, attachment, depth: $('#depth').value, claudeReview: $('#review').value } });
    $('#req').value = '';
    attachment = '';
    $('#files').value = '';
    $('#files-info').textContent = '';
    openJob(r.id);
  } catch (e) {
    toast(e.message);
  } finally {
    $('#go').disabled = false;
  }
});

// ---------------- المهام ----------------
const STATUS = { queued: 'بالانتظار', running: 'شغالة', done: 'خلصت', error: 'خطأ', stopped: 'متوقفة' };

async function loadJobs() {
  const list = await api('/api/jobs');
  $('#job-list').innerHTML = list.length
    ? list.map((j) => `
      <div class="card job-item" data-id="${j.id}">
        <div><b>${esc(j.title)}</b><div class="muted">${new Date(j.createdAt).toLocaleString('ar-IQ')} · ${esc(j.phase)} · ${fmt(j.progress?.done)}/${fmt(j.progress?.total)} قطعة · ${fmt((j.usage?.freeIn || 0) + (j.usage?.freeOut || 0))} توكن مجاني</div></div>
        <span class="badge ${j.status}">${STATUS[j.status] || j.status}</span>
      </div>`).join('')
    : '<div class="card muted">ماكو مهام بعد.</div>';
  $$('.job-item').forEach((el) => el.addEventListener('click', () => openJob(el.dataset.id)));
}

function closeJob() {
  currentJob = null;
  clearTimeout(jobTimer);
  $('#job-view').classList.add('hidden');
  $('#job-list').classList.remove('hidden');
}

function openJob(id) {
  currentJob = id;
  jobSubtab = 'result';
  $('#job-list').classList.add('hidden');
  $('#job-view').classList.remove('hidden');
  $('#job-view').innerHTML = '<div class="card muted">يحمّل...</div>';
  showTab('jobs');
  refreshJob();
}

async function refreshJob() {
  clearTimeout(jobTimer);
  if (!currentJob) return;
  let j;
  try {
    j = await api(`/api/jobs/${currentJob}`);
  } catch (e) {
    $('#job-view').innerHTML = `<div class="card">${esc(e.message)}</div>`;
    return;
  }
  renderJob(j);
  if (j.status === 'running' || j.status === 'queued') jobTimer = setTimeout(refreshJob, 2500);
}

function fileUrl(id, rel, download) {
  const q = new URLSearchParams();
  if (pw()) q.set('p', pw());
  if (download) q.set('download', '1');
  return `/api/jobs/${id}/file/${rel.split('/').map(encodeURIComponent).join('/')}?${q}`;
}

function renderJob(j) {
  const pct = j.progress?.total ? Math.round((j.progress.done / j.progress.total) * 100) : 0;
  const u = j.usage || {};
  const v = $('#job-view');
  const scrollLog = $('.log', v)?.scrollTop;
  v.innerHTML = `
    <div class="card">
      <div class="row between">
        <button id="back">→ كل المهام</button>
        <div class="row">
          ${j.status === 'running' ? '<button id="stop">⏸ إيقاف</button>' : ''}
          ${['stopped', 'error'].includes(j.status) ? '<button id="resume">▶ كمّل</button>' : ''}
          <button id="del" class="danger">حذف</button>
        </div>
      </div>
      <h2>${esc(j.plan?.title || j.request.slice(0, 100))}</h2>
      <div class="row"><span class="badge ${j.status}">${STATUS[j.status]}</span><span class="muted">${esc(j.phase)}${j.planBy ? ` · الخطة من ${j.planBy === 'claude' ? 'Claude' : 'مدير مجاني'}` : ''}</span></div>
      ${j.error ? `<p style="color:var(--err)">${esc(j.error)}</p>` : ''}
      <div class="bar"><div style="width:${pct}%"></div></div>
      <div class="stats">
        <div class="stat"><b>${fmt(j.progress?.done)}/${fmt(j.progress?.total)}</b><span>قطعة</span></div>
        <div class="stat"><b>${fmt(u.calls)}</b><span>طلب للنماذج المجانية</span></div>
        <div class="stat"><b>${fmt(u.freeIn + u.freeOut)}</b><span>توكن مجاني</span></div>
        <div class="stat"><b>${fmt(u.claudeIn + u.claudeOut)}</b><span>توكن Claude</span></div>
        <div class="stat"><b>${fmt(u.models?.length)}</b><span>نموذج اشتغل</span></div>
      </div>
      ${j.plan?.summary ? `<p class="muted">${esc(j.plan.summary)}</p>` : ''}
      <div class="subtabs">
        <button data-st="result">النتيجة</button>
        <button data-st="chunks">القطع والنماذج</button>
        <button data-st="log">السجل</button>
        <button data-st="request">الطلب</button>
      </div>
      <div id="st-body"></div>
    </div>`;
  $('#back').onclick = () => { closeJob(); loadJobs(); };
  $('#stop')?.addEventListener('click', async () => { await api(`/api/jobs/${j.id}/stop`, { method: 'POST' }); toast('راح تتوقف بعد ما تخلص الطلبات الحالية'); });
  $('#resume')?.addEventListener('click', async () => { await api(`/api/jobs/${j.id}/resume`, { method: 'POST' }); refreshJob(); });
  $('#del').onclick = async () => { if (confirm('تحذف المهمة وكل نتائجها؟')) { await api(`/api/jobs/${j.id}`, { method: 'DELETE' }); closeJob(); loadJobs(); } };
  $$('.subtabs button', v).forEach((b) => {
    b.classList.toggle('on', b.dataset.st === jobSubtab);
    b.onclick = () => { jobSubtab = b.dataset.st; renderJob(j); };
  });
  const body = $('#st-body');
  if (jobSubtab === 'result') renderResult(j, body);
  if (jobSubtab === 'chunks') renderChunks(j, body);
  if (jobSubtab === 'log') {
    body.innerHTML = `<div class="log">${j.log.map((l) => `<div class="${l.level}"><time>${new Date(l.t).toLocaleTimeString('ar-IQ')}</time>${esc(l.msg)}</div>`).join('')}</div>`;
    const lg = $('.log', body);
    lg.scrollTop = scrollLog ?? lg.scrollHeight;
  }
  if (jobSubtab === 'request') {
    body.innerHTML = `<div class="md"><p>${esc(j.request).replace(/\n/g, '<br>')}</p>${j.attachmentLength ? `<p class="muted">مرفقات: ${fmt(j.attachmentLength)} حرف</p>` : ''}${j.digest ? `<details><summary>ملخص المرفقات</summary><pre>${esc(j.digest)}</pre></details>` : ''}</div>`;
  }
}

async function renderResult(j, body) {
  if (!j.result) {
    const done = (j.chunks || []).filter((c) => c.final);
    if (!done.length) { body.innerHTML = '<p class="muted">النتيجة تطلع هنا أول ما تخلص القطع...</p>'; return; }
    body.innerHTML = `<p class="muted">معاينة للقطع الجاهزة لحد هسه:</p><div class="md">${done.map((c) => `<h2>${esc(c.kind === 'code' ? c.file_path : c.title)}</h2>${c.kind === 'code' ? `<pre>${esc(c.final)}</pre>` : md(c.final, j.id)}`).join('')}</div>`;
    return;
  }
  const res = await fetch(fileUrl(j.id, j.result.markdown));
  const text = await res.text();
  body.innerHTML = `
    <div class="row">
      <a href="${fileUrl(j.id, j.result.markdown, true)}"><button>⬇ تنزيل النص (Markdown)</button></a>
      <a href="${fileUrl(j.id, j.result.zip, true)}"><button>⬇ تنزيل الكل (zip)</button></a>
      <button id="copy">نسخ النص</button>
      <span class="muted">${fmt(j.result.words)} كلمة${j.result.files?.length ? ` · ${fmt(j.result.files.length)} ملف كود` : ''}</span>
    </div>
    <div class="md">${md(text, j.id)}</div>`;
  $('#copy').onclick = () => { navigator.clipboard.writeText(text); toast('انسخ'); };
}

const CH_STATUS = { pending: 'بالانتظار', writing: 'تنكتب', judging: 'تتحكّم', merging: 'تندمج', refining: 'تتصحح', done: 'جاهزة', failed: 'فشلت' };

function renderChunks(j, body) {
  const chunks = j.chunks || [];
  if (!chunks.length) { body.innerHTML = '<p class="muted">المدير بعده يخطط...</p>'; return; }
  const open = new Set($$('details.chunk[open]', body).map((d) => d.dataset.id));
  body.innerHTML = chunks.map((c) => `
    <details class="chunk" data-id="${esc(c.id)}">
      <summary>
        <span class="badge ${c.status === 'done' ? 'done' : 'running'}">${CH_STATUS[c.status] || c.status}</span>
        <b>${esc(c.group ? c.group + ' ← ' : '')}${esc(c.kind === 'code' ? c.file_path : c.title)}</b>
        <span class="muted">${{ research: 'بحث', write: 'كتابة', code: 'كود', image: 'صورة' }[c.kind]}${c.finalModel ? ` · المعتمد: ${esc(c.finalModel)}` : ''}</span>
      </summary>
      <p class="muted"><b>البرومبت:</b> ${esc(c.instructions)}</p>
      ${(c.candidates || []).sort((a, b) => (b.score ?? -1) - (a.score ?? -1)).map((x) => `
        <div class="cand">
          <div class="row between"><b>${esc(x.label)}</b><span>${x.score !== null ? `درجة ${x.score}/10 · ` : ''}${fmt(x.outTok)} توكن · ${(x.ms / 1000).toFixed(1)} ث</span></div>
          ${x.reasons?.length ? `<div class="muted">${x.reasons.map(esc).join('<br>')}</div>` : ''}
          <details><summary>النص</summary>${c.kind === 'code' ? `<pre>${esc(x.text)}</pre>` : `<div class="md">${md(x.text, j.id)}</div>`}</details>
        </div>`).join('')}
      ${(c.images || []).map((im) => `<div class="cand"><b>${esc(im.model)}</b><br><img src="${fileUrl(j.id, im.file)}" style="max-width:100%;border-radius:8px"></div>`).join('')}
      ${c.notes?.length ? `<div class="muted">${c.notes.map(esc).join('<br>')}</div>` : ''}
    </details>`).join('');
  $$('details.chunk', body).forEach((d) => { if (open.has(d.dataset.id)) d.open = true; });
}

// ---------------- عارض Markdown بسيط (النص يتنظف قبل العرض) ----------------
function md(src, jobId) {
  const codeBlocks = [];
  let t = String(src || '').replace(/```[\w+#.-]*\n?([\s\S]*?)```/g, (_, code) => {
    codeBlocks.push(`<pre><code>${esc(code)}</code></pre>`);
    return `\u0000${codeBlocks.length - 1}\u0000`;
  });
  t = esc(t);
  const inline = (s) => s
    .replace(/!\[([^\]]*)\]\(([^)\s]+)\)/g, (_, alt, src2) => `<img alt="${alt}" src="${/^https?:/.test(src2) ? src2 : fileUrl(jobId, src2.replace(/&amp;/g, '&'))}">`)
    .replace(/\[([^\]]+)\]\((https?:[^)\s]+)\)/g, '<a href="$2" target="_blank" rel="noopener">$1</a>')
    .replace(/`([^`]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<b>$1</b>')
    .replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<i>$2</i>');
  const lines = t.split('\n');
  const out = [];
  let list = null;
  let para = [];
  const flush = () => {
    if (para.length) { out.push(`<p>${inline(para.join('<br>'))}</p>`); para = []; }
    if (list) { out.push(`</${list}>`); list = null; }
  };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    let m;
    if (/^\u0000\d+\u0000$/.test(line.trim())) { flush(); out.push(line.trim()); continue; }
    if ((m = line.match(/^(#{1,6})\s+(.*)/))) { flush(); out.push(`<h${m[1].length}>${inline(m[2])}</h${m[1].length}>`); continue; }
    if (/^\s*\|.*\|\s*$/.test(line) && /^\s*\|?[\s:-]+\|/.test(lines[i + 1] || '')) {
      flush();
      const row = (l) => l.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim());
      let html = `<table><tr>${row(line).map((c) => `<th>${inline(c)}</th>`).join('')}</tr>`;
      i += 2;
      while (i < lines.length && /^\s*\|.*\|\s*$/.test(lines[i])) { html += `<tr>${row(lines[i]).map((c) => `<td>${inline(c)}</td>`).join('')}</tr>`; i++; }
      i--;
      out.push(html + '</table>');
      continue;
    }
    if ((m = line.match(/^\s*[-*•]\s+(.*)/)) || (m = line.match(/^\s*\d+[.)]\s+(.*)/))) {
      const type = /^\s*\d/.test(line) ? 'ol' : 'ul';
      if (para.length) { out.push(`<p>${inline(para.join('<br>'))}</p>`); para = []; }
      if (list !== type) { if (list) out.push(`</${list}>`); out.push(`<${type}>`); list = type; }
      out.push(`<li>${inline(m[1])}</li>`);
      continue;
    }
    if (/^\s*(---|\*\*\*)\s*$/.test(line)) { flush(); out.push('<hr>'); continue; }
    if (/^&gt;\s?/.test(line)) { flush(); out.push(`<blockquote>${inline(line.replace(/^&gt;\s?/, ''))}</blockquote>`); continue; }
    if (!line.trim()) { flush(); continue; }
    if (list) { out.push(`</${list}>`); list = null; }
    para.push(line);
  }
  flush();
  return out.join('\n').replace(/\u0000(\d+)\u0000/g, (_, n) => codeBlocks[+n]);
}

// ---------------- النماذج ----------------
async function loadModels() {
  const [d] = await Promise.all([api('/api/models'), loadState()]);
  const st = state.stats;
  $('#model-count').textContent = `(${fmt(state.readyModels)} جاهز من ${fmt(state.totalModels)})`;
  $('#discovery').innerHTML = (d.discovery || []).map((x) => `<span class="chip ${x.ok ? '' : 'bad'}" title="${esc(x.error || '')}">${esc(x.provider)}: ${x.ok ? fmt(x.count) : 'فشل'}</span>`).join('')
    + Object.entries(d.providers).filter(([, s]) => s.coolingFor || s.badKey).map(([p, s]) => `<span class="chip bad">${esc(p)}: ${s.badKey ? 'المفتاح غلط' : `يرتاح ${s.coolingFor} ث`}</span>`).join('');
  $('#claude-usage').textContent = `Claude: ${fmt(st.claude.calls)} طلب، ${fmt(st.claude.inTok + st.claude.outTok)} توكن، تكلفة تقريبية $${st.claude.costUSD.toFixed(3)} · المجانيات: ${fmt(st.totals.calls)} طلب، ${fmt(st.totals.inTok + st.totals.outTok)} توكن`;
  const filter = $('#model-filter').value.trim().toLowerCase();
  const rows = d.models.filter((m) => !filter || (m.id + m.label).toLowerCase().includes(filter));
  $('#models-table').innerHTML = `
    <tr><th>#</th><th>النموذج</th><th>المزود</th><th>التقييم</th><th>متوسط درجة الحكام</th><th>طلبات</th><th>نجاح</th><th>توكنز</th><th>متوسط الوقت</th><th>السياق</th><th>مفعّل</th></tr>
    ${rows.map((m, i) => `
      <tr style="${m.ready ? '' : 'opacity:.45'}">
        <td class="num">${i + 1}</td>
        <td title="${esc(m.id)}">${esc(m.label)}${m.blockedFor ? ` <span class="chip bad">يرتاح ${Math.ceil(m.blockedFor / 60)} د</span>` : ''}</td>
        <td>${esc(m.provider)}</td>
        <td class="num">${m.rank}</td>
        <td class="num">${m.avgScore ?? '—'}${m.scoreN ? ` <span class="muted">(${m.scoreN})</span>` : ''}</td>
        <td class="num">${fmt(m.calls)}</td>
        <td class="num">${m.calls ? Math.round((m.ok / m.calls) * 100) + '%' : '—'}</td>
        <td class="num">${fmt(m.inTok + m.outTok)}</td>
        <td class="num">${m.avgMs ? (m.avgMs / 1000).toFixed(1) + ' ث' : '—'}</td>
        <td class="num">${fmt(m.context)}</td>
        <td><input type="checkbox" data-model="${esc(m.id)}" ${m.disabled ? '' : 'checked'}></td>
      </tr>`).join('')}`;
  $$('[data-model]').forEach((cb) => cb.addEventListener('change', () => api('/api/models/toggle', { method: 'POST', body: { id: cb.dataset.model, disabled: !cb.checked } })));
}
$('#model-filter').addEventListener('input', () => loadModels());
$('#discover').addEventListener('click', async () => {
  $('#discover').disabled = true;
  toast('أدور على النماذج عند كل المزودين...');
  try {
    const r = await api('/api/discover', { method: 'POST' });
    toast(`لقيت ${r.count} نموذج`);
    loadModels();
  } catch (e) { toast(e.message); }
  $('#discover').disabled = false;
});

// ---------------- الإعدادات ----------------
function fillSettings() {
  if (!state) return;
  const s = state.settings;
  $('[data-key="anthropic"]').value = s.keys.anthropic || '';
  $('#provider-keys').innerHTML = state.providers.filter((p) => p.id !== 'demo').map((p) => `
    <div class="prov">
      <div><b>${esc(p.name)} ${p.ready ? `<span class="chip">${fmt(p.models)} نموذج</span>` : ''}</b><small>${esc(p.note)}</small>${p.signup ? `<small><a href="${p.signup}" target="_blank" rel="noopener">سجّل واحصل على مفتاح ↗</a></small>` : ''}</div>
      <input type="password" data-key="${p.id}" value="${esc(s.keys[p.id] || '')}" placeholder="${p.needsKey ? 'المفتاح' : 'اختياري'}">
      <button data-test="${p.id}">اختبار</button>
      <div class="test-result" id="test-${p.id}"></div>
    </div>`).join('');
  $$('[data-test]').forEach((b) => b.addEventListener('click', async () => {
    const out = $(`#test-${b.dataset.test}`);
    out.textContent = 'يختبر...';
    try {
      const r = await api('/api/test-provider', { method: 'POST', body: { provider: b.dataset.test } });
      out.innerHTML = r.ok ? `<span style="color:var(--ok)">✔ ${esc(r.model)} جاوب: «${esc(r.reply)}» خلال ${(r.ms / 1000).toFixed(1)} ث</span>` : `<span style="color:var(--err)">✘ ${esc(r.model)}: ${esc(r.error)}</span>`;
    } catch (e) { out.innerHTML = `<span style="color:var(--err)">${esc(e.message)}</span>`; }
  }));
  for (const id of ['managerModel', 'managerEffort', 'claudeReview', 'maxContinues', 'imagesPerPrompt', 'cloudflareAccountId', 'ollamaUrl', 'explore']) $(`#${id}`).value = s[id] ?? '';
  $('#defDepth').value = s.depth;
  $('#useFreeManagerIfNoClaude').checked = s.useFreeManagerIfNoClaude;
  $('#demoMode').checked = s.demoMode;
  $('#password').value = '';
  $('#password').placeholder = s.hasPassword ? 'فيه كلمة سر (اكتب جديدة للتغيير)' : 'إذا تفتحه من جهاز ثاني';
  $('#explore-v').textContent = Math.round(s.explore * 100) + '%';
}
$('#explore').addEventListener('input', (e) => ($('#explore-v').textContent = Math.round(e.target.value * 100) + '%'));

$('#save').addEventListener('click', async () => {
  const keys = {};
  $$('[data-key]').forEach((i) => { if (!i.value.includes('•')) keys[i.dataset.key] = i.value.trim(); });
  const body = {
    keys,
    managerModel: $('#managerModel').value,
    managerEffort: $('#managerEffort').value,
    useFreeManagerIfNoClaude: $('#useFreeManagerIfNoClaude').checked,
    depth: $('#defDepth').value,
    claudeReview: $('#claudeReview').value,
    explore: +$('#explore').value,
    maxContinues: +$('#maxContinues').value,
    imagesPerPrompt: +$('#imagesPerPrompt').value,
    cloudflareAccountId: $('#cloudflareAccountId').value.trim(),
    ollamaUrl: $('#ollamaUrl').value.trim(),
    demoMode: $('#demoMode').checked,
  };
  const newPw = $('#password').value;
  if (newPw) body.password = newPw;
  try {
    await api('/api/settings', { method: 'POST', body });
    if (newPw) localStorage.setItem('mudeer-pw', newPw);
    toast('انحفظ. أدور على النماذج...');
    const r = await api('/api/discover', { method: 'POST' });
    toast(`انحفظ. لقيت ${r.count} نموذج`);
    await loadState();
    fillSettings();
  } catch (e) { toast(e.message); }
});

// ---------------- البداية ----------------
(async () => {
  try { await loadState(); } catch (e) { toast(e.message); }
  const h = location.hash.slice(1);
  if (h.startsWith('job=')) openJob(h.slice(4));
  else if (['jobs', 'models', 'settings'].includes(h)) showTab(h);
})();

window.addEventListener('hashchange', () => {
  const h = location.hash.slice(1);
  if (h.startsWith('job=') && h.slice(4) !== currentJob) openJob(h.slice(4));
});
