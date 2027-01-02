// كل المزودين المجانيين. أغلبهم يحجون بصيغة OpenAI، فنفس دالة الطلب تشتغل لكلهم
import { getKey, getCloudflareAccount, getSettings } from './settings.js';
import { stripThinking, sleep } from './util.js';
import { demoChat, demoModels, demoImage } from './demo.js';

export class ProviderError extends Error {
  constructor(message, { status = 0, retryAfter = 0, fatal = false, daily = false } = {}) {
    super(message);
    this.status = status;
    this.retryAfter = retryAfter;
    this.fatal = fatal; // غلط بالمفتاح أو النموذج: لا تعيد المحاولة بنفس النموذج
    this.daily = daily; // خلصت الحصة اليومية
  }
}

const NOT_CHAT = /embed|whisper|tts|audio|speech|transcri|guard|moderat|rerank|retriev|ocr|flux|stable-diffusion|sdxl|dall|imagen|veo|image-gen|bge-|e5-|clip|nv-embed|parse|safety|reward|vision-only|aqa|live|realtime|lyria|native-audio|computer-use/i;

async function getJSON(url, headers = {}) {
  const res = await fetch(url, { headers, signal: AbortSignal.timeout(30000) });
  if (!res.ok) throw new Error(`${res.status} ${(await res.text()).slice(0, 200)}`);
  return res.json();
}

const bearer = (k) => (k ? { Authorization: `Bearer ${k}` } : {});

// conc: كم طلب بنفس الوقت | gap: أقل فاصل (ملي ثانية) بين طلبين لنفس المزود
export const PROVIDERS = {
  openrouter: {
    name: 'OpenRouter (النماذج المجانية)',
    signup: 'https://openrouter.ai/keys',
    note: 'عشرات النماذج المجانية: DeepSeek وLlama وQwen وMistral وGemma وغيرها.',
    base: () => 'https://openrouter.ai/api/v1',
    headers: (k) => ({ ...bearer(k), 'X-Title': 'Mudeer' }),
    conc: 2, gap: 3500,
    async list(k) {
      const j = await getJSON('https://openrouter.ai/api/v1/models', bearer(k));
      return j.data
        .filter((m) => (m.id.endsWith(':free') || (m.pricing && +m.pricing.prompt === 0 && +m.pricing.completion === 0)))
        .filter((m) => !m.architecture?.output_modalities || m.architecture.output_modalities.includes('text'))
        .map((m) => ({ model: m.id, label: m.name, context: m.context_length, maxOut: m.top_provider?.max_completion_tokens }));
    },
  },
  google: {
    name: 'Google AI Studio (Gemini)',
    signup: 'https://aistudio.google.com/apikey',
    note: 'نماذج Gemini، سياق طويل جدًا، ممتازة للبحث والتلخيص.',
    base: () => 'https://generativelanguage.googleapis.com/v1beta/openai',
    headers: bearer,
    conc: 2, gap: 4500,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data
        .map((m) => m.id.replace(/^models\//, ''))
        .filter((id) => /^(gemini|gemma)/.test(id))
        .map((id) => ({ model: id, label: id, context: /gemini/.test(id) ? 1000000 : 32000, maxOut: /gemini/.test(id) ? 16000 : 8000 }));
    },
  },
  groq: {
    name: 'Groq',
    signup: 'https://console.groq.com/keys',
    note: 'أسرع شي. Llama وQwen وgpt-oss وKimi.',
    base: () => 'https://api.groq.com/openai/v1',
    headers: bearer,
    conc: 3, gap: 2200,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data.filter((m) => m.active !== false)
        .map((m) => ({ model: m.id, label: m.id, context: m.context_window, maxOut: m.max_completion_tokens }));
    },
  },
  cerebras: {
    name: 'Cerebras',
    signup: 'https://cloud.cerebras.ai/',
    note: 'سريع جدًا، حصة يومية كبيرة.',
    base: () => 'https://api.cerebras.ai/v1',
    headers: bearer,
    conc: 2, gap: 2200,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data.map((m) => ({ model: m.id, label: m.id, context: 32000 }));
    },
  },
  mistral: {
    name: 'Mistral (الطبقة المجانية)',
    signup: 'https://console.mistral.ai/api-keys',
    note: 'Mistral Large وCodestral وغيرها. طلب واحد بالثانية.',
    base: () => 'https://api.mistral.ai/v1',
    headers: bearer,
    conc: 1, gap: 1300,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data
        .filter((m) => m.capabilities?.completion_chat !== false && !m.deprecation)
        .filter((m) => m.id.endsWith('-latest') || !/\d{4}$/.test(m.id))
        .map((m) => ({ model: m.id, label: m.name || m.id, context: m.max_context_length }));
    },
  },
  github: {
    name: 'GitHub Models',
    signup: 'https://github.com/settings/personal-access-tokens',
    note: 'GPT وLlama وDeepSeek وPhi وغيرها. المفتاح توكن GitHub عادي بصلاحية models:read.',
    base: () => 'https://models.github.ai/inference',
    headers: (k) => ({ ...bearer(k), Accept: 'application/json' }),
    conc: 2, gap: 5000,
    async list(k) {
      const j = await getJSON('https://models.github.ai/catalog/models', { ...bearer(k), Accept: 'application/json' });
      return j
        .filter((m) => !m.supported_output_modalities || m.supported_output_modalities.includes('text'))
        .map((m) => ({ model: m.id, label: m.name || m.id, context: m.limits?.max_input_tokens, maxOut: m.limits?.max_output_tokens }));
    },
  },
  cloudflare: {
    name: 'Cloudflare Workers AI',
    signup: 'https://dash.cloudflare.com/profile/api-tokens',
    note: 'عشرات النماذج + صور FLUX. يحتاج توكن ورقم الحساب (Account ID).',
    base: () => `https://api.cloudflare.com/client/v4/accounts/${getCloudflareAccount()}/ai/v1`,
    headers: bearer,
    conc: 3, gap: 600,
    ready: () => !!getCloudflareAccount(),
    async list(k) {
      const acc = getCloudflareAccount();
      const j = await getJSON(`https://api.cloudflare.com/client/v4/accounts/${acc}/ai/models/search?task=Text%20Generation&per_page=200`, bearer(k));
      return j.result.map((m) => {
        const ctx = m.properties?.find((p) => p.property_id === 'context_window')?.value;
        return { model: m.name, label: m.name.split('/').pop(), context: ctx ? +ctx : 8000, maxOut: 4000 };
      });
    },
  },
  huggingface: {
    name: 'Hugging Face',
    signup: 'https://huggingface.co/settings/tokens',
    note: 'آلاف النماذج عبر الموجّه. الرصيد المجاني صغير شهريًا.',
    base: () => 'https://router.huggingface.co/v1',
    headers: bearer,
    conc: 2, gap: 2500,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data.map((m) => {
        const ctx = m.providers?.find((p) => p.context_length)?.context_length;
        return { model: m.id, label: m.id.split('/').pop(), context: ctx || 32000, lowPriority: true };
      });
    },
  },
  cohere: {
    name: 'Cohere (مفتاح تجريبي)',
    signup: 'https://dashboard.cohere.com/api-keys',
    note: 'Command A وغيرها. المفتاح التجريبي محدود بالشهر.',
    base: () => 'https://api.cohere.ai/compatibility/v1',
    headers: bearer,
    conc: 1, gap: 6500,
    async list(k) {
      const j = await getJSON('https://api.cohere.com/v1/models?endpoint=chat&page_size=100', bearer(k));
      return j.models.map((m) => ({ model: m.name, label: m.name, context: m.context_length }));
    },
  },
  nvidia: {
    name: 'NVIDIA NIM',
    signup: 'https://build.nvidia.com/',
    note: 'عشرات النماذج المفتوحة، رصيد مجاني عند التسجيل.',
    base: () => 'https://integrate.api.nvidia.com/v1',
    headers: bearer,
    conc: 2, gap: 1600,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data.map((m) => ({ model: m.id, label: m.id.split('/').pop(), context: 32000 }));
    },
  },
  sambanova: {
    name: 'SambaNova',
    signup: 'https://cloud.sambanova.ai/apis',
    note: 'نماذج كبيرة (DeepSeek وLlama) بسرعة عالية.',
    base: () => 'https://api.sambanova.ai/v1',
    headers: bearer,
    conc: 1, gap: 3500,
    async list(k) {
      const j = await getJSON(`${this.base()}/models`, bearer(k));
      return j.data.map((m) => ({ model: m.id, label: m.id, context: m.context_length, maxOut: m.max_completion_tokens }));
    },
  },
  pollinations: {
    name: 'Pollinations (بدون مفتاح)',
    signup: 'https://auth.pollinations.ai/',
    note: 'نصوص وصور بدون تسجيل. المفتاح اختياري ويرفع الحدود.',
    base: () => 'https://text.pollinations.ai/openai',
    chatUrl: () => 'https://text.pollinations.ai/openai',
    headers: bearer,
    noKeyNeeded: true,
    conc: 1, gap: 5000,
    async list() {
      const j = await getJSON('https://text.pollinations.ai/models');
      return (Array.isArray(j) ? j : [])
        .filter((m) => !m.audio && (!m.output_modalities || m.output_modalities.includes('text')))
        .map((m) => ({ model: m.name, label: `${m.name}`, context: 16000, maxOut: 4000, lowPriority: true }));
    },
  },
  ollama: {
    name: 'Ollama (على جهازك)',
    signup: 'https://ollama.com/download',
    note: 'إذا عندك كمبيوتر قوي: نماذج محلية بلا حدود. ضع الرابط مثل http://localhost:11434',
    base: () => `${getSettings().ollamaUrl.replace(/\/$/, '')}/v1`,
    headers: () => ({}),
    noKeyNeeded: true,
    ready: () => !!getSettings().ollamaUrl,
    conc: 1, gap: 0,
    async list() {
      const j = await getJSON(`${this.base()}/models`);
      return j.data.map((m) => ({ model: m.id, label: m.id, context: 8000 }));
    },
  },
  demo: {
    name: 'تجريبي (بدون إنترنت)',
    note: 'نماذج وهمية حتى تجرب البرنامج بدون أي مفتاح.',
    noKeyNeeded: true,
    ready: () => getSettings().demoMode,
    conc: 6, gap: 50,
    list: async () => demoModels(),
  },
};

export function providerReady(id) {
  const p = PROVIDERS[id];
  if (!p) return false;
  if (p.ready && !p.ready()) return false;
  if (id === 'demo') return true;
  if (id === 'pollinations' && getSettings().demoMode) return false;
  return p.noKeyNeeded || !!getKey(id);
}

export function isChatModel(id) {
  return !NOT_CHAT.test(id);
}

// طلب محادثة واحد. يرجع النص وسبب التوقف والتوكنز
export async function chatOnce(entry, messages, { maxTokens = 4000, temperature = 0.6, timeoutMs = 240000 } = {}) {
  const p = PROVIDERS[entry.provider];
  if (entry.provider === 'demo') return demoChat(entry, messages, maxTokens);
  const key = getKey(entry.provider);
  const url = p.chatUrl ? p.chatUrl() : `${p.base()}/chat/completions`;
  const body = { model: entry.model, messages, max_tokens: maxTokens, temperature };
  const started = Date.now();
  let res;
  try {
    res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', ...p.headers(key) },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (e) {
    throw new ProviderError(`شبكة: ${e.message}`, { status: 0 });
  }
  const raw = await res.text();
  if (!res.ok) {
    const ra = +(res.headers.get('retry-after') || 0);
    const daily = /per.?day|daily|quota|free-models-per-day|exceeded your/i.test(raw);
    const fatal = [400, 401, 403, 404, 413, 422].includes(res.status) && !/rate|overload|busy/i.test(raw);
    throw new ProviderError(`${res.status}: ${raw.slice(0, 300)}`, { status: res.status, retryAfter: ra, fatal, daily: res.status === 429 && daily });
  }
  let j;
  try { j = JSON.parse(raw); } catch { throw new ProviderError(`جواب مو JSON: ${raw.slice(0, 200)}`); }
  if (j.error) throw new ProviderError(`خطأ: ${JSON.stringify(j.error).slice(0, 300)}`, { status: 500 });
  const choice = j.choices?.[0];
  const content = choice?.message?.content;
  const text = typeof content === 'string' ? content : Array.isArray(content) ? content.map((c) => c.text || '').join('') : '';
  return {
    text: stripThinking(text),
    finish: choice?.finish_reason || 'stop',
    inTok: j.usage?.prompt_tokens || 0,
    outTok: j.usage?.completion_tokens || 0,
    ms: Date.now() - started,
  };
}

// ---------- الصور ----------
export const IMAGE_MODELS = [
  { id: 'pollinations/flux', provider: 'pollinations', model: 'flux', label: 'Pollinations FLUX' },
  { id: 'pollinations/turbo', provider: 'pollinations', model: 'turbo', label: 'Pollinations Turbo' },
  { id: 'pollinations/kontext', provider: 'pollinations', model: 'kontext', label: 'Pollinations Kontext' },
  { id: 'cloudflare/flux-1-schnell', provider: 'cloudflare', model: '@cf/black-forest-labs/flux-1-schnell', label: 'Cloudflare FLUX schnell' },
  { id: 'cloudflare/sdxl-lightning', provider: 'cloudflare', model: '@cf/bytedance/stable-diffusion-xl-lightning', label: 'Cloudflare SDXL Lightning' },
  { id: 'huggingface/flux-schnell', provider: 'huggingface', model: 'black-forest-labs/FLUX.1-schnell', label: 'HF FLUX.1 schnell' },
  { id: 'huggingface/sd-3.5', provider: 'huggingface', model: 'stabilityai/stable-diffusion-3.5-large', label: 'HF SD 3.5 Large' },
  { id: 'demo/image', provider: 'demo', model: 'demo', label: 'صورة تجريبية' },
];

export function readyImageModels() {
  return IMAGE_MODELS.filter((m) => providerReady(m.provider) && !getSettings().disabledModels.includes(m.id));
}

// يرجع { buffer, ext }
export async function generateImage(m, prompt, seed) {
  if (m.provider === 'demo') return demoImage(prompt, seed);
  const key = getKey(m.provider);
  let res;
  if (m.provider === 'pollinations') {
    const u = `https://image.pollinations.ai/prompt/${encodeURIComponent(prompt.slice(0, 1500))}?width=1024&height=1024&nologo=true&seed=${seed}&model=${m.model}`;
    res = await fetch(u, { headers: bearer(key), signal: AbortSignal.timeout(180000) });
  } else if (m.provider === 'cloudflare') {
    res = await fetch(`https://api.cloudflare.com/client/v4/accounts/${getCloudflareAccount()}/ai/run/${m.model}`, {
      method: 'POST',
      headers: { ...bearer(key), 'Content-Type': 'application/json' },
      body: JSON.stringify({ prompt: prompt.slice(0, 2000), seed }),
      signal: AbortSignal.timeout(180000),
    });
    const ct = res.headers.get('content-type') || '';
    if (res.ok && ct.includes('json')) {
      const j = await res.json();
      if (!j.result?.image) throw new ProviderError('ما رجعت صورة');
      return { buffer: Buffer.from(j.result.image, 'base64'), ext: 'jpg' };
    }
  } else if (m.provider === 'huggingface') {
    res = await fetch(`https://router.huggingface.co/hf-inference/models/${m.model}`, {
      method: 'POST',
      headers: { ...bearer(key), 'Content-Type': 'application/json' },
      body: JSON.stringify({ inputs: prompt.slice(0, 2000), parameters: { seed } }),
      signal: AbortSignal.timeout(180000),
    });
  }
  if (!res.ok) {
    const t = await res.text();
    throw new ProviderError(`${res.status}: ${t.slice(0, 200)}`, { status: res.status, fatal: [401, 403, 404].includes(res.status) });
  }
  const ct = res.headers.get('content-type') || 'image/jpeg';
  if (!ct.startsWith('image/')) throw new ProviderError(`مو صورة: ${ct}`);
  return { buffer: Buffer.from(await res.arrayBuffer()), ext: ct.includes('png') ? 'png' : 'jpg' };
}

export { sleep };
