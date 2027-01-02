// سجل النماذج: اكتشافها، إحصائياتها، اختيار الأنسب، وتنظيم الطلبات حتى ما ننحظر
import { PROVIDERS, providerReady, isChatModel, chatOnce, ProviderError } from './providers.js';
import { getSettings, getKey } from './settings.js';
import { readJSON, writeJSON, writeJSONDebounced } from './store.js';
import { sleep, estimateTokens, shuffle } from './util.js';

let models = readJSON('models.json', {}); // id -> entry
const stats = readJSON('stats.json', { models: {}, claude: { calls: 0, inTok: 0, outTok: 0, costUSD: 0 }, totals: { calls: 0, inTok: 0, outTok: 0 } });
const blocked = new Map(); // id -> until (ms)
const provState = {}; // provider -> { active, lastStart, cooldownUntil, strikes, badKeyUntil }
export const discoveryLog = [];

const saveStats = () => writeJSONDebounced('stats.json', () => stats);

// ---------------- الاكتشاف ----------------
export async function discover() {
  discoveryLog.length = 0;
  const found = {};
  await Promise.all(Object.entries(PROVIDERS).map(async ([pid, p]) => {
    if (!providerReady(pid)) return;
    try {
      const list = await p.list(getKey(pid));
      let n = 0;
      for (const m of list) {
        if (!m.model || !isChatModel(m.model)) continue;
        const id = `${pid}/${m.model}`;
        found[id] = {
          id, provider: pid, model: m.model, label: m.label || m.model,
          context: m.context || 16000, maxOut: Math.min(m.maxOut || 8000, 16000),
          lowPriority: !!m.lowPriority, quality: m.quality,
        };
        n++;
      }
      discoveryLog.push({ provider: pid, ok: true, count: n });
    } catch (e) {
      discoveryLog.push({ provider: pid, ok: false, error: e.message.slice(0, 200) });
      // نحتفظ بالنماذج القديمة لهذا المزود إذا الاكتشاف فشل مؤقتًا
      for (const [id, m] of Object.entries(models)) if (m.provider === pid) found[id] = m;
    }
  }));
  models = found;
  writeJSON('models.json', models);
  return { count: Object.keys(models).length, log: discoveryLog };
}

export function allModels() {
  return Object.values(models).filter((m) => providerReady(m.provider));
}

export function readyModels() {
  const dis = new Set(getSettings().disabledModels);
  const now = Date.now();
  return allModels().filter((m) => !dis.has(m.id) && !(blocked.get(m.id) > now) && !(provState[m.provider]?.badKeyUntil > now));
}

// ---------------- التقييم المبدئي من الاسم ----------------
function prior(m, kind) {
  if (m.quality) return m.quality;
  const id = m.model.toLowerCase();
  let s = 5;
  if (/deepseek-(r1|v3|v4|chat|reasoner)|qwen-?3|qwq|kimi|glm-4\.[5-9]|glm-[5-9]|gpt-oss-120b|llama-?4|llama-3\.[13]-(70|405)b|gemini-(2\.5|3)|mistral-(large|medium)|magistral|command-a|gpt-4\.1|gpt-4o|gpt-5|o[34]-mini|grok|hermes-3.*405|nemotron.*(ultra|super)|minimax|ernie|hunyuan/.test(id)) s += 2.5;
  const size = id.match(/(\d+(?:\.\d+)?)b\b/);
  if (size) {
    const b = +size[1];
    if (b >= 200) s += 2; else if (b >= 60) s += 1.2; else if (b >= 25) s += 0.5; else if (b <= 4) s -= 1.5; else if (b <= 9) s -= 0.7;
  }
  if (/lite|nano|tiny|mini(?!max)|small|1b|3b/.test(id)) s -= 0.5;
  if (m.lowPriority) s -= 1.5;
  if (kind === 'code' && /coder|codestral|devstral|code/.test(id)) s += 2;
  if (kind === 'judge' && /r1|reason|think|qwq|gpt-oss/.test(id)) s += 0.7;
  return Math.max(1, Math.min(9.5, s));
}

export function modelStats(id) {
  if (!stats.models[id]) stats.models[id] = { calls: 0, ok: 0, fail: 0, rate: 0, inTok: 0, outTok: 0, ms: 0, scoreSum: 0, scoreN: 0, byKind: {} };
  return stats.models[id];
}

export function modelScore(m, kind) {
  const st = stats.models[m.id];
  const p = prior(m, kind);
  if (!st) return p;
  const k = st.byKind[kind];
  let q = st.scoreN ? (p * 2 + st.scoreSum) / (2 + st.scoreN) : p;
  if (k && k.n) q = (q * 2 + k.sum) / (2 + k.n);
  const success = (st.ok + 2) / (st.calls + 2);
  return q * (0.4 + 0.6 * success);
}

// اختيار نماذج لمهمة: الأفضل غالبًا، مع تجربة نماذج جديدة بنسبة explore
export function pick(kind, { count = 1, exclude = [], needTokens = 0, diverse = true } = {}) {
  const ex = new Set(exclude);
  let pool = readyModels().filter((m) => !ex.has(m.id) && m.context >= needTokens);
  if (!pool.length) pool = readyModels().filter((m) => !ex.has(m.id));
  const chosen = [];
  const usedProviders = new Set();
  const explore = getSettings().explore;
  while (chosen.length < count && pool.length) {
    let candidates = pool;
    if (diverse) {
      const fresh = pool.filter((m) => !usedProviders.has(m.provider));
      if (fresh.length) candidates = fresh;
    }
    let choice;
    const untried = candidates.filter((m) => (stats.models[m.id]?.calls || 0) < 2);
    if (untried.length && Math.random() < explore) {
      choice = shuffle(untried)[0];
    } else {
      const weights = candidates.map((m) => Math.exp(modelScore(m, kind) / 1.1));
      const total = weights.reduce((a, b) => a + b, 0);
      let r = Math.random() * total;
      choice = candidates[candidates.length - 1];
      for (let i = 0; i < candidates.length; i++) { r -= weights[i]; if (r <= 0) { choice = candidates[i]; break; } }
    }
    chosen.push(choice);
    usedProviders.add(choice.provider);
    pool = pool.filter((m) => m.id !== choice.id);
  }
  return chosen;
}

// أقوى نموذج مجاني متوفر (للتخطيط إذا ماكو Claude)
export function best(kind, exclude = []) {
  const ex = new Set(exclude);
  return readyModels().filter((m) => !ex.has(m.id)).sort((a, b) => modelScore(b, kind) - modelScore(a, kind))[0];
}

// ---------------- منظّم الطلبات لكل مزود ----------------
function ps(pid) {
  return (provState[pid] ||= { active: 0, lastStart: 0, cooldownUntil: 0, strikes: 0, badKeyUntil: 0 });
}

async function withSlot(pid, fn, shouldStop) {
  const p = PROVIDERS[pid];
  const s = ps(pid);
  for (;;) {
    if (shouldStop?.()) throw new ProviderError('أوقفت المهمة', { fatal: true });
    const now = Date.now();
    const waitGap = s.lastStart + p.gap - now;
    const waitCool = s.cooldownUntil - now;
    if (s.active < p.conc && waitGap <= 0 && waitCool <= 0) break;
    await sleep(Math.max(150, Math.min(3000, Math.max(waitGap, waitCool))));
  }
  s.active++;
  s.lastStart = Date.now();
  try {
    return await fn();
  } finally {
    s.active--;
  }
}

function recordFailure(m, e) {
  const st = modelStats(m.id);
  st.calls++; st.fail++;
  stats.totals.calls++;
  const s = ps(m.provider);
  if (e.status === 429) {
    st.rate++;
    s.strikes++;
    // المزود كله يرتاح شوية، ونفس النموذج يرتاح أطول
    const backoff = Math.min(90000, 5000 * 2 ** (s.strikes - 1));
    s.cooldownUntil = Date.now() + Math.min(300000, Math.max(e.retryAfter * 1000, backoff));
    blocked.set(m.id, Date.now() + (e.daily ? 6 * 3600000 : Math.max(60000, backoff * 3)));
  } else if (e.status === 401) {
    s.badKeyUntil = Date.now() + 3600000;
  } else if (e.fatal) {
    blocked.set(m.id, Date.now() + 6 * 3600000);
  } else {
    blocked.set(m.id, Date.now() + 60000);
  }
  saveStats();
}

// طلب كامل لنموذج واحد مع نظام الإكمال: إذا انقطع الجواب نطلب منه يكمل ونلصق القطع
export async function runChat(m, messages, { maxTokens, continues, temperature, onTokens, shouldStop } = {}) {
  const max = Math.min(maxTokens || 4000, m.maxOut || 4000);
  const maxCont = continues ?? getSettings().maxContinues;
  let convo = [...messages];
  let full = '';
  let inTok = 0, outTok = 0, ms = 0;
  for (let round = 0; round <= maxCont; round++) {
    let r;
    try {
      r = await withSlot(m.provider, () => chatOnce(m, convo, { maxTokens: max, temperature }), shouldStop);
    } catch (e) {
      if (!(e instanceof ProviderError)) throw e;
      recordFailure(m, e);
      // إذا عندنا جزء جيد من قبل، نرجعه بدل ما نخسره
      if (full.length > 200) break;
      throw e;
    }
    ps(m.provider).strikes = 0;
    const est = (t) => estimateTokens(t);
    inTok += r.inTok || est(convo.map((c) => c.content).join(''));
    outTok += r.outTok || est(r.text);
    ms += r.ms;
    full += r.text;
    if (r.finish !== 'length' || !r.text) break;
    convo = [...messages, { role: 'assistant', content: full }, { role: 'user', content: 'انقطع جوابك. أكمل من آخر كلمة كتبتها بالضبط، بدون أي تكرار وبدون مقدمة.' }];
  }
  if (!full.trim()) {
    const e = new ProviderError('جواب فارغ');
    recordFailure(m, e);
    throw e;
  }
  const st = modelStats(m.id);
  st.calls++; st.ok++; st.inTok += inTok; st.outTok += outTok; st.ms += ms;
  stats.totals.calls++; stats.totals.inTok += inTok; stats.totals.outTok += outTok;
  saveStats();
  onTokens?.(inTok, outTok);
  return { text: full.trim(), inTok, outTok, ms, model: m };
}

// يحاول نموذج بعد نموذج لحد ما ينجح. الوقت مو مشكلة: نلف على كل النماذج إذا احتجنا
export async function robustChat(kind, messages, opts = {}) {
  const tried = [...(opts.exclude || [])];
  const needTokens = estimateTokens(messages.map((m) => m.content).join('\n')) + 1500;
  let lastErr;
  let waits = 0;
  for (let attempt = 0; attempt < (opts.attempts || 25); attempt++) {
    if (opts.shouldStop?.()) throw new Error('أوقفت المهمة');
    const [m] = opts.prefer && attempt === 0 ? [opts.prefer] : pick(kind, { exclude: tried, needTokens });
    if (!m) {
      if (!allModels().length) throw new Error('ماكو ولا نموذج مجاني جاهز. حط مفتاح بالإعدادات واضغط اكتشاف النماذج.');
      // كل النماذج مشغولة أو مرتاحة: ننتظر ونرجع نحاول (لحد نص ساعة)
      if (++waits > 30) throw lastErr || new Error('كل النماذج مرتاحة من مدة طويلة');
      tried.length = 0;
      tried.push(...(opts.exclude || []));
      blockedCleanup();
      opts.log?.(`كل النماذج مشغولة، أنتظر دقيقة...`);
      await sleep(60000);
      continue;
    }
    tried.push(m.id);
    try {
      return await runChat(m, messages, opts);
    } catch (e) {
      lastErr = e;
      if (opts.shouldStop?.()) throw e;
      opts.log?.(`${m.label}: فشل (${e.message.slice(0, 90)})، أجرب غيره`);
    }
  }
  throw lastErr || new Error('ما نجح أي نموذج');
}

function blockedCleanup() {
  const now = Date.now();
  for (const [id, until] of blocked) if (until < now) blocked.delete(id);
}

export function recordScore(modelId, kind, score) {
  const st = modelStats(modelId);
  st.scoreSum += score; st.scoreN++;
  const k = (st.byKind[kind] ||= { sum: 0, n: 0 });
  k.sum += score; k.n++;
  saveStats();
}

export function recordClaude(inTok, outTok, model) {
  const price = /opus/.test(model) ? [4, 20] : /sonnet/.test(model) ? [2, 10] : /haiku/.test(model) ? [0.1, 0.5] : /fable|mythos/.test(model) ? [8, 40] : [4, 20];
  stats.claude.calls++;
  stats.claude.inTok += inTok;
  stats.claude.outTok += outTok;
  stats.claude.costUSD += (inTok * price[0] + outTok * price[1]) / 1e6;
  saveStats();
}

export function getStats() {
  return stats;
}

export function leaderboard() {
  return Object.values(models).map((m) => {
    const st = stats.models[m.id] || {};
    return {
      id: m.id, label: m.label, provider: m.provider, context: m.context,
      ready: providerReady(m.provider),
      disabled: getSettings().disabledModels.includes(m.id),
      blockedFor: Math.max(0, Math.round(((blocked.get(m.id) || 0) - Date.now()) / 1000)),
      calls: st.calls || 0, ok: st.ok || 0, fail: st.fail || 0, rate: st.rate || 0,
      inTok: st.inTok || 0, outTok: st.outTok || 0,
      avgMs: st.ok ? Math.round(st.ms / st.ok) : 0,
      avgScore: st.scoreN ? +(st.scoreSum / st.scoreN).toFixed(2) : null,
      scoreN: st.scoreN || 0,
      byKind: st.byKind || {},
      rank: +modelScore(m, 'write').toFixed(2),
    };
  }).sort((a, b) => b.rank - a.rank);
}

export function providerStatus() {
  const now = Date.now();
  return Object.fromEntries(Object.keys(PROVIDERS).map((pid) => {
    const s = provState[pid] || {};
    return [pid, {
      active: s.active || 0,
      coolingFor: Math.max(0, Math.round(((s.cooldownUntil || 0) - now) / 1000)),
      badKey: (s.badKeyUntil || 0) > now,
    }];
  }));
}
