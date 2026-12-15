export const ADMIN_HTML = `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>AlarmClock 排班管理</title>
<style>
  body { font-family: system-ui, -apple-system, "PingFang SC", "Microsoft YaHei", sans-serif; margin: 0; background: #f5f8f6; color: #16302a; }
  header { background: #0f5c4e; color: #fff; padding: 16px 24px; }
  main { max-width: 980px; margin: 20px auto; padding: 0 16px 40px; }
  section { background: #fff; border-radius: 12px; padding: 16px; margin-bottom: 16px; box-shadow: 0 1px 4px rgba(0,0,0,.06); }
  h2 { margin: 0 0 12px; font-size: 18px; }
  label { display: block; margin: 8px 0 4px; font-size: 13px; color: #4a5a55; }
  input, select, button, textarea { font: inherit; }
  input[type=text], input[type=password], input[type=file], select, textarea { width: 100%; box-sizing: border-box; padding: 8px 10px; border: 1px solid #c7d3cf; border-radius: 8px; background: #fff; }
  button { background: #0f5c4e; color: #fff; border: 0; border-radius: 8px; padding: 9px 14px; cursor: pointer; margin-right: 8px; }
  button.secondary { background: #e6eeeb; color: #16302a; }
  button:disabled { opacity: .5; cursor: not-allowed; }
  pre { background: #101412; color: #d7efe7; padding: 12px; border-radius: 8px; overflow: auto; max-height: 360px; font-size: 12px; }
  .row { display: flex; gap: 12px; flex-wrap: wrap; align-items: end; }
  .row > div { flex: 1 1 180px; }
  .muted { color: #64756f; font-size: 12px; }
  .status { margin-top: 8px; font-size: 13px; white-space: pre-wrap; }
  .ok { color: #0f6b3d; } .err { color: #b42318; }
  .danger { color: #b42318; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; }
  td, th { border-bottom: 1px solid #e4ebe8; padding: 6px; text-align: left; }
</style>
</head>
<body>
<header><strong>排班闹钟 · 管理后台</strong><span style="opacity:.75;margin-left:12px">AlarmClock Schedule Admin</span></header>
<main>
  <section>
    <h2>管理员令牌</h2>
    <label for="token">ADMIN_TOKEN（仅保存在当前页面内存）</label>
    <input id="token" type="password" placeholder="Bearer token">
    <div class="muted">生产环境请使用 Cloudflare Access 或强随机 token；第一版只允许单管理员发布。</div>
  </section>
  <section>
    <h2>上传 Excel 预览</h2>
    <div class="row">
      <div><label>文件（.xlsx，≤5 MB）</label><input id="file" type="file" accept=".xlsx"></div>
      <div><label>年份</label><input id="year" type="text" value="2027"></div>
      <div><label>模式</label><select id="mode"><option value="replace">replace（完整 12 个月）</option><option value="merge">merge（按 baseRevision 合并）</option></select></div>
      <div><label>baseRevision（merge 可留空）</label><input id="baseRevision" type="text" placeholder="留空=当前 latest"></div>
    </div>
    <p><button id="previewBtn" onclick="preview()">解析并预览</button></p>
    <div id="previewStatus" class="status"></div>
    <pre id="previewOut" style="display:none"></pre>
    <p id="publishRow" style="display:none">
      <label>发布备注</label><input id="note" type="text" placeholder="例如：12月微调">
      <button id="publishBtn" onclick="publish()">确认发布</button>
    </p>
    <div id="publishStatus" class="status"></div>
  </section>
  <section>
    <h2>版本与回滚</h2>
    <div class="row">
      <div><label>年份</label><input id="verYear" type="text" value="2027"></div>
      <div><label>&nbsp;</label><button class="secondary" onclick="loadVersions()">刷新版本列表</button></div>
    </div>
    <div id="versions" class="status"></div>
  </section>
</main>
<script>
let staged = null;
function token() { return document.getElementById('token').value.trim(); }
function headers(json) { return Object.assign({ 'Authorization': 'Bearer ' + token() }, json ? {'Content-Type':'application/json'} : {}); }
async function preview() {
  const fileInput = document.getElementById('file');
  const st = document.getElementById('previewStatus');
  const out = document.getElementById('previewOut');
  if (!fileInput.files.length) { st.textContent = '请选择 .xlsx 文件'; st.className='status err'; return; }
  const fd = new FormData();
  fd.append('file', fileInput.files[0]);
  const y = document.getElementById('year').value.trim();
  if (y) fd.append('year', y);
  fd.append('mode', document.getElementById('mode').value);
  const br = document.getElementById('baseRevision').value.trim();
  if (br) fd.append('baseRevision', br);
  st.textContent = '解析中…'; st.className='status'; out.style.display='none';
  try {
    const res = await fetch('/admin/api/schedule/preview', { method:'POST', headers: headers(false), body: fd });
    const data = await res.json();
    if (!res.ok) throw new Error(JSON.stringify(data));
    staged = data; out.textContent = JSON.stringify(data, null, 2); out.style.display='block';
    document.getElementById('publishRow').style.display='block';
    document.getElementById('baseRevision').value = data.baseRevision ?? '';
    st.textContent = '预览成功，stagedId=' + data.stagedId + '，warnings=' + (data.warnings||[]).length + '，变更=' + JSON.stringify(data.diff?.summary || {});
    st.className='status ok';
  } catch (e) { st.textContent = '预览失败：' + e.message; st.className='status err'; staged = null; document.getElementById('publishRow').style.display='none'; }
}
async function publish() {
  if (!staged) return;
  const btn = document.getElementById('publishBtn'); btn.disabled = true;
  const st = document.getElementById('publishStatus'); st.textContent = '发布中…';
  try {
    const res = await fetch('/admin/api/schedule/publish', { method:'POST', headers: headers(true), body: JSON.stringify({ stagedId: staged.stagedId, baseRevision: staged.baseRevision ?? 0, note: document.getElementById('note').value.trim() }) });
    const data = await res.json();
    if (!res.ok) throw new Error(JSON.stringify(data));
    st.textContent = '发布成功：' + JSON.stringify(data); st.className='status ok';
    staged = null; document.getElementById('publishRow').style.display='none';
    loadVersions();
  } catch (e) { st.textContent = '发布失败：' + e.message; st.className='status err'; }
  finally { btn.disabled = false; }
}
async function loadVersions() {
  const y = document.getElementById('verYear').value.trim();
  const el = document.getElementById('versions'); el.textContent = '加载中…';
  try {
    const res = await fetch('/api/v1/schedule/versions?year=' + encodeURIComponent(y));
    const data = await res.json();
    if (!res.ok) throw new Error(JSON.stringify(data));
    el.innerHTML = '';
    if (!data.versions || !data.versions.length) { el.textContent = '暂无版本'; return; }
    const table = document.createElement('table');
    table.innerHTML = '<tr><th>revision</th><th>version</th><th>updatedAt</th><th>note</th><th></th></tr>';
    data.versions.forEach(v => {
      const tr = document.createElement('tr');
      tr.innerHTML = '<td>' + v.revision + '</td><td style="font-size:11px">' + v.version + '</td><td>' + v.updatedAt + '</td><td>' + (v.note || '') + '</td>';
      const td = document.createElement('td');
      const b = document.createElement('button'); b.className='secondary'; b.textContent='回滚到此版本';
      b.onclick = () => rollback(v.revision);
      td.appendChild(b); tr.appendChild(td); table.appendChild(tr);
    });
    el.appendChild(table);
  } catch (e) { el.textContent = '加载失败：' + e.message; el.className='status err'; }
}
async function rollback(revision) {
  const y = document.getElementById('verYear').value.trim();
  if (!confirm('确认回滚到 revision ' + revision + '？将生成一个新的 revision。')) return;
  try {
    const res = await fetch('/admin/api/schedule/rollback', { method:'POST', headers: headers(true), body: JSON.stringify({ year: Number(y), revision, note: '回滚到 r' + revision }) });
    const data = await res.json();
    if (!res.ok) throw new Error(JSON.stringify(data));
    alert('回滚成功：' + JSON.stringify(data)); loadVersions();
  } catch (e) { alert('回滚失败：' + e.message); }
}
</script>
</body>
</html>`;
