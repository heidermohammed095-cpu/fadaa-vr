// الإعدادات والمفاتيح. المفاتيح تنحفظ بـ data/settings.json أو تنقرا من متغيرات البيئة
import { readJSON, writeJSON } from './store.js';

export const DEPTHS = {
  // workers: كم نموذج يكتب نفس القطعة | judges: كم حَكَم يقيّم
  // chunkWords: أكبر حجم للقطعة قبل ما تتقطع أكثر | merge: دمج أفضل الأجوبة | refine: جولات نقد وتصحيح
  quick: { label: 'سريع', workers: 1, judges: 0, chunkWords: 1200, merge: false, refine: 0 },
  normal: { label: 'عادي', workers: 2, judges: 1, chunkWords: 800, merge: false, refine: 0 },
  deep: { label: 'عميق', workers: 3, judges: 2, chunkWords: 600, merge: true, refine: 1 },
  max: { label: 'أقصى شي', workers: 5, judges: 3, chunkWords: 450, merge: true, refine: 2 },
};

const DEFAULTS = {
  keys: {},
  cloudflareAccountId: '',
  ollamaUrl: '',
  managerModel: 'claude-opus-5-6',
  managerEffort: 'medium',
  useFreeManagerIfNoClaude: true,
  depth: 'deep',
  claudeReview: 'full', // none | light | full
  explore: 0.25, // نسبة تجربة نماذج جديدة بدل الأفضل
  maxContinues: 5, // كم مرة نكمل جواب انقطع
  imagesPerPrompt: 3,
  demoMode: false,
  disabledModels: [],
  password: '',
};

const ENV_KEYS = {
  anthropic: 'ANTHROPIC_API_KEY',
  openrouter: 'OPENROUTER_API_KEY',
  google: 'GEMINI_API_KEY',
  groq: 'GROQ_API_KEY',
  cerebras: 'CEREBRAS_API_KEY',
  mistral: 'MISTRAL_API_KEY',
  github: 'GITHUB_MODELS_TOKEN',
  cloudflare: 'CLOUDFLARE_API_TOKEN',
  huggingface: 'HF_TOKEN',
  cohere: 'COHERE_API_KEY',
  nvidia: 'NVIDIA_API_KEY',
  sambanova: 'SAMBANOVA_API_KEY',
  pollinations: 'POLLINATIONS_TOKEN',
};

let settings = { ...DEFAULTS, ...readJSON('settings.json', {}) };

export function getSettings() {
  return settings;
}

export function getKey(provider) {
  return settings.keys[provider] || process.env[ENV_KEYS[provider]] || '';
}

export function getCloudflareAccount() {
  return settings.cloudflareAccountId || process.env.CLOUDFLARE_ACCOUNT_ID || '';
}

export function getPassword() {
  return settings.password || process.env.MUDEER_PASSWORD || '';
}

export function updateSettings(patch) {
  const next = { ...settings, ...patch };
  if (patch.keys) {
    next.keys = { ...settings.keys };
    for (const [k, v] of Object.entries(patch.keys)) {
      if (v === null || v === '') delete next.keys[k];
      else if (typeof v === 'string' && !v.includes('•')) next.keys[k] = v.trim();
    }
  }
  settings = next;
  writeJSON('settings.json', settings);
  return settings;
}

// نسخة آمنة للواجهة: المفاتيح مخفية
export function publicSettings() {
  const masked = {};
  for (const p of Object.keys(ENV_KEYS)) {
    const k = getKey(p);
    masked[p] = k ? '••••' + k.slice(-4) : '';
  }
  const { keys, password, ...rest } = settings;
  return { ...rest, keys: masked, hasPassword: !!getPassword(), depths: DEPTHS };
}
