// المدير: Claude يخطط ويقطّع ويكتب البرومبتات ويراجع. إذا ماكو مفتاح Claude، أقوى نموذج مجاني ياخذ مكانه
import Anthropic from '@anthropic-ai/sdk';
import { getKey, getSettings } from './settings.js';
import { robustChat, recordClaude, best } from './registry.js';
import { extractJSON } from './util.js';

const PLAN_SCHEMA = {
  type: 'object',
  additionalProperties: false,
  required: ['title', 'summary', 'output_kind', 'global_context', 'chunks', 'final_instructions'],
  properties: {
    title: { type: 'string' },
    summary: { type: 'string' },
    output_kind: { type: 'string', enum: ['document', 'code', 'mixed', 'images'] },
    global_context: { type: 'string' },
    chunks: {
      type: 'array',
      items: {
        type: 'object',
        additionalProperties: false,
        required: ['id', 'kind', 'title', 'instructions', 'target_words', 'file_path', 'depends_on', 'workers'],
        properties: {
          id: { type: 'string' },
          kind: { type: 'string', enum: ['research', 'write', 'code', 'image'] },
          title: { type: 'string' },
          instructions: { type: 'string' },
          target_words: { type: 'integer' },
          file_path: { type: 'string' },
          depends_on: { type: 'array', items: { type: 'string' } },
          workers: { type: 'integer' },
        },
      },
    },
    final_instructions: { type: 'string' },
  },
};

const REVIEW_SCHEMA = {
  type: 'object',
  additionalProperties: false,
  required: ['introduction', 'conclusion', 'fixes'],
  properties: {
    introduction: { type: 'string' },
    conclusion: { type: 'string' },
    fixes: {
      type: 'array',
      items: {
        type: 'object',
        additionalProperties: false,
        required: ['chunk_id', 'instruction'],
        properties: { chunk_id: { type: 'string' }, instruction: { type: 'string' } },
      },
    },
  },
};

function planPrompt(request, digest, depth) {
  return `أنت مدير فريق من عشرات نماذج الذكاء الاصطناعي المجانية. أنت لا تكتب المحتوى بنفسك: أنت تخطط وتقطّع العمل وتكتب التعليمات، والنماذج المجانية تنفذ.

طلب المستخدم:
"""
${request}
"""
${digest ? `\nملخص الملفات المرفقة (لخّصتها النماذج المجانية):\n"""\n${digest}\n"""\n` : ''}
مستوى العمق المطلوب: ${depth.label} (كل قطعة يكتبها ${depth.workers} نموذج، ثم يُقيَّم ويُدمج الأفضل).

قواعد التقطيع (مهمة جدًا):
- النماذج المجانية ضعيفة مع المهام الطويلة. قطّع العمل لقطع صغيرة واضحة، كل قطعة بحدود ${depth.chunkWords} كلمة أو أقل. إذا الموضوع كبير، سوِّ قطعًا كثيرة (10 إلى 40 قطعة عادي).
- كل قطعة لازم تكون مستقلة: اكتب في instructions برومبت كاملًا ومفصلًا يفهمه نموذج ما يعرف شي عن باقي العمل: شنو يغطي بالضبط، وشنو لا يغطي (حتى ما يتكرر مع غيره)، الأسلوب، ونوع التفاصيل (أرقام، أمثلة، مصادر).
- kind: research للمعلومات والحقائق، write للكتابة الإنشائية والتحليل، code لملف برمجي واحد، image لصورة (instructions لها = وصف الصورة بالإنكليزية بالتفصيل).
- للكود: كل ملف قطعة مستقلة مع file_path، واكتب في global_context المواصفات المشتركة: هيكل المجلدات، أسماء الدوال والكلاسات وتواقيعها، وكيف تتواصل الملفات. استعمل depends_on إذا ملف يحتاج يشوف ملفًا قبله. الملف الكبير قسّمه لملفات أصغر.
- target_words: عدد الكلمات المطلوب (0 للكود والصور). workers: من 1 إلى 5 حسب أهمية القطعة.
- ترتيب القطع هو ترتيب ظهورها بالنتيجة النهائية.
- global_context: سياق مشترك يوصل لكل النماذج: الهدف، الجمهور، اللغة (نفس لغة المستخدم إلا إذا طلب غيرها)، الأسلوب.
- summary: شرح قصير للمستخدم بلغته لخطتك.
- final_instructions: ملاحظات لمرحلة التجميع.

أرجع JSON فقط بهذا الشكل: {"title","summary","output_kind","global_context","chunks":[{"id","kind","title","instructions","target_words","file_path","depends_on","workers"}],"final_instructions"}`;
}

function reviewPrompt(plan, assembled, mode) {
  return `أنت مدير الفريق. النماذج المجانية خلصت كتابة العمل التالي حسب خطتك.
العنوان: ${plan.title}
${mode === 'light' ? 'هذه بداية كل قطعة فقط (للتوفير):' : 'هذا العمل كاملًا، كل قطعة تبدأ بمعرّفها:'}
"""
${assembled}
"""

المطلوب منك (بلغة العمل):
1. introduction: مقدمة قصيرة للعمل كله (اتركها فارغة إذا العمل كود فقط).
2. conclusion: خاتمة أو ملخص نهائي (أو تعليمات تشغيل إذا كان كودًا).
3. fixes: قائمة تصحيحات. لكل قطعة فيها مشكلة حقيقية (معلومة غلط، تكرار مع قطعة أخرى، نقص واضح، كود ما يتوافق مع باقي الملفات) اكتب chunk_id وتعليمة تصحيح واضحة. النماذج المجانية راح تنفذ التصحيح. لا تكتب تصحيحات تجميلية.

أرجع JSON فقط: {"introduction","conclusion","fixes":[{"chunk_id","instruction"}]}`;
}

export function claudeAvailable() {
  return !!getKey('anthropic') || !!process.env.ANTHROPIC_AUTH_TOKEN || !!process.env.ANTHROPIC_PROFILE;
}

let client = null;
let clientKey = null;
function getClient() {
  const key = getKey('anthropic');
  if (!client || clientKey !== key) {
    client = key ? new Anthropic({ apiKey: key }) : new Anthropic();
    clientKey = key;
  }
  return client;
}

async function askClaude(prompt, schema, log) {
  const s = getSettings();
  const model = s.managerModel;
  const stream = getClient().beta.messages.stream({
    model,
    max_tokens: 64000,
    betas: ['server-side-fallback-2026-07-01'],
    fallbacks: 'default',
    output_config: { effort: s.managerEffort, format: { type: 'json_schema', schema } },
    messages: [{ role: 'user', content: prompt }],
  });
  const msg = await stream.finalMessage();
  const inTok = (msg.usage.input_tokens || 0) + (msg.usage.cache_read_input_tokens || 0) + (msg.usage.cache_creation_input_tokens || 0);
  recordClaude(inTok, msg.usage.output_tokens || 0, msg.model || model);
  log?.(`Claude (${msg.model || model}): ${inTok} توكن دخول، ${msg.usage.output_tokens} خروج`);
  if (msg.stop_reason === 'refusal') throw new Error('Claude رفض الطلب');
  if (msg.stop_reason !== 'end_turn') throw new Error(`Claude توقف: ${msg.stop_reason}`);
  const text = msg.content.filter((b) => b.type === 'text').map((b) => b.text).join('');
  return { data: JSON.parse(text), inTok, outTok: msg.usage.output_tokens || 0 };
}

async function askFree(prompt, log, shouldStop) {
  const strong = best('judge');
  const r = await robustChat('judge', [
    { role: 'system', content: 'أنت مدير مشاريع دقيق. ترجع JSON صالح فقط بدون أي كلام قبله أو بعده.' },
    { role: 'user', content: prompt },
  ], { prefer: strong, maxTokens: 8000, temperature: 0.3, log, shouldStop });
  const data = extractJSON(r.text);
  if (!data) throw new Error('المدير المجاني ما رجع JSON صالح');
  log?.(`المدير المجاني (${r.model.label}) خلص`);
  return { data, inTok: r.inTok, outTok: r.outTok, freeModel: r.model.id };
}

// يرجع { data, by: 'claude' | 'free', ... }
async function ask(prompt, schema, { log, shouldStop }) {
  if (claudeAvailable()) {
    try {
      const r = await askClaude(prompt, schema, log);
      return { ...r, by: 'claude' };
    } catch (e) {
      log?.(`Claude ما اشتغل: ${e.message.slice(0, 200)}`);
      if (!getSettings().useFreeManagerIfNoClaude) throw e;
    }
  }
  for (let i = 0; i < 4; i++) {
    try {
      const r = await askFree(prompt, log, shouldStop);
      return { ...r, by: 'free' };
    } catch (e) {
      log?.(`محاولة تخطيط مجانية فشلت: ${e.message.slice(0, 150)}`);
      if (shouldStop?.()) throw e;
    }
  }
  throw new Error('ما قدرنا نسوي خطة');
}

export async function makePlan(request, digest, depth, ctx) {
  const r = await ask(planPrompt(request, digest, depth), PLAN_SCHEMA, ctx);
  const plan = normalizePlan(r.data, depth);
  return { plan, by: r.by, inTok: r.inTok || 0, outTok: r.outTok || 0 };
}

export async function review(plan, assembled, mode, ctx) {
  const r = await ask(reviewPrompt(plan, assembled, mode), REVIEW_SCHEMA, ctx);
  const d = r.data || {};
  return { introduction: d.introduction || '', conclusion: d.conclusion || '', fixes: Array.isArray(d.fixes) ? d.fixes : [], by: r.by, inTok: r.inTok || 0, outTok: r.outTok || 0 };
}

// نصلّح أي نقص بالخطة (خصوصًا إذا كتبها نموذج مجاني)
function normalizePlan(p, depth) {
  const chunks = (Array.isArray(p.chunks) ? p.chunks : []).map((c, i) => ({
    id: String(c.id || `c${i + 1}`),
    kind: ['research', 'write', 'code', 'image'].includes(c.kind) ? c.kind : 'write',
    title: c.title || `القسم ${i + 1}`,
    instructions: c.instructions || c.prompt || c.title || '',
    target_words: Math.max(0, +c.target_words || 0),
    file_path: c.file_path || '',
    depends_on: Array.isArray(c.depends_on) ? c.depends_on.map(String) : [],
    workers: Math.max(1, Math.min(5, +c.workers || depth.workers)),
  }));
  if (!chunks.length) throw new Error('الخطة فارغة');
  const ids = new Set();
  for (const c of chunks) { while (ids.has(c.id)) c.id += '_'; ids.add(c.id); }
  return {
    title: p.title || 'بدون عنوان',
    summary: p.summary || '',
    output_kind: p.output_kind || 'document',
    global_context: p.global_context || '',
    chunks,
    final_instructions: p.final_instructions || '',
  };
}
