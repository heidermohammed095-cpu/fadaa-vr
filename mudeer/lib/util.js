// أدوات عامة يستعملها كل البرنامج

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// تقدير عدد التوكنز بدون مكتبة: العربي أثقل من الإنكليزي
export function estimateTokens(text) {
  if (!text) return 0;
  const arabic = (text.match(/[\u0600-\u06FF]/g) || []).length;
  const other = text.length - arabic;
  return Math.ceil(arabic / 2.2 + other / 3.8);
}

export function countWords(text) {
  return (text || '').split(/\s+/).filter(Boolean).length;
}

export function uid(prefix = '') {
  return prefix + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
}

// يحذف أفكار النماذج اللي تكتب <think> قبل الجواب
export function stripThinking(text) {
  if (!text) return '';
  let t = text.replace(/<think>[\s\S]*?<\/think>/gi, '');
  // إذا انقطع الجواب وسط <think> بدون إغلاق
  if (/<think>/i.test(t)) t = t.replace(/<think>[\s\S]*$/i, '');
  return t.trim();
}

// يطلع أول كائن JSON صالح من نص (النماذج المجانية ساعات تحط كلام قبله وبعده)
export function extractJSON(text) {
  if (!text) return null;
  const cleaned = stripThinking(text);
  const fence = cleaned.match(/```(?:json)?\s*([\s\S]*?)```/i);
  const candidates = [];
  if (fence) candidates.push(fence[1]);
  candidates.push(cleaned);
  for (const c of candidates) {
    try { return JSON.parse(c.trim()); } catch {}
    const start = c.search(/[{[]/);
    if (start === -1) continue;
    const open = c[start];
    const close = open === '{' ? '}' : ']';
    let depth = 0, inStr = false, esc = false;
    for (let i = start; i < c.length; i++) {
      const ch = c[i];
      if (inStr) {
        if (esc) esc = false;
        else if (ch === '\\') esc = true;
        else if (ch === '"') inStr = false;
        continue;
      }
      if (ch === '"') inStr = true;
      else if (ch === open) depth++;
      else if (ch === close) {
        depth--;
        if (depth === 0) {
          try { return JSON.parse(c.slice(start, i + 1)); } catch { break; }
        }
      }
    }
  }
  return null;
}

// يطلع الكود من داخل ``` إذا موجود، وإلا يرجع النص كما هو
export function extractCode(text) {
  const t = stripThinking(text);
  const blocks = [...t.matchAll(/```[\w+#.-]*\s*\n([\s\S]*?)```/g)].map((m) => m[1]);
  if (blocks.length === 0) {
    // كتلة مفتوحة بدون إغلاق (انقطع الجواب)
    const open = t.match(/```[\w+#.-]*\s*\n([\s\S]*)$/);
    return open ? open[1].trimEnd() + '\n' : t + '\n';
  }
  return blocks.sort((a, b) => b.length - a.length)[0].trimEnd() + '\n';
}

// تقطيع نص طويل لقطع حسب عدد التوكنز، على حدود الفقرات قدر الإمكان
export function splitText(text, maxTokens) {
  const paras = text.split(/\n{2,}/);
  const chunks = [];
  let cur = '';
  for (const p of paras) {
    if (estimateTokens(p) > maxTokens) {
      // فقرة وحدها أكبر من الحد: نقطعها على الجمل
      if (cur) { chunks.push(cur); cur = ''; }
      const sentences = p.split(/(?<=[.!?؟。\n])\s+/);
      let s = '';
      for (const sen of sentences) {
        if (estimateTokens(s + ' ' + sen) > maxTokens && s) { chunks.push(s); s = ''; }
        s += (s ? ' ' : '') + sen;
      }
      if (s) chunks.push(s);
      continue;
    }
    if (estimateTokens(cur + '\n\n' + p) > maxTokens && cur) { chunks.push(cur); cur = ''; }
    cur += (cur ? '\n\n' : '') + p;
  }
  if (cur) chunks.push(cur);
  return chunks;
}

export function truncateTokens(text, maxTokens) {
  if (estimateTokens(text) <= maxTokens) return text;
  const ratio = maxTokens / estimateTokens(text);
  return text.slice(0, Math.floor(text.length * ratio * 0.95)) + '\n[...مقتطع...]';
}

export function shuffle(arr) {
  const a = [...arr];
  for (let i = a.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [a[i], a[j]] = [a[j], a[i]];
  }
  return a;
}

export async function pool(items, limit, fn) {
  const results = new Array(items.length);
  let next = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (next < items.length) {
      const i = next++;
      results[i] = await fn(items[i], i);
    }
  });
  await Promise.all(workers);
  return results;
}
