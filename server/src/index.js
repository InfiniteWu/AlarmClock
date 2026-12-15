import {
  parseWorkbook,
  validateSnapshot,
  computeVersion,
  diffSnapshots,
  sha256Hex,
  ValidationError,
  DEFAULT_TEMPLATES,
} from './parser/schedule.js';
import { ADMIN_HTML } from './admin.js';

const JSON_HEADERS = { 'Content-Type': 'application/json; charset=utf-8' };
const MAX_UPLOAD_BYTES = 5 * 1024 * 1024;
const STAGED_TTL_SECONDS = 3600;

const latestKey = (year) => `schedule:latest:${year}`;
const historyKey = (year, revision) => `schedule:versions:${year}:${revision}`;
const indexKey = (year) => `schedule:version-index:${year}`;
const stagedKey = (stagedId) => `schedule:staged:${stagedId}`;

function json(data, status = 200, extra = {}) {
  return new Response(JSON.stringify(data), { status, headers: { ...JSON_HEADERS, ...extra } });
}

function errorJson(error, message, status, extra = {}) {
  return json({ error, message, ...extra }, status);
}

function authorized(request, env) {
  const header = request.headers.get('Authorization') || '';
  const token = env.ADMIN_TOKEN || '';
  if (!token) return false;
  return header === `Bearer ${token}`;
}

async function getLatest(env, year) {
  const raw = await env.SCHEDULE_KV.get(latestKey(year));
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function statsForSnapshot(snapshot) {
  const counts = {};
  for (const m of snapshot.months || []) {
    for (const team of snapshot.teams || []) {
      for (const code of m.shifts?.[team] || []) counts[code] = (counts[code] || 0) + 1;
    }
  }
  return {
    months: (snapshot.months || []).length,
    teams: (snapshot.teams || []).length,
    days: (snapshot.months || []).reduce((s, m) => s + m.daysInMonth, 0),
    counts,
  };
}

function normalizeSnapshot(snapshot) {
  const snap = {
    ...snapshot,
    schemaVersion: snapshot.schemaVersion ?? 1,
    teams: snapshot.teams || [],
    shiftTemplates: (snapshot.shiftTemplates && Object.keys(snapshot.shiftTemplates).length > 0)
      ? snapshot.shiftTemplates
      : DEFAULT_TEMPLATES,
    months: snapshot.months || [],
  };
  const availableMonths = snap.months.map((m) => m.month).sort((a, b) => a - b);
  const missingMonths = [];
  for (let m = 1; m <= 12; m++) if (!availableMonths.includes(m)) missingMonths.push(m);
  snap.coverage = {
    availableMonths,
    missingMonths,
    complete: availableMonths.length === 12,
  };
  snap.version = computeVersion(snap);
  return snap;
}

/**
 * 写入顺序：不可变历史版本（KV + R2）→ 版本索引 → latest 指针。
 * KV 不是原子事务；第一版依赖单管理员/单发布流程。
 */
async function publishSnapshot(env, snapshot, opts = {}) {
  const year = snapshot.year;
  const version = computeVersion(snapshot);
  const current = await getLatest(env, year);
  if (current && current.version === version) {
    return {
      unchanged: true,
      year,
      revision: current.revision,
      version: current.version,
      updatedAt: current.updatedAt,
    };
  }
  const revision = (current?.revision || 0) + 1;
  const updatedAt = new Date().toISOString();
  const next = { ...snapshot, revision, updatedAt, version };
  await env.SCHEDULE_KV.put(historyKey(year, revision), JSON.stringify(next));
  if (opts.sourceKey) {
    try {
      const obj = await env.SCHEDULE_R2.get(opts.sourceKey);
      if (obj) {
        const bytes = await obj.arrayBuffer();
        const hash = sha256Hex(new Uint8Array(bytes));
        const finalKey = `schedules/${year}/${revision}-${hash}.xlsx`;
        await env.SCHEDULE_R2.put(finalKey, bytes, {
          httpMetadata: { contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' },
        });
      }
    } catch (_) {
      // 原始文件归档失败不阻塞发布
    }
  }
  let index = [];
  try {
    const raw = await env.SCHEDULE_KV.get(indexKey(year));
    if (raw) index = JSON.parse(raw);
  } catch (_) {
    index = [];
  }
  index = index.filter((e) => e.revision !== revision);
  index.unshift({ revision, version, updatedAt, note: opts.note || '' });
  index.sort((a, b) => b.revision - a.revision);
  await env.SCHEDULE_KV.put(indexKey(year), JSON.stringify(index));
  // 最后更新 latest 指针，避免指向不存在的历史版本
  await env.SCHEDULE_KV.put(latestKey(year), JSON.stringify(next));
  return { unchanged: false, year, revision, version, updatedAt };
}

async function getSnapshotAt(env, year, revision) {
  const latest = await getLatest(env, year);
  if (!latest) return null;
  if (!revision || Number(revision) === latest.revision) return latest;
  const raw = await env.SCHEDULE_KV.get(historyKey(year, Number(revision)));
  if (!raw) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function recomputeCoverage(snapshot) {
  const availableMonths = snapshot.months.map((m) => m.month).sort((a, b) => a - b);
  const missingMonths = [];
  for (let m = 1; m <= 12; m++) if (!availableMonths.includes(m)) missingMonths.push(m);
  snapshot.coverage = { availableMonths, missingMonths, complete: availableMonths.length === 12 };
  snapshot.version = computeVersion(snapshot);
  return snapshot;
}

function mergeMonths(base, incoming) {
  const map = new Map();
  for (const m of base.months || []) map.set(m.month, m);
  for (const m of incoming.months || []) map.set(m.month, m);
  const months = [...map.values()].sort((a, b) => a.month - b.month);
  return {
    ...incoming,
    revision: base.revision,
    months,
    coverage: base.coverage,
    version: '',
  };
}

async function handlePreview(request, env) {
  if (!authorized(request, env)) return errorJson('UNAUTHORIZED', '未授权', 401);
  let form;
  try {
    form = await request.formData();
  } catch {
    return errorJson('BAD_REQUEST', '需要 multipart/form-data', 400);
  }
  const file = form.get('file');
  if (!file || typeof file === 'string' || typeof file.arrayBuffer !== 'function') {
    return errorJson('BAD_REQUEST', '缺少 file 字段', 400);
  }
  if (file.size > MAX_UPLOAD_BYTES) return errorJson('PAYLOAD_TOO_LARGE', '文件超过 5 MB', 413);
  if (!file.name || !file.name.toLowerCase().endsWith('.xlsx')) {
    return errorJson('VALIDATION_FAILED', '只接受 .xlsx 文件', 422, { issues: [{ message: '扩展名必须为 .xlsx' }] });
  }
  const buffer = await file.arrayBuffer();
  const bytes = new Uint8Array(buffer);
  if (bytes.length < 4 || bytes[0] !== 0x50 || bytes[1] !== 0x4b) {
    return errorJson('VALIDATION_FAILED', '不是有效的 xlsx 文件', 422, { issues: [{ message: '文件头不是 zip/xlsx' }] });
  }
  const mode = String(form.get('mode') || 'merge');
  const yearParam = form.get('year') ? Number(form.get('year')) : undefined;
  let parsed;
  try {
    parsed = parseWorkbook(Buffer.from(bytes), {
      fileName: file.name,
      sha256: 'sha256:' + sha256Hex(bytes),
      year: yearParam,
      mode: mode === 'replace' ? 'replace' : 'merge',
    });
  } catch (e) {
    if (e instanceof ValidationError) {
      return errorJson('VALIDATION_FAILED', e.message, 422, { issues: e.issues });
    }
    return errorJson('PARSE_FAILED', `解析失败：${e.message}`, 422);
  }
  const year = parsed.snapshot.year;
  const latest = await getLatest(env, year);
  let baseRevision = 0;
  let base = null;
  if (mode === 'replace') {
    base = latest;
    baseRevision = latest?.revision || 0;
  } else {
    const brRaw = form.get('baseRevision');
    baseRevision = brRaw ? Number(brRaw) : (latest?.revision || 0);
    if (!latest) {
      return errorJson('VALIDATION_FAILED', '没有已发布版本可合并；请使用 replace 上传完整 12 个月', 422, {
        issues: [{ message: 'merge 需要已有发布版本作为基线' }],
      });
    }
    base = await getSnapshotAt(env, year, baseRevision);
    if (!base) {
      return errorJson('VALIDATION_FAILED', `baseRevision ${baseRevision} 不存在`, 422, { issues: [{ message: 'baseRevision 不存在' }] });
    }
  }
  let snapshot = parsed.snapshot;
  if (mode === 'merge') {
    snapshot = mergeMonths(base, parsed.snapshot);
    snapshot = normalizeSnapshot(snapshot);
    // merge 后不允许头部年份被静默更改
    snapshot.year = year;
  } else {
    snapshot = { ...snapshot, version: computeVersion(snapshot) };
  }
  const issues = validateSnapshot(snapshot);
  if (issues.length > 0) {
    return errorJson('VALIDATION_FAILED', '合并后的排班表校验失败', 422, { issues });
  }
  const warnings = [...parsed.warnings];
  if (mode === 'merge') {
    const addedMonths = parsed.snapshot.months.map((m) => m.month);
    warnings.push(`merge 以 revision ${baseRevision} 为基线，覆盖月份：${addedMonths.join(', ')}`);
  }
  const hash = sha256Hex(bytes);
  const sourceKey = `schedules/${year}/staged/${hash}.xlsx`;
  try {
    await env.SCHEDULE_R2.put(sourceKey, bytes, {
      httpMetadata: { contentType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' },
    });
  } catch (_) {
  }
  const stagedId = snapshot.version;
  const staged = {
    stagedId,
    baseRevision,
    snapshot,
    warnings,
    sourceKey,
    createdAt: new Date().toISOString(),
    consumedAt: null,
    publishedRevision: null,
  };
  await env.SCHEDULE_KV.put(stagedKey(stagedId), JSON.stringify(staged), { expirationTtl: STAGED_TTL_SECONDS });
  const diff = diffSnapshots(base, snapshot);
  const stats = statsForSnapshot(snapshot);
  return json({
    stagedId,
    year,
    baseRevision,
    proposedRevision: (latest?.revision || 0) + 1,
    summary: stats,
    warnings,
    diff,
  });
}

async function handlePublish(request, env) {
  if (!authorized(request, env)) return errorJson('UNAUTHORIZED', '未授权', 401);
  let body;
  try {
    body = await request.json();
  } catch {
    return errorJson('BAD_REQUEST', '请求体必须是 JSON', 400);
  }
  const stagedId = body.stagedId;
  if (!stagedId) return errorJson('BAD_REQUEST', '缺少 stagedId', 400);
  const raw = await env.SCHEDULE_KV.get(stagedKey(stagedId));
  if (!raw) return errorJson('STAGED_NOT_FOUND', '预览已过期或不存在，请重新上传预览', 404);
  const staged = JSON.parse(raw);
  if (staged.consumedAt) {
    return errorJson('STAGED_ALREADY_PUBLISHED', '该预览已发布，请重新预览', 409, { publishedRevision: staged.publishedRevision });
  }
  const year = staged.snapshot.year;
  const current = await getLatest(env, year);
  const currentRevision = current?.revision || 0;
  const providedBase = Number(body.baseRevision ?? 0);
  if (providedBase !== currentRevision) {
    return errorJson('BASE_VERSION_CHANGED', '预览后已有新版本发布，请重新预览', 409, {
      expectedBaseRevision: providedBase,
      currentRevision,
    });
  }
  let snapshot = normalizeSnapshot({ ...staged.snapshot, year });
  // 保持 merge 后的版本/覆盖率一致
  const issues = validateSnapshot(snapshot);
  if (issues.length > 0) {
    return errorJson('VALIDATION_FAILED', '发布前校验失败', 422, { issues });
  }
  if (current && current.version === snapshot.version) {
    staged.consumedAt = new Date().toISOString();
    staged.publishedRevision = current.revision;
    await env.SCHEDULE_KV.put(stagedKey(stagedId), JSON.stringify(staged), { expirationTtl: STAGED_TTL_SECONDS });
    return json({
      year,
      revision: current.revision,
      version: current.version,
      updatedAt: current.updatedAt,
      unchanged: true,
      baseRevision: currentRevision,
    });
  }
  const result = await publishSnapshot(env, snapshot, { note: body.note || '', sourceKey: staged.sourceKey });
  staged.consumedAt = new Date().toISOString();
  staged.publishedRevision = result.revision;
  await env.SCHEDULE_KV.put(stagedKey(stagedId), JSON.stringify(staged), { expirationTtl: STAGED_TTL_SECONDS });
  return json({ ...result, baseRevision: currentRevision });
}

async function handleImport(request, env) {
  if (!authorized(request, env)) return errorJson('UNAUTHORIZED', '未授权', 401);
  let body;
  try {
    body = await request.json();
  } catch {
    return errorJson('BAD_REQUEST', '请求体必须是 JSON', 400);
  }
  const input = body.snapshot || body;
  const note = body.note || '导入 JSON';
  let snapshot;
  try {
    snapshot = normalizeSnapshot(input);
  } catch (e) {
    return errorJson('VALIDATION_FAILED', `快照格式错误：${e.message}`, 422);
  }
  const issues = validateSnapshot(snapshot);
  if (issues.length > 0) return errorJson('VALIDATION_FAILED', '快照校验失败', 422, { issues });
  const result = await publishSnapshot(env, snapshot, { note });
  return json(result);
}

async function handleRollback(request, env) {
  if (!authorized(request, env)) return errorJson('UNAUTHORIZED', '未授权', 401);
  let body;
  try {
    body = await request.json();
  } catch {
    return errorJson('BAD_REQUEST', '请求体必须是 JSON', 400);
  }
  const year = Number(body.year);
  const revision = Number(body.revision);
  if (!Number.isInteger(year) || !Number.isInteger(revision)) return errorJson('BAD_REQUEST', 'year/revision 非法', 400);
  const target = await env.SCHEDULE_KV.get(historyKey(year, revision));
  if (!target) return errorJson('NOT_FOUND', '目标版本不存在', 404);
  const targetSnap = JSON.parse(target);
  const current = await getLatest(env, year);
  if (current && current.version === targetSnap.version) {
    return json({ unchanged: true, year, revision: current.revision, version: current.version, updatedAt: current.updatedAt });
  }
  const snapshot = normalizeSnapshot({ ...targetSnap, year });
  const result = await publishSnapshot(env, snapshot, { note: body.note || `回滚到 r${revision}` });
  return json({ ...result, rolledBackFromRevision: revision });
}

async function handleVersions(env, year) {
  let index = [];
  try {
    const raw = await env.SCHEDULE_KV.get(indexKey(year));
    if (raw) index = JSON.parse(raw);
  } catch (_) {
    index = [];
  }
  index.sort((a, b) => b.revision - a.revision);
  return json({ year, versions: index });
}

async function handleLatest(request, env, year) {
  const latest = await getLatest(env, year);
  if (!latest) return errorJson('NOT_FOUND', `${year} 年排班表尚未发布`, 404);
  const etag = `"${latest.version}"`;
  const inm = request.headers.get('If-None-Match');
  if (inm && (inm.trim() === etag || inm.trim() === `W/${etag}` || inm.trim() === '*')) {
    return new Response(null, {
      status: 304,
      headers: { ETag: etag, 'Cache-Control': 'public, max-age=60, must-revalidate', 'Access-Control-Allow-Origin': '*' },
    });
  }
  return new Response(JSON.stringify(latest), {
    status: 200,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      ETag: etag,
      'Cache-Control': 'public, max-age=60, must-revalidate',
      'Access-Control-Allow-Origin': '*',
    },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname.replace(/\/+$/, '') || '/';
    try {
      if (request.method === 'OPTIONS') {
        return new Response(null, {
          status: 204,
          headers: {
            'Access-Control-Allow-Origin': '*',
            'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
            'Access-Control-Allow-Headers': 'Content-Type, Authorization, If-None-Match',
          },
        });
      }
      if (path === '/health' && request.method === 'GET') {
        return json({ status: 'ok', service: 'alarmclock-schedule', time: new Date().toISOString() });
      }
      if (path === '/admin' && request.method === 'GET') {
        return new Response(ADMIN_HTML, { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
      }
      if (path === '/api/v1/schedule/latest' && request.method === 'GET') {
        const year = Number(url.searchParams.get('year') || '2027');
        if (!Number.isInteger(year)) return errorJson('BAD_REQUEST', 'year 非法', 400);
        return handleLatest(request, env, year);
      }
      if (path === '/api/v1/schedule/versions' && request.method === 'GET') {
        const year = Number(url.searchParams.get('year') || '2027');
        if (!Number.isInteger(year)) return errorJson('BAD_REQUEST', 'year 非法', 400);
        return handleVersions(env, year);
      }
      const verMatch = path.match(/^\/api\/v1\/schedule\/versions\/(\d+)$/);
      if (verMatch && request.method === 'GET') {
        const year = Number(url.searchParams.get('year') || '2027');
        const revision = Number(verMatch[1]);
        const raw = await env.SCHEDULE_KV.get(historyKey(year, revision));
        if (!raw) return errorJson('NOT_FOUND', '版本不存在', 404);
        return new Response(raw, {
          headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'public, max-age=3600' },
        });
      }
      if (path === '/admin/api/schedule/preview' && request.method === 'POST') return await handlePreview(request, env);
      if (path === '/admin/api/schedule/publish' && request.method === 'POST') return await handlePublish(request, env);
      if (path === '/admin/api/schedule/rollback' && request.method === 'POST') return await handleRollback(request, env);
      if (path === '/admin/api/schedule/import' && request.method === 'POST') return await handleImport(request, env);
      return errorJson('NOT_FOUND', '接口不存在', 404);
    } catch (e) {
      return errorJson('INTERNAL_ERROR', e.message || '服务器内部错误', 500);
    }
  },
};
