// مزود تجريبي: نماذج وهمية حتى تجرب البرنامج كامل بدون مفاتيح وبدون إنترنت
import { sleep } from './util.js';

const NAMES = ['نجم', 'قمر', 'شمس', 'سهيل', 'الثريا', 'المريخ', 'زحل', 'عطارد', 'المشتري', 'الزهرة', 'نبتون', 'أورانوس'];

export function demoModels() {
  return NAMES.map((n, i) => ({ model: `demo-${i + 1}`, label: `تجريبي ${n}`, context: 8000 + i * 4000, maxOut: 900, quality: 3 + (i % 7) }));
}

const SENTENCES = [
  'تشير الدراسات الحديثة إلى أن هذا الموضوع يتطلب نظرة شاملة تجمع بين الجانب النظري والتطبيقي.',
  'ومن أبرز النقاط التي يجب الانتباه لها هي طبيعة البيانات المتوفرة ومدى دقتها.',
  'كما أن التجارب العملية أظهرت نتائج متفاوتة بحسب الظروف المحيطة.',
  'ويرى المختصون أن الحل الأمثل يكمن في التدرج ووضع أهداف قابلة للقياس.',
  'وفي هذا السياق يمكن تقسيم المسألة إلى عدة محاور رئيسية مترابطة.',
  'ولا يمكن إغفال الأثر الاقتصادي والاجتماعي عند تقييم أي مقترح.',
  'وتبين المقارنات أن البلدان التي اعتمدت خططًا واضحة حققت تقدمًا أسرع.',
];

function prose(words, seed) {
  const out = [];
  let n = 0, i = seed;
  while (n < words) {
    const s = SENTENCES[i++ % SENTENCES.length];
    out.push(s);
    n += s.split(' ').length;
    if (out.length % 4 === 0) out.push('\n\n');
  }
  return out.join(' ').replace(/ \n\n /g, '\n\n');
}

export async function demoChat(entry, messages, maxTokens) {
  const all = messages.map((m) => m.content).join('\n');
  const last = messages[messages.length - 1].content;
  const q = +(entry.model.split('-')[1] || 1);
  await sleep(300 + Math.random() * 900);
  if (Math.random() < 0.05) {
    const { ProviderError } = await import('./providers.js');
    throw new ProviderError('429: rate limit (تجريبي)', { status: 429, retryAfter: 2 });
  }
  let text;
  if (last.includes('"scores"')) {
    const labels = [...new Set([...last.matchAll(/### (?:النسخة|المرشح) ([A-Z])/g)].map((m) => m[1]))];
    text = JSON.stringify({ scores: labels.map((l) => ({ label: l, score: Math.round(4 + Math.random() * 6), reason: 'تقييم تجريبي' })) });
  } else if (last.includes('"parts"')) {
    const n = 2 + (q % 2);
    text = JSON.stringify({ parts: Array.from({ length: n }, (_, i) => ({ title: `المحور ${i + 1}`, instructions: `اكتب عن المحور ${i + 1}`, target_words: 250 })) });
  } else if (last.includes('"issues"')) {
    text = JSON.stringify({ issues: Math.random() < 0.5 ? [] : ['بعض الفقرات تحتاج أمثلة أوضح'] });
  } else if (last.includes('"fixes"')) {
    text = JSON.stringify({ introduction: 'مقدمة تجريبية كتبها المدير.', conclusion: 'خاتمة تجريبية.', fixes: [] });
  } else if (last.includes('"chunks"')) {
    text = JSON.stringify(demoPlan(last));
  } else if (/```|ملف|file_path|الكود/.test(last) && /اكتب محتوى الملف/.test(last)) {
    text = '```js\n// ملف تجريبي\nexport function hello(name) {\n  return `مرحبا ${name}`;\n}\n```';
  } else if (/لخّص|تلخيص/.test(last)) {
    text = 'ملخص تجريبي: ' + prose(60, q);
  } else {
    const want = +(all.match(/حوالي (\d+) كلمة/)?.[1] || 200);
    text = `${prose(Math.min(want, maxTokens / 2), q)}`;
    // نحاكي انقطاع الجواب حتى نجرب نظام الإكمال
    if (maxTokens < 1000 || (Math.random() < 0.2 && !last.includes('أكمل'))) {
      return { text: text.slice(0, Math.floor(text.length / 2)), finish: 'length', inTok: Math.ceil(all.length / 3), outTok: 400, ms: 500 };
    }
  }
  return { text, finish: 'stop', inTok: Math.ceil(all.length / 3), outTok: Math.ceil(text.length / 3), ms: 600 + q * 50 };
}

function demoPlan(req) {
  const wantsCode = /كود|برنامج|code|تطبيق/i.test(req);
  const chunks = [
    { id: 'c1', kind: 'research', title: 'الخلفية والتعريفات', instructions: 'اكتب خلفية الموضوع', target_words: 900, file_path: '', depends_on: [], workers: 3 },
    { id: 'c2', kind: 'research', title: 'الوضع الحالي والأرقام', instructions: 'اجمع الأرقام والحقائق', target_words: 500, file_path: '', depends_on: [], workers: 3 },
    { id: 'c3', kind: 'write', title: 'التوصيات', instructions: 'اكتب توصيات عملية', target_words: 400, file_path: '', depends_on: [], workers: 2 },
    { id: 'img1', kind: 'image', title: 'صورة الغلاف', instructions: 'A wide cinematic illustration of solar panels in a desert at sunset', target_words: 0, file_path: '', depends_on: [], workers: 2 },
  ];
  if (wantsCode) {
    chunks.push({ id: 'f1', kind: 'code', title: 'الدوال الأساسية', instructions: 'اكتب دالة hello', target_words: 0, file_path: 'src/core.js', depends_on: [], workers: 2 });
    chunks.push({ id: 'f2', kind: 'code', title: 'نقطة التشغيل', instructions: 'استورد hello وشغلها', target_words: 0, file_path: 'src/main.js', depends_on: ['f1'], workers: 2 });
  }
  return { title: 'خطة تجريبية', summary: 'هذه خطة تجريبية من المدير الوهمي.', output_kind: wantsCode ? 'mixed' : 'document', global_context: 'اكتب بالعربية الفصحى.', chunks, final_instructions: '' };
}

export async function demoImage(prompt, seed) {
  await sleep(400);
  const hue = (seed * 47) % 360;
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="hsl(${hue},70%,55%)"/><stop offset="1" stop-color="hsl(${(hue + 80) % 360},70%,30%)"/></linearGradient></defs><rect width="512" height="512" fill="url(#g)"/><text x="256" y="256" font-size="22" fill="white" text-anchor="middle" font-family="sans-serif">صورة تجريبية ${seed}</text></svg>`;
  return { buffer: Buffer.from(svg), ext: 'svg' };
}
