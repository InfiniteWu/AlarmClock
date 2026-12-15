import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import crypto from 'node:crypto';
import * as XLSX from 'xlsx';
import { parseWorkbook, validateSnapshot, diffSnapshots, computeVersion, ValidationError } from '../src/parser/schedule.js';

function makeOneMonthWorkbook() {
  const rows = [['2027年测试排班表']];
  const header = ['日期', null];
  for (let d = 1; d <= 31; d++) header.push(d);
  rows.push(header);
  for (const team of ['1班', '2班', '3班', '4班', '5班']) {
    const row = [team === '1班' ? '1月' : null, team];
    for (let d = 1; d <= 31; d++) row.push('白');
    rows.push(row);
  }
  const ws = XLSX.utils.aoa_to_sheet(rows);
  const wb = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(wb, ws, '调整后');
  return XLSX.write(wb, { type: 'buffer', bookType: 'xlsx' });
}

function makeYearWorkbook() {
  // 仓库不保存原始排班 Excel；测试用已入库的标准化 JSON 动态生成等价工作簿。
  const source = JSON.parse(fs.readFileSync(new URL('../../app/src/main/assets/schedules/2027.json', import.meta.url), 'utf8'));
  const rows = [['2027年测试排班表']];
  for (const m of source.months) {
    const header = ['日期', null];
    for (let d = 1; d <= m.daysInMonth; d++) header.push(d);
    rows.push(header);
    source.teams.forEach((team, idx) => {
      const row = [idx === 0 ? `${m.month}月` : null, team, ...m.shifts[team]];
      rows.push(row);
    });
  }
  rows.push(['备注：白 08:00–22:00；中 22:00–24:00；夜 00:00–08:00；学不设闹钟']);
  const ws = XLSX.utils.aoa_to_sheet(rows);
  const wb = XLSX.utils.book_new();
  XLSX.utils.book_append_sheet(wb, ws, '调整后');
  return XLSX.write(wb, { type: 'buffer', bookType: 'xlsx' });
}

const xlsx = makeYearWorkbook();
const sha = 'sha256:' + crypto.createHash('sha256').update(xlsx).digest('hex');

test('parses 2027 fixture with expected counts and boundary', () => {
  const res = parseWorkbook(xlsx, { fileName: '2027.xlsx', sha256: sha, mode: 'replace' });
  const { stats, snapshot, warnings } = res;
  assert.equal(stats.months, 12);
  assert.equal(stats.teams, 5);
  assert.equal(stats.days, 365);
  assert.equal(stats.cells, 1825);
  assert.deepEqual(stats.counts, { 白: 365, 中: 365, 夜: 365, 休: 362, 息: 247, 学: 60, 常: 61 });
  assert.deepEqual(validateSnapshot(snapshot), []);
  assert.equal(snapshot.coverage.complete, true);
  assert.equal(snapshot.coverage.availableMonths.length, 12);
  assert.ok(warnings.some((w) => w.includes('常')));
  // 2027-01-01 4班 夜；2027-12-31 4班 中
  const jan = snapshot.months.find((m) => m.month === 1);
  assert.equal(jan.shifts['4班'][0], '夜');
  const dec = snapshot.months.find((m) => m.month === 12);
  assert.equal(dec.shifts['4班'][30], '中');
  // 中→夜相邻对：按全年连续序列统计 364 对（年末 12-31 4班 中 例外；跨月对也计入）
  const byDate = new Map();
  for (const m of snapshot.months) {
    for (const team of snapshot.teams) {
      const arr = m.shifts[team];
      for (let d = 0; d < arr.length; d++) {
        byDate.set(`2027-${String(m.month).padStart(2, '0')}-${String(d + 1).padStart(2, '0')}|${team}`, arr[d]);
      }
    }
  }
  let pairs = 0;
  for (const [key, code] of byDate) {
    if (code !== '中') continue;
    const [date, team] = key.split('|');
    const next = new Date(date + 'T00:00:00Z');
    next.setUTCDate(next.getUTCDate() + 1);
    if (next.getUTCFullYear() !== 2027) continue;
    const nextKey = next.toISOString().slice(0, 10) + '|' + team;
    assert.equal(byDate.get(nextKey), '夜', key);
    pairs++;
  }
  assert.equal(pairs, 364);
});

test('version hash is deterministic and ignores revision/updatedAt', () => {
  const a = parseWorkbook(xlsx, { fileName: 'a.xlsx', sha256: sha, mode: 'replace' }).snapshot;
  const b = parseWorkbook(xlsx, { fileName: 'b.xlsx', sha256: sha, mode: 'replace' }).snapshot;
  assert.equal(computeVersion(a), computeVersion(b));
  assert.equal(a.version, b.version);
  const c = { ...a, revision: 99, updatedAt: '2030-01-01T00:00:00Z', source: { ...a.source, fileName: 'other' } };
  assert.equal(computeVersion(c), a.version);
});

test('rejects incomplete replace and unknown code / missing day', () => {
  const oneMonth = makeOneMonthWorkbook();
  assert.throws(() => parseWorkbook(oneMonth, { fileName: 'x.xlsx', mode: 'replace', year: 2027 }), (e) => e instanceof ValidationError && e.issues.some((i) => /12 个月/.test(i.message)));
  const partial = parseWorkbook(oneMonth, { fileName: 'x.xlsx', mode: 'merge', year: 2027 });
  assert.equal(partial.snapshot.months.length, 1);
  assert.equal(partial.snapshot.coverage.complete, false);
  const snap = parseWorkbook(xlsx, { fileName: 'x.xlsx', mode: 'replace' }).snapshot;
  const broken = structuredClone(snap);
  broken.months[1].shifts['3班'][28] = '';
  broken.months[2].shifts['2班'][30] = '?';
  const issues = validateSnapshot(broken);
  assert.ok(issues.some((i) => i.month === 2 && i.team === '3班' && i.day === 29));
  assert.ok(issues.some((i) => i.month === 3 && i.team === '2班' && i.code === '?'));
});

test('2026-12 supplement validates and covers only December', () => {
  const p = new URL('../../data/2026-12.json', import.meta.url);
  const snap = JSON.parse(fs.readFileSync(p, 'utf8'));
  assert.deepEqual(validateSnapshot(snap), []);
  assert.equal(snap.year, 2026);
  assert.deepEqual(snap.coverage.availableMonths, [12]);
  assert.equal(snap.coverage.complete, false);
  assert.equal(snap.months.length, 1);
  assert.equal(snap.months[0].shifts['4班'][30], '中');
  const counts = {};
  for (const arr of Object.values(snap.months[0].shifts)) for (const c of arr) counts[c] = (counts[c] || 0) + 1;
  assert.deepEqual(counts, { 中: 31, 夜: 31, 休: 31, 白: 31, 息: 18, 学: 5, 常: 8 });
});

test('diff reports changed cells with date/team/from/to', () => {
  const a = parseWorkbook(xlsx, { fileName: 'x.xlsx', mode: 'replace' }).snapshot;
  const b = structuredClone(a);
  const original = b.months[2].shifts['1班'][0];
  const changed = original === '中' ? '夜' : '中';
  b.months[2].shifts['1班'][0] = changed;
  const diff = diffSnapshots(a, b);
  assert.equal(diff.summary.changed, 1);
  assert.deepEqual(diff.changes[0], { date: '2027-03-01', team: '1班', from: original, to: changed });
});
