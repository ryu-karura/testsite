const $ = (s) => document.querySelector(s);

async function loadStatus() {
  const s = await (await fetch('api/status')).json();
  $('#status').textContent =
    `FCM: ${s.fcmMode === 'MOCK' ? 'MOCK（送信せず履歴のみ）' : '送信有効'} / トピック: ${s.topic} / バケット: ${s.bucket}`;
}

function renderEntry(e) {
  const li = document.createElement('li');
  const expired = new Date(e.expiresAt) < new Date();
  li.innerHTML = `
    <div><strong></strong> <span class="badge"></span></div>
    <div class="meta"></div>
    <div><a target="_blank" rel="noopener">ダウンロードリンク</a> <button type="button">コピー</button></div>`;
  li.querySelector('strong').textContent = e.file;
  li.querySelector('.badge').textContent = e.push.mode;
  li.querySelector('.meta').textContent =
    `${new Date(e.at).toLocaleString()} 配信 / ${(e.size / 1024).toFixed(1)} KB / 期限 ${new Date(e.expiresAt).toLocaleString()}${expired ? '（期限切れ）' : ''} / 「${e.title}」`;
  const a = li.querySelector('a');
  a.href = e.link;
  li.querySelector('button').onclick = () => navigator.clipboard.writeText(e.link);
  return li;
}

async function loadHistory() {
  const list = await (await fetch('api/history')).json();
  $('#history').replaceChildren(...list.map(renderEntry));
}

$('#share-form').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  const fd = new FormData(ev.target);
  fd.append('baseUrl', location.origin);
  $('#result').textContent = '送信中…';
  const res = await fetch('api/share', { method: 'POST', body: fd });
  const data = await res.json();
  $('#result').textContent = res.ok ? `配信しました（${data.push.mode}）` : `エラー: ${data.error}`;
  if (res.ok) ev.target.reset();
  loadHistory();
});

loadStatus();
loadHistory();
