// 偽の Google（認証と FCM）。テストから /ctl で失敗を起こし、/state で中身を見る
import http from 'node:http';
const topics = {}; // トピック → 宛先の配列
const gone = new Set(); // 無効になった宛先
const sent = [];
let fail = null; // { path: 正規表現, status, code }
let calls = 0;

http.createServer(async (req, res) => {
  let raw = '';
  for await (const c of req) raw += c;
  const url = new URL(req.url, 'http://x');
  const reply = (status, body) => { res.writeHead(status, { 'Content-Type': 'application/json' }); res.end(JSON.stringify(body)); };
  const error = (status, code) => reply(status, {
    error: { code: status, status: code, message: code,
      details: [{ '@type': 'type.googleapis.com/google.firebase.fcm.v1.FcmError', errorCode: code }] },
  });
  const path = decodeURIComponent(url.pathname);
  // "owner" は Firestore エミュレータで、サービスアカウント鍵と同じくルールの対象外になる
  if (path === '/token') return reply(200, { access_token: 'owner', expires_in: 3600, token_type: 'Bearer' });
  if (path === '/state') return reply(200, { topics, sent, calls });
  if (path === '/ctl') {
    const c = JSON.parse(raw);
    if ('fail' in c) fail = c.fail;
    if (c.gone) { gone.add(c.gone); for (const t in topics) topics[t] = topics[t].filter((x) => x !== c.gone); }
    return reply(200, {});
  }
  if (req.headers.authorization !== 'Bearer owner') return error(401, 'UNAUTHENTICATED');
  calls += 1;
  if (fail && new RegExp(fail.path).test(path)) return error(fail.status, fail.code);
  const bad = (token) => (gone.has(token) ? [404, 'UNREGISTERED'] : token.startsWith('other-') ? [403, 'SENDER_ID_MISMATCH']
    : !token.startsWith('tok-') ? [400, 'INVALID_ARGUMENT'] : null);

  let m = path.match(/^\/v1\/projects\/demo-test\/registrations\/([^/]+)\/topicSubscriptions(?:\/(.+))?$/);
  if (m) {
    const [, token, name] = m;
    if (bad(token)) return error(...bad(token));
    const topic = name || url.searchParams.get('topicName');
    const list = (topics[topic] ||= []);
    if (req.method === 'DELETE') {
      if (!list.includes(token)) return error(404, 'NOT_FOUND');
      topics[topic] = list.filter((t) => t !== token);
      return reply(200, {});
    }
    if (list.includes(token)) return error(409, 'ALREADY_EXISTS');
    list.push(token);
    return reply(200, {});
  }
  if (path === '/v1/projects/demo-test/messages:send') {
    const b = JSON.parse(raw);
    if (b.message.token && bad(b.message.token)) return error(...bad(b.message.token));
    if (!b.validate_only) sent.push({ ...b.message, to: [...(topics[b.message.topic] || [])] });
    return reply(200, { name: `projects/demo-test/messages/${sent.length}` });
  }
  return error(404, 'NOT_FOUND');
}).listen(9000);
