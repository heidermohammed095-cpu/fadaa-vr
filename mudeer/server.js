// خادم البرنامج: واجهة ويب + API. شغّله بـ: node server.js
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { getSettings, updateSettings, publicSettings, getPassword, getKey } from './lib/settings.js';
import { PROVIDERS, providerReady, IMAGE_MODELS } from './lib/providers.js';
import { discover, leaderboard, providerStatus, discoveryLog, getStats, allModels, readyModels, runChat } from './lib/registry.js';
import { claudeAvailable } from './lib/manager.js';
import { loadJobs, listJobs, getJob, createJob, stopJob, resumeJob, deleteJob } from './lib/orchestrator.js';
import { JOBS_DIR } from './lib/store.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const PUBLIC = path.join(here, 'public');
const PORT = +process.env.PORT || 3939;
const HOST = process.env.HOST || '127.0.0.1';

const MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.md': 'text/markdown; charset=utf-8', '.json': 'application/json', '.zip': 'application/zip',
  '.png': 'image/png', '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.svg': 'image/svg+xml', '.webp': 'image/webp',
};

function send(res, status, data) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(data));
}

function sendFile(res, file, download) {
  if (!fs.existsSync(file) || !fs.statSync(file).isFile()) return send(res, 404, { error: 'ما موجود' });
  const ext = path.extname(file).toLowerCase();
  const headers = { 'Content-Type': MIME[ext] || 'text/plain; charset=utf-8' };
  if (download) headers['Content-Disposition'] = `attachment; filename*=UTF-8''${encodeURIComponent(path.basename(file))}`;
  res.writeHead(200, headers);
  fs.createReadStream(file).pipe(res);
}

async function body(req) {
  let raw = '';
  for await (const c of req) {
    raw += c;
    if (raw.length > 30e6) throw new Error('الطلب كبير جدًا');
  }
  return raw ? JSON.parse(raw) : {};
}

function authorized(req, url) {
  const pw = getPassword();
  if (!pw) return true;
  return req.headers['x-mudeer-password'] === pw || url.searchParams.get('p') === pw;
}

function stateInfo() {
  const models = allModels();
  const ready = readyModels();
  const counts = {};
  for (const m of models) counts[m.provider] = (counts[m.provider] || 0) + 1;
  return {
    settings: publicSettings(),
    claude: claudeAvailable(),
    providers: Object.entries(PROVIDERS).map(([id, p]) => ({
      id, name: p.name, note: p.note, signup: p.signup, ready: providerReady(id),
      needsKey: !p.noKeyNeeded, hasKey: !!getKey(id), models: counts[id] || 0,
    })),
    imageModels: IMAGE_MODELS.filter((m) => providerReady(m.provider)).map((m) => m.label),
    totalModels: models.length,
    readyModels: ready.length,
    stats: getStats(),
  };
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, 'http://x');
  const p = url.pathname;
  try {
    if (!p.startsWith('/api/')) {
      const file = path.join(PUBLIC, p === '/' ? 'index.html' : path.normalize(p).replace(/^(\.\.[/\\])+/, ''));
      if (!file.startsWith(PUBLIC)) return send(res, 403, {});
      return sendFile(res, file);
    }
    if (!authorized(req, url)) return send(res, 401, { error: 'كلمة السر غلط' });

    if (p === '/api/state' && req.method === 'GET') return send(res, 200, stateInfo());

    if (p === '/api/settings' && req.method === 'POST') {
      const b = await body(req);
      const allowed = ['keys', 'cloudflareAccountId', 'ollamaUrl', 'managerModel', 'managerEffort', 'useFreeManagerIfNoClaude', 'depth', 'claudeReview', 'explore', 'maxContinues', 'imagesPerPrompt', 'demoMode', 'password'];
      const patch = Object.fromEntries(Object.entries(b).filter(([k]) => allowed.includes(k)));
      updateSettings(patch);
      return send(res, 200, stateInfo());
    }

    if (p === '/api/discover' && req.method === 'POST') {
      const r = await discover();
      return send(res, 200, r);
    }

    if (p === '/api/models' && req.method === 'GET') {
      return send(res, 200, { models: leaderboard(), providers: providerStatus(), discovery: discoveryLog });
    }

    if (p === '/api/models/toggle' && req.method === 'POST') {
      const { id, disabled } = await body(req);
      const set = new Set(getSettings().disabledModels);
      if (disabled) set.add(id); else set.delete(id);
      updateSettings({ disabledModels: [...set] });
      return send(res, 200, { ok: true });
    }

    if (p === '/api/test-provider' && req.method === 'POST') {
      const { provider } = await body(req);
      const m = readyModels().filter((x) => x.provider === provider).sort((a, b) => b.context - a.context)[0];
      if (!m) return send(res, 400, { error: 'ماكو نماذج جاهزة لهذا المزود. اضغط اكتشاف النماذج أولًا.' });
      try {
        const r = await runChat(m, [{ role: 'user', content: 'قل مرحبا بكلمة واحدة فقط.' }], { maxTokens: 50, continues: 0 });
        return send(res, 200, { ok: true, model: m.label, reply: r.text.slice(0, 200), ms: r.ms });
      } catch (e) {
        return send(res, 200, { ok: false, model: m.label, error: e.message.slice(0, 300) });
      }
    }

    if (p === '/api/jobs' && req.method === 'GET') return send(res, 200, listJobs());
    if (p === '/api/jobs' && req.method === 'POST') {
      const b = await body(req);
      if (!b.request || !b.request.trim()) return send(res, 400, { error: 'اكتب طلبك' });
      if (!readyModels().length) return send(res, 400, { error: 'ماكو ولا نموذج جاهز. حط مفتاح واحد على الأقل بالإعدادات (أو شغّل الوضع التجريبي) واضغط اكتشاف النماذج.' });
      const j = createJob({ request: b.request.trim(), attachment: b.attachment || '', depth: b.depth, claudeReview: b.claudeReview });
      return send(res, 200, { id: j.id });
    }

    const m = p.match(/^\/api\/jobs\/([\w-]+)(?:\/(.*))?$/);
    if (m) {
      const j = getJob(m[1]);
      if (!j) return send(res, 404, { error: 'المهمة ما موجودة' });
      const action = m[2] || '';
      if (!action && req.method === 'GET') {
        const since = +(url.searchParams.get('since') || 0);
        const { attachment, stopRequested, ...rest } = j;
        return send(res, 200, { ...rest, attachmentLength: attachment?.length || 0, log: j.log.filter((l) => l.t > since) });
      }
      if (!action && req.method === 'DELETE') return send(res, 200, { ok: deleteJob(j.id) });
      if (action === 'stop' && req.method === 'POST') return send(res, 200, { ok: stopJob(j.id) });
      if (action === 'resume' && req.method === 'POST') return send(res, 200, { ok: resumeJob(j.id) });
      if (action.startsWith('file/')) {
        const rel = decodeURIComponent(action.slice(5));
        const base = path.join(JOBS_DIR, j.id);
        const file = path.normalize(path.join(base, rel));
        if (!file.startsWith(base + path.sep) || file.endsWith('job.json')) return send(res, 403, {});
        return sendFile(res, file, url.searchParams.has('download'));
      }
    }
    send(res, 404, { error: 'ما موجود' });
  } catch (e) {
    console.error(e);
    send(res, 500, { error: e.message });
  }
});

server.listen(PORT, HOST, async () => {
  console.log(`\n  المدير شغّال: http://${HOST === '0.0.0.0' ? 'localhost' : HOST}:${PORT}\n`);
  if (HOST !== '127.0.0.1' && HOST !== 'localhost' && !getPassword()) {
    console.log('  ⚠ البرنامج مفتوح على الشبكة بدون كلمة سر. حط MUDEER_PASSWORD أو كلمة سر بالإعدادات.\n');
  }
  loadJobs();
  try {
    const r = await discover();
    console.log(`  اكتشفت ${r.count} نموذج من المزودين الجاهزين.`);
  } catch (e) {
    console.log('  فشل الاكتشاف:', e.message);
  }
  // إعادة الاكتشاف كل 6 ساعات لأن النماذج المجانية تتغير
  setInterval(() => discover().catch(() => {}), 6 * 3600000);
});
