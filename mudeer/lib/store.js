// حفظ كل شي بملفات JSON داخل مجلد data/ (بدون قاعدة بيانات)
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
export const DATA_DIR = process.env.MUDEER_DATA || path.join(here, '..', 'data');
export const JOBS_DIR = path.join(DATA_DIR, 'jobs');
fs.mkdirSync(JOBS_DIR, { recursive: true });

export function readJSON(file, fallback) {
  try {
    return JSON.parse(fs.readFileSync(path.join(DATA_DIR, file), 'utf8'));
  } catch {
    return fallback;
  }
}

export function writeJSON(file, data) {
  const full = path.join(DATA_DIR, file);
  fs.mkdirSync(path.dirname(full), { recursive: true });
  const tmp = full + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(data, null, 1));
  fs.renameSync(tmp, full);
}

// حفظ مؤجل حتى ما نكتب الملف مية مرة بالثانية
const timers = new Map();
export function writeJSONDebounced(file, getData, ms = 1500) {
  if (timers.has(file)) return;
  timers.set(file, setTimeout(() => {
    timers.delete(file);
    writeJSON(file, getData());
  }, ms));
}

export function jobDir(id) {
  const d = path.join(JOBS_DIR, id);
  fs.mkdirSync(d, { recursive: true });
  return d;
}
