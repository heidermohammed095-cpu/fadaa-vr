// قلب البرنامج: ياخذ الطلب ويمشيه مرحلة مرحلة
// تلخيص المرفقات ← خطة المدير ← تقطيع أدق ← كتابة متوازية ← تحكيم ← دمج ← نقد وتصحيح ← صور ← مراجعة المدير ← تجميع
import fs from 'node:fs';
import path from 'node:path';
import { DEPTHS, getSettings } from './settings.js';
import { JOBS_DIR, jobDir, writeJSON, writeJSONDebounced } from './store.js';
import { pick, runChat, robustChat, recordScore, best } from './registry.js';
import { readyImageModels, generateImage } from './providers.js';
import { makePlan, review } from './manager.js';
import { uid, splitText, estimateTokens, extractJSON, extractCode, truncateTokens, shuffle, countWords } from './util.js';
import { makeZip } from './zip.js';

const jobs = new Map();
const running = new Set();

// ---------------- إدارة المهام ----------------
export function loadJobs() {
  for (const id of fs.readdirSync(JOBS_DIR)) {
    try {
      const j = JSON.parse(fs.readFileSync(path.join(JOBS_DIR, id, 'job.json'), 'utf8'));
      jobs.set(j.id, j);
    } catch {}
  }
  // نكمل المهام اللي انقطعت (مثلًا إذا الجهاز انطفى)
  for (const j of jobs.values()) {
    if (j.status === 'running' || j.status === 'queued') {
      log(j, 'أكمل المهمة من حيث توقفت بعد إعادة التشغيل');
      start(j);
    }
  }
}

export function listJobs() {
  return [...jobs.values()]
    .sort((a, b) => b.createdAt - a.createdAt)
    .map((j) => ({ id: j.id, title: j.plan?.title || j.request.slice(0, 80), status: j.status, phase: j.phase, createdAt: j.createdAt, progress: j.progress, usage: j.usage }));
}

export function getJob(id) {
  return jobs.get(id);
}

export function deleteJob(id) {
  const j = jobs.get(id);
  if (!j) return false;
  j.stopRequested = true;
  jobs.delete(id);
  fs.rmSync(path.join(JOBS_DIR, id), { recursive: true, force: true });
  return true;
}

export function createJob({ request, attachment = '', depth, claudeReview }) {
  const s = getSettings();
  const j = {
    id: uid('j'),
    createdAt: Date.now(),
    request,
    attachment,
    depth: DEPTHS[depth] ? depth : s.depth,
    claudeReview: claudeReview || s.claudeReview,
    status: 'queued',
    phase: 'انتظار',
    digest: null,
    plan: null,
    planBy: null,
    splitDone: false,
    chunks: [],
    reviewDone: false,
    review: null,
    result: null,
    progress: { done: 0, total: 0 },
    usage: { calls: 0, freeIn: 0, freeOut: 0, claudeIn: 0, claudeOut: 0, models: [] },
    log: [],
  };
  jobs.set(j.id, j);
  save(j, true);
  start(j);
  return j;
}

export function stopJob(id) {
  const j = jobs.get(id);
  if (!j) return false;
  j.stopRequested = true;
  log(j, 'طلب إيقاف...');
  return true;
}

export function resumeJob(id) {
  const j = jobs.get(id);
  if (!j || running.has(id)) return false;
  j.stopRequested = false;
  start(j);
  return true;
}

function start(j) {
  if (running.has(j.id)) return;
  running.add(j.id);
  run(j)
    .catch((e) => {
      if (j.stopRequested) {
        j.status = 'stopped';
        log(j, 'توقفت المهمة. تقدر تكملها بعدين من نفس المكان.');
      } else {
        j.status = 'error';
        j.error = e.message;
        log(j, `خطأ: ${e.message}`, 'error');
      }
    })
    .finally(() => {
      running.delete(j.id);
      save(j, true);
    });
}

function save(j, now = false) {
  const file = `jobs/${j.id}/job.json`;
  if (now) writeJSON(file, j);
  else writeJSONDebounced(file, () => j, 2000);
}

function log(j, msg, level = 'info') {
  j.log.push({ t: Date.now(), level, msg });
  if (j.log.length > 3000) j.log.splice(0, j.log.length - 3000);
  save(j);
}

function ctx(j) {
  const shouldStop = () => !!j.stopRequested;
  return {
    shouldStop,
    log: (m) => log(j, m),
    onTokens: (i, o) => {
      j.usage.calls++;
      j.usage.freeIn += i;
      j.usage.freeOut += o;
    },
  };
}

function noteModel(j, m) {
  if (!j.usage.models.includes(m.id)) j.usage.models.push(m.id);
}

function checkStop(j) {
  if (j.stopRequested) throw new Error('أوقفت المهمة');
}

// ---------------- المراحل ----------------
async function run(j) {
  j.status = 'running';
  const depth = DEPTHS[j.depth];
  const c = ctx(j);

  // 1. تلخيص المرفقات الطويلة بالتقطيع
  if (j.attachment && j.digest === null) {
    j.phase = 'تلخيص المرفقات';
    j.digest = await digestText(j, j.attachment, c);
    save(j, true);
  }
  checkStop(j);

  // 2. خطة المدير
  if (!j.plan) {
    j.phase = 'المدير يخطط';
    log(j, 'المدير يقرأ الطلب ويقطّع الشغل...');
    const r = await makePlan(j.request, j.digest, depth, c);
    j.plan = r.plan;
    j.planBy = r.by;
    if (r.by === 'claude') { j.usage.claudeIn += r.inTok; j.usage.claudeOut += r.outTok; }
    j.chunks = r.plan.chunks.map((ch, i) => ({ ...ch, order: i, group: null, status: 'pending', candidates: [], final: null, finalModel: null, notes: [] }));
    log(j, `الخطة (${r.by === 'claude' ? 'Claude' : 'مدير مجاني'}): ${j.chunks.length} قطعة. ${r.plan.summary}`);
    save(j, true);
  }
  checkStop(j);

  // 3. تقطيع أدق: القطع الكبيرة تتقسم لأجزاء أصغر بواسطة نماذج مجانية
  if (!j.splitDone) {
    j.phase = 'تقطيع أدق';
    await splitChunks(j, depth, c);
    j.splitDone = true;
    save(j, true);
  }
  checkStop(j);

  // 4. الكتابة والتحكيم والدمج
  j.phase = 'الكتابة';
  updateProgress(j);
  const textChunks = j.chunks.filter((ch) => ch.kind === 'research' || ch.kind === 'write');
  const codeChunks = j.chunks.filter((ch) => ch.kind === 'code');
  const imageChunks = j.chunks.filter((ch) => ch.kind === 'image');

  for (let pass = 1; pass <= 3; pass++) {
    await Promise.all([
      Promise.all(textChunks.map((ch) => safely(j, ch, () => processChunk(j, ch, depth, c)))),
      processCodeWaves(j, codeChunks, depth, c),
      Promise.all(imageChunks.map((ch) => safely(j, ch, () => processImage(j, ch, c)))),
    ]);
    checkStop(j);
    const failed = j.chunks.filter((ch) => ch.status !== 'done');
    if (!failed.length) break;
    log(j, `${failed.length} قطعة ما خلصت، أعيد المحاولة (جولة ${pass + 1})...`);
  }

  // 5. مراجعة المدير وتنفيذ تصحيحاته بالنماذج المجانية
  if (!j.reviewDone) {
    if (j.claudeReview !== 'none') {
      j.phase = 'مراجعة المدير';
      log(j, 'المدير يراجع العمل كله...');
      const assembled = forReview(j, j.claudeReview);
      const r = await review(j.plan, assembled, j.claudeReview, c);
      if (r.by === 'claude') { j.usage.claudeIn += r.inTok; j.usage.claudeOut += r.outTok; }
      j.review = { introduction: r.introduction, conclusion: r.conclusion, fixes: r.fixes, by: r.by };
      log(j, `المدير طلب ${r.fixes.length} تصحيح`);
      save(j, true);
      j.phase = 'تنفيذ التصحيحات';
      await Promise.all(r.fixes.map(async (f) => {
        const ch = j.chunks.find((x) => x.id === f.chunk_id);
        if (!ch || !ch.final || ch.kind === 'image') return;
        await applyFix(j, ch, f.instruction, c);
      }));
    }
    j.reviewDone = true;
    save(j, true);
  }

  // 6. التجميع
  j.phase = 'التجميع';
  assemble(j);
  j.status = 'done';
  j.phase = 'خلصت';
  log(j, `خلصت المهمة. ${j.usage.calls} طلب للنماذج المجانية، ${j.usage.freeIn + j.usage.freeOut} توكن مجاني، ${j.usage.claudeIn + j.usage.claudeOut} توكن Claude.`);
}

// قطعة وحدة تفشل ما توقف المهمة كلها
async function safely(j, ch, fn) {
  try {
    await fn();
  } catch (e) {
    if (j.stopRequested) throw e;
    ch.status = 'failed';
    ch.notes.push(`فشلت: ${e.message.slice(0, 150)}`);
    log(j, `القطعة "${ch.title}" فشلت: ${e.message.slice(0, 150)}`, 'error');
    console.error(e);
  }
}

function updateProgress(j) {
  j.progress = { done: j.chunks.filter((c) => c.status === 'done').length, total: j.chunks.length };
}

// ---------------- التلخيص بالتقطيع (map-reduce) ----------------
async function digestText(j, text, c, level = 0) {
  const tokens = estimateTokens(text);
  if (tokens <= 6000) return text;
  const pieces = splitText(text, 3000);
  log(j, `المرفق طويل (${tokens} توكن تقريبًا): قطّعته ${pieces.length} قطعة، كل وحدة يلخصها نموذج`);
  const sums = await Promise.all(pieces.map((p, i) => robustChat('research', [
    { role: 'system', content: 'أنت ملخِّص دقيق. تحافظ على كل الأرقام والأسماء والحقائق المهمة.' },
    { role: 'user', content: `طلب المستخدم: ${j.request}\n\nهذه القطعة ${i + 1} من ${pieces.length} من ملف مرفق. لخّص كل ما فيها مما يفيد الطلب، بنقاط مركزة:\n\n${p}` },
  ], { ...c, maxTokens: 1500 }).then((r) => { noteModel(j, r.model); return r.text; })));
  const joined = sums.map((s, i) => `[قطعة ${i + 1}]\n${s}`).join('\n\n');
  if (level < 3 && estimateTokens(joined) > 6000) return digestText(j, joined, c, level + 1);
  return joined;
}

// ---------------- التقطيع الأدق ----------------
async function splitChunks(j, depth, c) {
  const out = [];
  await Promise.all(j.chunks.map(async (ch) => {
    const big = (ch.kind === 'research' || ch.kind === 'write') && ch.target_words > depth.chunkWords * 1.3;
    if (!big) { out.push({ orig: ch.id, arr: [ch] }); return; }
    const n = Math.ceil(ch.target_words / depth.chunkWords);
    let parts = null;
    try {
      const r = await robustChat('judge', [
        { role: 'system', content: 'أنت محرر يخطط للكتابة. ترجع JSON صالح فقط.' },
        { role: 'user', content: `السياق العام: ${j.plan.global_context}\n\nهذا قسم من عمل كبير عنوانه "${j.plan.title}":\nعنوان القسم: ${ch.title}\nتعليماته: ${ch.instructions}\nطوله المطلوب: ${ch.target_words} كلمة\n\nقسّمه إلى ${n} أجزاء متتالية لا تتكرر، كل جزء حوالي ${depth.chunkWords} كلمة. لكل جزء اكتب عنوانًا وتعليمات كتابة مفصلة تحدد بالضبط ماذا يغطي وماذا يترك لغيره.\nأرجع JSON فقط: {"parts":[{"title":"...","instructions":"...","target_words":${depth.chunkWords}}]}` },
      ], { ...c, maxTokens: 3000, temperature: 0.3 });
      noteModel(j, r.model);
      parts = extractJSON(r.text)?.parts;
    } catch (e) {
      log(j, `تقطيع "${ch.title}" بالنماذج فشل، أقطعه بالتساوي`);
    }
    if (!Array.isArray(parts) || parts.length < 2) {
      parts = Array.from({ length: n }, (_, i) => ({ title: `${ch.title} (${i + 1}/${n})`, instructions: `الجزء ${i + 1} من ${n} من القسم. غطِّ الجزء رقم ${i + 1} فقط من المحتوى بالتسلسل المنطقي.`, target_words: depth.chunkWords }));
    }
    log(j, `"${ch.title}" انقسم ${parts.length} أجزاء`);
    out.push({ orig: ch.id, arr: parts.map((p, i) => ({
      ...ch,
      candidates: [],
      notes: [],
      depends_on: [...ch.depends_on],
      id: `${ch.id}.${i + 1}`,
      group: ch.title,
      title: p.title || `${ch.title} ${i + 1}`,
      instructions: `${ch.instructions}\n\nأنت تكتب الجزء ${i + 1} من ${parts.length} من هذا القسم فقط:\n${p.instructions || ''}`,
      target_words: +p.target_words || depth.chunkWords,
    })) });
  }));
  // نرجع الترتيب الأصلي
  const byId = new Map(out.map((o) => [o.orig, o.arr]));
  const result = [];
  for (const ch of j.chunks) result.push(...(byId.get(ch.id) || [ch]));
  result.forEach((ch, i) => (ch.order = i));
  j.chunks = result;
}

// ---------------- البرومبتات ----------------
function outline(j, current) {
  return j.chunks
    .filter((x) => x.kind !== 'image')
    .map((x) => `- ${x.group ? x.group + ' ← ' : ''}${x.title}${x.id === current.id ? '   ← (هذه قطعتك)' : ''}`)
    .join('\n');
}

function textMessages(j, ch) {
  const role = ch.kind === 'research' ? 'باحث' : 'كاتب';
  const words = ch.target_words || 300;
  return [
    {
      role: 'system',
      content: `أنت ${role} خبير ضمن فريق يكتب عملًا واحدًا كبيرًا. كل عضو يكتب قطعة واحدة فقط. اكتب قطعتك فقط: بدون مقدمة أو خاتمة للعمل كله، وبدون عنوان رئيسي (العنوان يُضاف تلقائيًا). استعمل Markdown (عناوين فرعية ###، قوائم، جداول إذا تفيد). كن دقيقًا: إذا ما متأكد من رقم أو معلومة قل ذلك صراحة بدل التأليف.`,
    },
    {
      role: 'user',
      content: `السياق العام للعمل:\n${j.plan.global_context}\n\nعنوان العمل: ${j.plan.title}\n\nخريطة العمل كاملة (حتى تعرف حدود قطعتك ولا تكرر غيرك):\n${outline(j, ch)}\n${j.digest ? `\nمعلومات من ملفات المستخدم:\n${truncateTokens(j.digest, 3000)}\n` : ''}\nقطعتك: ${ch.group ? ch.group + ' ← ' : ''}${ch.title}\nالتعليمات:\n${ch.instructions}\n\nالطول: حوالي ${words} كلمة.`,
    },
  ];
}

function codeMessages(j, ch) {
  const files = j.chunks.filter((x) => x.kind === 'code').map((x) => `- ${x.file_path}: ${x.title}`).join('\n');
  const deps = ch.depends_on
    .map((id) => j.chunks.find((x) => x.id === id))
    .filter((x) => x?.final)
    .map((x) => `### ${x.file_path}\n\`\`\`\n${truncateTokens(x.final, 2500)}\n\`\`\``)
    .join('\n\n');
  return [
    {
      role: 'system',
      content: 'أنت مبرمج خبير ضمن فريق يبني مشروعًا واحدًا. كل عضو يكتب ملفًا واحدًا. اكتب محتوى الملف المطلوب كاملًا وجاهزًا للتشغيل داخل كتلة كود واحدة، بدون شرح خارجها، وبدون اختصارات مثل "// باقي الكود هنا". التزم بالمواصفات المشتركة حرفيًا (أسماء الدوال والمسارات والتواقيع).',
    },
    {
      role: 'user',
      content: `المواصفات المشتركة للمشروع:\n${j.plan.global_context}\n\nملفات المشروع:\n${files}\n${deps ? `\nملفات جاهزة يعتمد عليها ملفك:\n${deps}\n` : ''}\nاكتب محتوى الملف ${ch.file_path}\nالمطلوب:\n${ch.instructions}`,
    },
  ];
}

function maxTokensFor(ch) {
  if (ch.kind === 'code') return 8000;
  return Math.max(1500, Math.min(8000, Math.round((ch.target_words || 300) * 2.6) + 500));
}

// ---------------- معالجة قطعة: كتابة متعددة ← تحكيم ← دمج ← نقد ----------------
async function processChunk(j, ch, depth, c) {
  if (ch.status === 'done') return;
  checkStop(j);
  ch.status = 'writing';
  const isCode = ch.kind === 'code';
  const kind = isCode ? 'code' : ch.kind;
  const messages = isCode ? codeMessages(j, ch) : textMessages(j, ch);
  const want = depth.workers === 1 ? 1 : Math.max(ch.workers || 1, depth.workers);
  const have = ch.candidates.length;

  if (have < want) {
    const exclude = ch.candidates.map((x) => x.model);
    const models = pick(kind, { count: want - have, exclude, needTokens: estimateTokens(messages.map((m) => m.content).join('')) + 1500 });
    const usedIds = [...exclude, ...models.map((m) => m.id)];
    log(j, `"${ch.title}": يكتبها ${models.map((m) => m.label).join('، ')}`);
    await Promise.all(models.map(async (m) => {
      let r;
      try {
        r = await runChat(m, messages, { ...c, maxTokens: maxTokensFor(ch) });
      } catch (e) {
        checkStop(j);
        log(j, `${m.label} فشل بـ "${ch.title}"، أبدّله`);
        try {
          r = await robustChat(kind, messages, { ...c, maxTokens: maxTokensFor(ch), exclude: usedIds });
          usedIds.push(r.model.id);
        } catch { return; }
      }
      noteModel(j, r.model);
      const text = isCode ? extractCode(r.text) : cleanSection(r.text, ch.title);
      ch.candidates.push({ model: r.model.id, label: r.model.label, text, ms: r.ms, inTok: r.inTok, outTok: r.outTok, score: null, reasons: [] });
      save(j);
    }));
  }
  if (!ch.candidates.length) {
    // ولا واحد نجح: نحاول مرة أخيرة بالطريقة العنيدة
    const r = await robustChat(kind, messages, { ...c, maxTokens: maxTokensFor(ch), attempts: 60 });
    noteModel(j, r.model);
    ch.candidates.push({ model: r.model.id, label: r.model.label, text: isCode ? extractCode(r.text) : cleanSection(r.text, ch.title), ms: r.ms, inTok: r.inTok, outTok: r.outTok, score: null, reasons: [] });
  }
  checkStop(j);

  // التحكيم
  if (ch.candidates.length > 1 && depth.judges > 0 && ch.candidates.some((x) => x.score === null)) {
    ch.status = 'judging';
    await judge(j, ch, depth, c);
  }
  const ranked = [...ch.candidates].sort((a, b) => (b.score ?? 0) - (a.score ?? 0));
  ch.final = ranked[0].text;
  ch.finalModel = ranked[0].label;

  // الدمج (للنصوص فقط: دمج كود من مبرمجين مختلفين يخرب أكثر مما يصلح)
  if (!isCode && depth.merge && ranked.length >= 2 && !ch.merged) {
    ch.status = 'merging';
    try {
      const top = ranked.slice(0, 3);
      const editor = best('write', []);
      const r = await robustChat('write', [
        { role: 'system', content: 'أنت محرر خبير. تدمج عدة نسخ في نسخة واحدة أفضل من كلها.' },
        { role: 'user', content: `المهمة الأصلية:\n${ch.instructions}\n\nعندك ${top.length} نسخ لنفس القطعة كتبها زملاؤك، مرتبة من الأفضل:\n\n${top.map((t, i) => `### النسخة ${i + 1}\n${truncateTokens(t.text, 3000)}`).join('\n\n')}\n\nادمجها في نسخة واحدة هي الأفضل: خذ أقوى الأفكار والمعلومات من كل نسخة، احذف التكرار والأخطاء، وحافظ على الطول المطلوب (حوالي ${ch.target_words || 300} كلمة) وتنسيق Markdown. بدون عنوان رئيسي. أرجع النص النهائي فقط.` },
      ], { ...c, prefer: editor, maxTokens: maxTokensFor(ch) });
      noteModel(j, r.model);
      if (countWords(r.text) > countWords(ranked[0].text) * 0.5) {
        ch.final = cleanSection(r.text, ch.title);
        ch.finalModel = `دمج بواسطة ${r.model.label}`;
      }
      ch.merged = true;
    } catch (e) {
      log(j, `دمج "${ch.title}" فشل، أعتمد أفضل نسخة`);
    }
  }

  // جولات النقد والتصحيح
  ch.refined = ch.refined || 0;
  while (ch.refined < depth.refine) {
    checkStop(j);
    ch.status = 'refining';
    await critiqueAndFix(j, ch, c);
    ch.refined++;
  }

  ch.status = 'done';
  updateProgress(j);
  log(j, `✔ "${ch.title}" جاهزة (${j.progress.done}/${j.progress.total})`);
  save(j);
}

async function judge(j, ch, depth, c) {
  const isCode = ch.kind === 'code';
  const cands = [...ch.candidates];
  const authors = cands.map((x) => x.model);
  const judges = pick('judge', { count: depth.judges, exclude: authors });
  const totals = cands.map(() => ({ sum: 0, n: 0 }));
  await Promise.all(judges.map(async (jm) => {
    const order = shuffle(cands.map((_, i) => i));
    const labels = order.map((_, k) => String.fromCharCode(65 + k));
    const body = order.map((ci, k) => `### النسخة ${labels[k]}\n${truncateTokens(cands[ci].text, 2500)}`).join('\n\n');
    const criteria = isCode
      ? 'صحة الكود، اكتماله (بدون أجزاء ناقصة)، التزامه بالمواصفات والتواقيع، جودته'
      : 'الدقة وعدم تأليف معلومات، الالتزام بالتعليمات وحدود القطعة، العمق والفائدة، الوضوح واللغة';
    const messages = [
      { role: 'system', content: 'أنت حَكَم صارم ومنصف. ترجع JSON صالح فقط.' },
      { role: 'user', content: `المهمة:\n${ch.instructions}\n${isCode ? `(الملف: ${ch.file_path})` : ''}\n\n${body}\n\nقيّم كل نسخة من 1 إلى 10 حسب: ${criteria}.\nأرجع JSON فقط: {"scores":[{"label":"A","score":7,"reason":"سبب قصير"}]}` },
    ];
    let r;
    try {
      r = await runChat(jm, messages, { ...c, maxTokens: 1500, temperature: 0.2, continues: 1 });
    } catch {
      try { r = await robustChat('judge', messages, { ...c, maxTokens: 1500, temperature: 0.2, exclude: [...authors, jm.id], continues: 1 }); } catch { return; }
    }
    noteModel(j, r.model);
    const scores = extractJSON(r.text)?.scores;
    if (!Array.isArray(scores)) return;
    for (const s of scores) {
      const k = labels.indexOf(String(s.label).trim().toUpperCase());
      const sc = +s.score;
      if (k === -1 || !(sc >= 1 && sc <= 10)) continue;
      const ci = order[k];
      totals[ci].sum += sc;
      totals[ci].n++;
      cands[ci].reasons.push(`${r.model.label}: ${sc} — ${String(s.reason || '').slice(0, 200)}`);
    }
  }));
  cands.forEach((cand, i) => {
    if (totals[i].n) {
      cand.score = +(totals[i].sum / totals[i].n).toFixed(2);
      recordScore(cand.model, ch.kind, cand.score);
    } else cand.score = 0;
  });
}

async function critiqueAndFix(j, ch, c) {
  const isCode = ch.kind === 'code';
  let issues = [];
  try {
    const r = await robustChat('judge', [
      { role: 'system', content: 'أنت مراجع دقيق جدًا. ترجع JSON صالح فقط.' },
      { role: 'user', content: `المهمة:\n${ch.instructions}\n${isCode ? `\nالمواصفات المشتركة:\n${truncateTokens(j.plan.global_context, 1500)}\n` : ''}\nالنص:\n${truncateTokens(ch.final, 4000)}\n\nراجع النص مقابل المهمة. اذكر المشاكل الحقيقية فقط (${isCode ? 'أخطاء برمجية، أجزاء ناقصة، عدم توافق مع المواصفات' : 'معلومات غلط أو مشكوك فيها، نقص مهم، تكرار، خروج عن المطلوب'}). إذا النص جيد أرجع قائمة فارغة.\nأرجع JSON فقط: {"issues":["..."]}` },
    ], { ...c, maxTokens: 1500, temperature: 0.2, continues: 1 });
    noteModel(j, r.model);
    issues = (extractJSON(r.text)?.issues || []).filter((x) => typeof x === 'string' && x.trim());
  } catch {
    return;
  }
  if (!issues.length) {
    ch.notes.push('المراجعة: ماكو مشاكل');
    return;
  }
  ch.notes.push(`المراجعة: ${issues.join(' | ')}`);
  await applyFix(j, ch, issues.map((x) => `- ${x}`).join('\n'), c);
}

async function applyFix(j, ch, instruction, c) {
  const isCode = ch.kind === 'code';
  try {
    const r = await robustChat(isCode ? 'code' : 'write', [
      { role: 'system', content: isCode ? 'أنت مبرمج خبير. ترجع الملف المصحح كاملًا داخل كتلة كود واحدة.' : 'أنت محرر خبير. ترجع النص المصحح كاملًا فقط، بدون تعليق.' },
      { role: 'user', content: `المهمة الأصلية:\n${ch.instructions}\n\n${isCode ? `الملف ${ch.file_path}:\n\`\`\`\n${ch.final}\n\`\`\`` : `النص:\n${ch.final}`}\n\nالتصحيحات المطلوبة:\n${instruction}\n\nطبّق التصحيحات وأرجع ${isCode ? 'الملف' : 'النص'} كاملًا بعد التصحيح.` },
    ], { ...c, maxTokens: maxTokensFor(ch) + 1000 });
    noteModel(j, r.model);
    const fixed = isCode ? extractCode(r.text) : cleanSection(r.text, ch.title);
    // حماية: إذا النموذج رجّع شي قصير جدًا (اختصر بدل ما يصحح) نرفضه
    if (fixed.length > ch.final.length * 0.6) {
      ch.final = fixed;
      ch.notes.push(`صحّحها ${r.model.label}`);
    } else ch.notes.push(`رفضت تصحيح ${r.model.label} لأنه اختصر النص`);
  } catch (e) {
    ch.notes.push(`التصحيح فشل: ${e.message.slice(0, 100)}`);
  }
}

// الكود يمشي بموجات حسب الاعتماديات
async function processCodeWaves(j, chunks, depth, c) {
  const pending = new Set(chunks.filter((ch) => ch.status !== 'done').map((ch) => ch.id));
  const ids = new Set(chunks.map((ch) => ch.id));
  while (pending.size) {
    checkStop(j);
    const wave = chunks.filter((ch) => pending.has(ch.id) && ch.depends_on.every((d) => !ids.has(d) || !pending.has(d)));
    const batch = wave.length ? wave : chunks.filter((ch) => pending.has(ch.id)); // اعتماد دائري: نكسره
    await Promise.all(batch.map((ch) => safely(j, ch, () => processChunk(j, ch, depth, c))));
    batch.forEach((ch) => pending.delete(ch.id));
  }
}

// ---------------- الصور ----------------
async function processImage(j, ch, c) {
  if (ch.status === 'done') return;
  ch.status = 'writing';
  ch.images = ch.images || [];
  const models = readyImageModels();
  if (!models.length) {
    ch.status = 'done';
    ch.notes.push('ماكو مزود صور جاهز');
    updateProgress(j);
    return;
  }
  const count = Math.min(getSettings().imagesPerPrompt, models.length);
  const chosen = shuffle(models).slice(0, count);
  const dir = path.join(jobDir(j.id), 'images');
  fs.mkdirSync(dir, { recursive: true });
  await Promise.all(chosen.map(async (m, i) => {
    for (let attempt = 0; attempt < 3; attempt++) {
      if (j.stopRequested) return;
      try {
        const seed = Math.floor(Math.random() * 1e6);
        const img = await generateImage(m, ch.instructions, seed);
        const name = `${ch.id.replace(/[^\w.-]/g, '_')}_${i + 1}.${img.ext}`;
        fs.writeFileSync(path.join(dir, name), img.buffer);
        ch.images.push({ file: `images/${name}`, model: m.label });
        log(j, `🖼 ${m.label} رسم "${ch.title}"`);
        return;
      } catch (e) {
        log(j, `${m.label} فشل بالصورة: ${e.message.slice(0, 100)}`);
        if (e.fatal) return;
        await new Promise((r) => setTimeout(r, 5000 * (attempt + 1)));
      }
    }
  }));
  ch.status = 'done';
  updateProgress(j);
  save(j);
}

// ---------------- التجميع ----------------
function cleanSection(text, title) {
  let t = text.trim();
  // إذا النموذج حط العنوان الرئيسي رغم التعليمات، نشيله
  const first = t.split('\n')[0];
  if (/^#{1,2}\s/.test(first) && title && first.replace(/^#+\s*/, '').trim().slice(0, 12) === title.trim().slice(0, 12)) {
    t = t.split('\n').slice(1).join('\n').trim();
  }
  // تنزيل العناوين # و ## حتى ما تتعارض مع عناوين العمل
  t = t.replace(/^(#{1,2})\s/gm, '### ');
  return t;
}

function forReview(j, mode) {
  return j.chunks
    .filter((ch) => ch.kind !== 'image' && ch.final)
    .map((ch) => {
      const body = mode === 'light' ? ch.final.slice(0, 600) + (ch.final.length > 600 ? ' ...' : '') : truncateTokens(ch.final, ch.kind === 'code' ? 4000 : 2500);
      return `[${ch.id}] ${ch.kind === 'code' ? ch.file_path : ch.title}\n${body}`;
    })
    .join('\n\n---\n\n');
}

function assemble(j) {
  const dir = jobDir(j.id);
  const lines = [`# ${j.plan.title}`, ''];
  if (j.review?.introduction) lines.push(j.review.introduction, '');
  const cover = j.chunks.find((ch) => ch.kind === 'image' && ch.images?.length);
  if (cover) lines.push(`![${cover.title}](${cover.images[0].file})`, '');
  let group = null;
  const codeFiles = [];
  for (const ch of j.chunks) {
    if (ch.kind === 'code') {
      if (ch.final) codeFiles.push(ch);
      continue;
    }
    if (ch.kind === 'image') continue;
    if (!ch.final) continue;
    if (ch.group) {
      if (group !== ch.group) { lines.push(`## ${ch.group}`, ''); group = ch.group; }
      lines.push(`### ${ch.title}`, '', ch.final.replace(/^###\s/gm, '#### '), '');
    } else {
      group = null;
      lines.push(`## ${ch.title}`, '', ch.final, '');
    }
  }
  const otherImages = j.chunks.filter((ch) => ch.kind === 'image' && ch.images?.length);
  if (otherImages.length) {
    lines.push('## الصور', '');
    for (const ch of otherImages) {
      lines.push(`### ${ch.title}`, '');
      for (const im of ch.images) lines.push(`![${im.model}](${im.file})`, `*${im.model}*`, '');
    }
  }
  if (codeFiles.length) {
    lines.push('## ملفات الكود', '');
    for (const ch of codeFiles) {
      const ext = path.extname(ch.file_path).slice(1);
      lines.push(`### \`${ch.file_path}\``, '', '```' + ext, ch.final.trimEnd(), '```', '');
    }
  }
  if (j.review?.conclusion) lines.push('## الخلاصة', '', j.review.conclusion, '');
  const markdown = lines.join('\n');
  fs.writeFileSync(path.join(dir, 'result.md'), markdown);

  // ملفات الكود بمجلد + zip
  const zipFiles = [{ name: 'README-result.md', data: markdown }];
  for (const ch of codeFiles) {
    const safe = ch.file_path.replace(/\\/g, '/').replace(/^\/+/, '').replace(/\.\.\//g, '');
    const full = path.join(dir, 'files', safe);
    fs.mkdirSync(path.dirname(full), { recursive: true });
    fs.writeFileSync(full, ch.final);
    zipFiles.push({ name: safe, data: ch.final });
  }
  for (const ch of otherImages) for (const im of ch.images) {
    try { zipFiles.push({ name: im.file, data: fs.readFileSync(path.join(dir, im.file)) }); } catch {}
  }
  fs.writeFileSync(path.join(dir, 'result.zip'), makeZip(zipFiles));
  j.result = { markdown: 'result.md', zip: 'result.zip', files: codeFiles.map((ch) => ch.file_path), words: countWords(markdown) };
}
