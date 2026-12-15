import * as XLSX from 'xlsx';
import crypto from 'node:crypto';

export const KNOWN_CODES = new Set(['白', '中', '夜', '休', '息', '学', '常']);
export const TEAMS = ['1班', '2班', '3班', '4班', '5班'];
export const DEFAULT_TEMPLATES = {
  DAY: {
    codes: ['白'],
    start: '08:00',
    end: '22:00',
    endDayOffset: 0,
    defaultLeadMinutes: 75,
    defaultEnabled: true,
  },
  NIGHT: {
    codes: ['中', '夜'],
    start: '22:00',
    end: '08:00',
    endDayOffset: 1,
    defaultLeadMinutes: 75,
    defaultEnabled: true,
  },
  REGULAR: {
    codes: ['常'],
    start: '08:00',
    end: '17:00',
    endDayOffset: 0,
    defaultLeadMinutes: 75,
    defaultEnabled: true,
    note: '常白班 08:00–17:00，默认开启',
  },
  REST: {
    codes: ['休', '息', '学'],
    defaultEnabled: false,
  },
};

export class ValidationError extends Error {
  constructor(issues, message = '排班表校验失败') {
    super(message);
    this.name = 'ValidationError';
    this.issues = issues;
  }
}

export function daysInMonth(year, month) {
  return new Date(Date.UTC(year, month, 0)).getUTCDate();
}

export function canonicalJson(value) {
  if (value === null || typeof value !== 'object') return JSON.stringify(value);
  if (Array.isArray(value)) return '[' + value.map(canonicalJson).join(',') + ']';
  const keys = Object.keys(value).sort();
  return '{' + keys.map((k) => JSON.stringify(k) + ':' + canonicalJson(value[k])).join(',') + '}';
}

export function sha256Hex(input) {
  return crypto.createHash('sha256').update(input).digest('hex');
}

export function computeVersion(snapshot) {
  const subset = {
    schemaVersion: snapshot.schemaVersion,
    year: snapshot.year,
    teams: snapshot.teams,
    coverage: snapshot.coverage,
    shiftTemplates: snapshot.shiftTemplates,
    months: snapshot.months,
  };
  return 'sha256:' + sha256Hex(canonicalJson(subset));
}

function cellText(v) {
  if (v === null || v === undefined) return '';
  return String(v).replace(/\u00a0/g, ' ').trim();
}

export function parseWorkbook(buffer, options = {}) {
  let workbook;
  try {
    workbook = XLSX.read(buffer, { type: 'buffer', cellDates: false });
  } catch (e) {
    throw new ValidationError([{ message: `无法解析 xlsx：${e.message}` }]);
  }
  const sheetName = workbook.SheetNames.includes('调整后') ? '调整后' : workbook.SheetNames[0];
  if (!sheetName) throw new ValidationError([{ message: '工作簿没有工作表' }]);
  const sheet = workbook.Sheets[sheetName];
  const rows = XLSX.utils.sheet_to_json(sheet, { header: 1, raw: true, defval: null, blankrows: true });

  const issues = [];
  const warnings = [];
  let title = '';
  let year = options.year ?? null;
  for (let r = 0; r < Math.min(rows.length, 6); r++) {
    const text = cellText(rows[r]?.[0]);
    if (text && !title) title = text;
    if (!year) {
      const m = text.match(/(\d{4})\s*年/);
      if (m) year = Number(m[1]);
    }
  }
  if (options.year && title) {
    const m = title.match(/(\d{4})\s*年/);
    if (m && Number(m[1]) !== Number(options.year)) {
      issues.push({ message: `标题年份 ${m[1]} 与请求年份 ${options.year} 不一致` });
    }
  }
  if (!year || year < 2020 || year > 2100) {
    throw new ValidationError(issues.concat([{ message: `无法识别年份：${title || '(空标题)'}` }]));
  }

  const monthBlocks = [];
  let note = '';
  for (let r = 0; r < rows.length; r++) {
    const row = rows[r] || [];
    const a = cellText(row[0]);
    if (a === '日期') {
      // header row; day columns where header cell is 1..31
      const dayCols = {};
      for (let c = 1; c < row.length; c++) {
        const val = row[c];
        const n = typeof val === 'number' ? val : Number(cellText(val));
        if (Number.isInteger(n) && n >= 1 && n <= 31) {
          if (dayCols[n] !== undefined) issues.push({ message: `日期表头第 ${n} 日重复` });
          dayCols[n] = c;
        }
      }
      // find month/team rows until next 日期/备注
      let monthLabel = '';
      const teamRows = {};
      let rr = r + 1;
      while (rr < rows.length) {
        const label = cellText(rows[rr]?.[0]);
        const team = cellText(rows[rr]?.[1]);
        if (label === '日期' || label.startsWith('备注')) break;
        if (!monthLabel && /^\d{1,2}\s*月$/.test(label)) monthLabel = label;
        if (/^\d+班$/.test(team)) {
          if (teamRows[team] !== undefined) issues.push({ month: monthLabel, team, message: '同一月份出现重复班组' });
          teamRows[team] = rr;
        }
        rr++;
      }
      const monthNum = Number((monthLabel.match(/^(\d{1,2})/) || [])[1]);
      if (!monthNum || monthNum < 1 || monthNum > 12) {
        issues.push({ row: r + 1, message: `无法识别月份标签：${monthLabel || '(空)'}` });
      } else {
        monthBlocks.push({ headerRow: r, month: monthNum, teamRows, dayCols });
      }
      r = rr - 1;
    } else if (a.startsWith('备注')) {
      note = a + (rows[r]?.[1] ? cellText(rows[r][1]) : '');
      break;
    } else if (!title && a) {
      title = a;
    }
  }

  if (monthBlocks.length === 0) issues.push({ message: '未找到「日期」表头，无法解析排班表' });

  const seenMonths = new Set();
  const months = [];
  for (const block of monthBlocks) {
    const { month, teamRows, dayCols } = block;
    if (seenMonths.has(month)) {
      issues.push({ month, message: '月份重复出现' });
      continue;
    }
    seenMonths.add(month);
    const dim = daysInMonth(year, month);
    const shifts = {};
    for (const team of TEAMS) {
      const rowIdx = teamRows[team];
      if (rowIdx === undefined) {
        issues.push({ month, team, message: '缺少班组行' });
        continue;
      }
      const row = rows[rowIdx] || [];
      const arr = [];
      for (let d = 1; d <= dim; d++) {
        const col = dayCols[d];
        if (col === undefined) {
          issues.push({ month, team, day: d, message: '缺少日期列' });
          arr.push('');
          continue;
        }
        const code = cellText(row[col]);
        if (!code) {
          issues.push({ month, team, day: d, message: '缺少班次代码' });
        } else if (!KNOWN_CODES.has(code)) {
          issues.push({ month, team, day: d, code, message: '未知代码' });
        }
        arr.push(code);
      }
      shifts[team] = arr;
    }
    months.push({ month, daysInMonth: dim, shifts });
  }
  months.sort((a, b) => a.month - b.month);

  if (issues.length > 0) throw new ValidationError(issues);

  const availableMonths = months.map((m) => m.month);
  const missingMonths = [];
  for (let m = 1; m <= 12; m++) if (!availableMonths.includes(m)) missingMonths.push(m);
  if (options.mode === 'replace' && months.length !== 12) {
    throw new ValidationError([{ message: `replace 模式需要 12 个月，实际 ${months.length} 个月` }]);
  }
  if (options.mode === 'merge' && months.length === 0) {
    throw new ValidationError([{ message: 'merge 模式至少需要 1 个月' }]);
  }

  // warnings and statistics
  const counts = {};
  for (const m of months) {
    for (const team of TEAMS) {
      for (const code of m.shifts[team] || []) counts[code] = (counts[code] || 0) + 1;
    }
  }
  const noteText = note.trim();
  if (noteText && !/常/.test(noteText)) warnings.push('常未在备注中定义，使用默认 08:00–17:00 且默认开启');
  if (noteText && !/学/.test(noteText)) warnings.push('学未在备注中定义，按业务确认不设闹钟');

  for (let i = 0; i < months.length; i++) {
    const m = months[i];
    for (const team of TEAMS) {
      const arr = m.shifts[team];
      if (!arr) continue;
      for (let d = 1; d <= m.daysInMonth; d++) {
        const code = arr[d - 1];
        const nextMonth = months[i + 1];
        const nextCode = d < m.daysInMonth
          ? arr[d]
          : (nextMonth && nextMonth.month === m.month + 1 ? nextMonth.shifts[team]?.[0] : null);
        if (code === '中' && nextCode !== null && nextCode !== '夜') {
          warnings.push(`${year}-${String(m.month).padStart(2, '0')}-${d} ${team} 中 的次日不是 夜（${nextCode}），标记 DATA_INVALID`);
        }
        if (code === '夜') {
          const prevCode = d > 1
            ? arr[d - 2]
            : (i > 0 && months[i - 1].month === m.month - 1 ? months[i - 1].shifts[team]?.[months[i - 1].daysInMonth - 1] : null);
          if (prevCode !== null && prevCode !== '中') {
            warnings.push(`${year}-${String(m.month).padStart(2, '0')}-${d} ${team} 夜 的前一日不是 中（${prevCode}），标记 DATA_INVALID`);
          }
        }
      }
    }
  }
  if (months.length < 12) warnings.push(`月份不足 12 个（当前 ${months.length} 个）`);

  const snapshot = {
    schemaVersion: 1,
    year,
    revision: 1,
    version: '',
    updatedAt: new Date().toISOString(),
    source: {
      fileName: options.fileName || '',
      sha256: options.sha256 || '',
      sheet: sheetName,
      note: noteText,
    },
    teams: [...TEAMS],
    coverage: {
      availableMonths,
      missingMonths,
      complete: months.length === 12,
    },
    shiftTemplates: DEFAULT_TEMPLATES,
    months,
  };
  snapshot.version = computeVersion(snapshot);
  return {
    snapshot,
    warnings,
    counts,
    stats: {
      months: months.length,
      teams: TEAMS.length,
      days: months.reduce((s, m) => s + m.daysInMonth, 0),
      cells: months.reduce((s, m) => s + m.daysInMonth * TEAMS.length, 0),
      counts,
    },
  };
}

export function validateSnapshot(snapshot) {
  const issues = [];
  if (!snapshot || typeof snapshot !== 'object') return [{ message: '快照不是对象' }];
  if (snapshot.schemaVersion !== 1) issues.push({ message: `不支持的 schemaVersion=${snapshot.schemaVersion}` });
  if (!Number.isInteger(snapshot.year) || snapshot.year < 2020 || snapshot.year > 2100) issues.push({ message: 'year 非法' });
  if (!Array.isArray(snapshot.teams) || snapshot.teams.length === 0) issues.push({ message: 'teams 为空' });
  if (!Array.isArray(snapshot.months) || snapshot.months.length === 0) issues.push({ message: 'months 为空' });
  const teams = new Set(snapshot.teams || []);
  if (teams.has(undefined) || (snapshot.teams || []).length !== teams.size) issues.push({ message: 'teams 有重复' });
  const seen = new Set();
  for (const m of snapshot.months || []) {
    if (!Number.isInteger(m.month) || m.month < 1 || m.month > 12) issues.push({ message: `非法月份 ${m.month}` });
    if (seen.has(m.month)) issues.push({ message: `月份重复 ${m.month}` });
    seen.add(m.month);
    if (m.daysInMonth !== daysInMonth(snapshot.year, m.month)) issues.push({ month: m.month, message: 'daysInMonth 不符' });
    for (const team of snapshot.teams || []) {
      const arr = m.shifts?.[team];
      if (!Array.isArray(arr)) { issues.push({ month: m.month, team, message: '缺少班组数据' }); continue; }
      if (arr.length !== m.daysInMonth) issues.push({ month: m.month, team, message: '天数长度不符' });
      arr.forEach((code, i) => {
        if (!KNOWN_CODES.has(code)) issues.push({ month: m.month, team, day: i + 1, code, message: '未知代码' });
      });
    }
  }
  const months = (snapshot.months || []).map((m) => m.month).sort((a, b) => a - b);
  if (JSON.stringify(months) !== JSON.stringify((snapshot.coverage?.availableMonths || []).slice().sort((a, b) => a - b))) {
    issues.push({ message: 'coverage.availableMonths 与 months 不一致' });
  }
  if (snapshot.coverage && snapshot.coverage.complete !== (months.length === 12)) {
    issues.push({ message: 'coverage.complete 与月份数不一致' });
  }
  return issues;
}

export function diffSnapshots(previous, next) {
  const summary = { added: 0, removed: 0, changed: 0, unchanged: 0 };
  const changes = [];
  const index = (snap) => {
    const map = new Map();
    if (!snap) return map;
    for (const m of snap.months || []) {
      for (const [team, arr] of Object.entries(m.shifts || {})) {
        arr.forEach((code, i) => {
          map.set(`${snap.year}-${String(m.month).padStart(2, '0')}-${String(i + 1).padStart(2, '0')}|${team}`, code);
        });
      }
    }
    return map;
  };
  const oldMap = index(previous);
  const newMap = index(next);
  const keys = new Set([...oldMap.keys(), ...newMap.keys()]);
  const sorted = [...keys].sort();
  for (const key of sorted) {
    const a = oldMap.get(key);
    const b = newMap.get(key);
    const [date, team] = key.split('|');
    if (a === undefined && b !== undefined) {
      summary.added++;
      if (changes.length < 200) changes.push({ date, team, from: null, to: b });
    } else if (a !== undefined && b === undefined) {
      summary.removed++;
      if (changes.length < 200) changes.push({ date, team, from: a, to: null });
    } else if (a !== b) {
      summary.changed++;
      if (changes.length < 200) changes.push({ date, team, from: a, to: b });
    } else {
      summary.unchanged++;
    }
  }
  return { summary, changes };
}
