// 使用已部署的管理接口导入本地数据（2026-12 与 2027）。
// 用法： ADMIN_TOKEN=... node scripts/seed.js [baseUrl]
// 或读取 ~/.alarmclock/admin_token
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '../..');
const baseUrl = (process.argv[2] || 'https://alarm.jorinedu.top').replace(/\/+$/, '');
let token = process.env.ADMIN_TOKEN || '';
if (!token) {
  try {
    token = fs.readFileSync(path.join(os.homedir(), '.alarmclock', 'admin_token'), 'utf8').trim();
  } catch {
    console.error('缺少 ADMIN_TOKEN（环境变量或 ~/.alarmclock/admin_token）');
    process.exit(1);
  }
}

const items = [
  { file: path.join(root, 'data/2026-12.json'), note: 'seed 2026-12' },
  { file: path.join(root, 'app/src/main/assets/schedules/2027.json'), note: 'seed 2027' },
];

for (const item of items) {
  const snapshot = JSON.parse(fs.readFileSync(item.file, 'utf8'));
  const res = await fetch(baseUrl + '/admin/api/schedule/import', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + token, 'Content-Type': 'application/json' },
    body: JSON.stringify({ snapshot, note: item.note }),
  });
  const text = await res.text();
  console.log(`${snapshot.year}: HTTP ${res.status} ${text}`);
  if (!res.ok) process.exitCode = 1;
}
