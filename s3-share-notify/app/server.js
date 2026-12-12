// S3 共有リンク通知: ファイルを S3(RustFS) に置き、期限付き署名 URL を FCM トピックへ配信する。
import http from 'node:http';
import crypto from 'node:crypto';
import path from 'node:path';
import express from 'express';
import multer from 'multer';
import {
  S3Client,
  HeadBucketCommand,
  CreateBucketCommand,
  PutObjectCommand,
  GetObjectCommand,
} from '@aws-sdk/client-s3';
import { getSignedUrl } from '@aws-sdk/s3-request-presigner';
import admin from 'firebase-admin';
import { createAuth } from './auth.js';

const env = process.env;
const PORT = Number(env.PORT || 8080);
const S3_ENDPOINT = new URL(env.S3_ENDPOINT || 'http://rustfs:9000');
const BUCKET = env.S3_BUCKET || 'share';
const TOPIC = env.FCM_TOPIC || 'share';
const MAX_EXPIRES_MIN = 7 * 24 * 60; // SigV4 署名 URL の上限は 7 日
const auth = createAuth(); // ADMIN_PASS あり: Basic / なし: OTP + パスキー

const s3 = new S3Client({
  endpoint: S3_ENDPOINT.origin,
  region: env.S3_REGION || 'us-east-1',
  forcePathStyle: true,
  credentials: { accessKeyId: env.S3_ACCESS_KEY, secretAccessKey: env.S3_SECRET_KEY },
});

// --- FCM（サービスアカウント未設定なら MOCK） ---
let messaging = null;
if (env.FCM_SERVICE_ACCOUNT_JSON) {
  admin.initializeApp({ credential: admin.credential.cert(JSON.parse(env.FCM_SERVICE_ACCOUNT_JSON)) });
  messaging = admin.messaging();
}
const webConfig = env.FIREBASE_WEB_CONFIG ? JSON.parse(env.FIREBASE_WEB_CONFIG) : null;
const subscribeEnabled = Boolean(messaging && webConfig && env.FCM_VAPID_KEY);

const history = []; // 配信履歴（メモリのみ。再起動で消える）

async function ensureBucket() {
  for (let i = 0; i < 30; i++) {
    try {
      await s3.send(new HeadBucketCommand({ Bucket: BUCKET }));
      return;
    } catch (e) {
      if (e.$metadata?.httpStatusCode === 404 || e.name === 'NotFound') {
        await s3.send(new CreateBucketCommand({ Bucket: BUCKET }));
        console.log(`bucket created: ${BUCKET}`);
        return;
      }
      console.log(`waiting for S3... (${e.name})`);
      await new Promise((r) => setTimeout(r, 2000));
    }
  }
  throw new Error('S3 not reachable');
}

async function sendPush({ title, body, link }) {
  if (!messaging) return { mode: 'MOCK', id: null };
  const message = {
    topic: TOPIC,
    notification: { title, body },
    data: link ? { url: link } : {},
    // fcmOptions.link は HTTPS 必須（http://localhost のときは付けない）
    webpush: link?.startsWith('https://') ? { fcmOptions: { link } } : undefined,
  };
  return { mode: 'FCM', id: await messaging.send(message) };
}

const app = express();
app.disable('x-powered-by');
const upload = multer({ storage: multer.memoryStorage(), limits: { fileSize: 100 * 1024 * 1024 } });

// ===== 公開ルート（認証なし）: 受信ページ・SW・購読 API・/s3 ダウンロード中継 =====
app.use(express.static(path.join(import.meta.dirname, 'public'), { index: false }));
app.use('/vendor', express.static(path.join(import.meta.dirname, 'node_modules/@simplewebauthn/browser/dist/bundle')));
registerPublicRoutes();
app.use(auth.publicRouter);

// ===== 管理ルート（要認証） =====
app.use(auth.requireAdmin);
app.use(auth.adminRouter);
app.use(express.static(path.join(import.meta.dirname, 'admin')));

app.get('/api/status', (_req, res) => {
  res.json({ fcmMode: messaging ? 'FCM' : 'MOCK', topic: TOPIC, bucket: BUCKET, subscribeEnabled, authMode: auth.mode });
});

app.get('/api/history', (_req, res) => res.json(history));

// ファイルは任意。ファイルなし → タイトル/本文だけの通知、ファイルあり → 期限付き署名 URL を付けて通知
app.post('/api/share', upload.single('file'), async (req, res) => {
  try {
    const file = req.file;
    const inputTitle = req.body.title?.trim() || '';
    const inputBody = req.body.body?.trim() || '';
    if (!file && !inputTitle && !inputBody) {
      return res.status(400).json({ error: 'ファイルを添付しない場合は、通知タイトルか本文を入力してください' });
    }

    let fileInfo = null;
    let link = null;
    let expiresAt = null;
    if (file) {
      const baseUrl = new URL(req.body.baseUrl).origin; // ブラウザから見たこのサイトの origin
      const expiresMin = Math.min(Math.max(Number(req.body.expiresMin) || 60, 1), MAX_EXPIRES_MIN);
      const originalName = Buffer.from(file.originalname, 'latin1').toString('utf8');
      const key = `${Date.now()}-${crypto.randomBytes(4).toString('hex')}${path.extname(originalName).slice(0, 16)}`;

      await s3.send(new PutObjectCommand({
        Bucket: BUCKET, Key: key, Body: file.buffer,
        ContentType: file.mimetype || 'application/octet-stream',
      }));

      const signed = new URL(await getSignedUrl(s3, new GetObjectCommand({
        Bucket: BUCKET, Key: key,
        ResponseContentDisposition: `attachment; filename*=UTF-8''${encodeURIComponent(originalName)}`,
      }), { expiresIn: expiresMin * 60 }));
      // 署名は内部ホスト(rustfs:9000)で作成し、ブラウザには /s3 中継経由の URL を渡す
      link = `${baseUrl}/s3${signed.pathname}${signed.search}`;
      expiresAt = new Date(Date.now() + expiresMin * 60_000).toISOString();
      fileInfo = { name: originalName, size: file.size, key, expiresMin };
    }

    const title = inputTitle || (fileInfo ? 'ファイルが共有されました' : 'お知らせ');
    const body = inputBody || (fileInfo ? `${fileInfo.name}（${fileInfo.expiresMin} 分有効）` : '');
    const push = await sendPush({ title, body, link });

    const entry = {
      at: new Date().toISOString(),
      file: fileInfo?.name ?? null, size: fileInfo?.size ?? null, key: fileInfo?.key ?? null,
      expiresAt, title, body, link, push,
    };
    history.unshift(entry);
    res.json(entry);
  } catch (e) {
    console.error(e);
    res.status(500).json({ error: String(e.message || e) });
  }
});

function registerPublicRoutes() {
// --- 受信ページ用（Firebase 設定がある場合のみ） ---
app.post('/api/subscribe', express.json(), async (req, res) => {
  if (!subscribeEnabled) return res.status(404).json({ error: 'subscribe disabled' });
  const token = req.body?.token;
  if (typeof token !== 'string' || !token) return res.status(400).json({ error: 'token is required' });
  try {
    const r = await messaging.subscribeToTopic([token], TOPIC);
    res.json({ success: r.successCount === 1, errors: r.errors.map((x) => x.error.message) });
  } catch (e) {
    res.status(500).json({ error: String(e.message || e) });
  }
});

app.get('/config.js', (_req, res) => {
  res.type('application/javascript').send(
    `window.APP_CONFIG = ${JSON.stringify({ subscribeEnabled, firebase: subscribeEnabled ? webConfig : null, vapidKey: subscribeEnabled ? env.FCM_VAPID_KEY : null })};`,
  );
});

app.get('/firebase-messaging-sw.js', (_req, res) => {
  if (!subscribeEnabled) return res.status(404).end();
  res.type('application/javascript').send(`
importScripts('https://www.gstatic.com/firebasejs/11.0.2/firebase-app-compat.js');
importScripts('https://www.gstatic.com/firebasejs/11.0.2/firebase-messaging-compat.js');
firebase.initializeApp(${JSON.stringify(webConfig)});
firebase.messaging();
self.addEventListener('notificationclick', (event) => {
  const url = event.notification?.data?.FCM_MSG?.data?.url;
  if (url) { event.notification.close(); event.waitUntil(clients.openWindow(url)); }
});
`);
});

// --- /s3/* → RustFS 中継（GET/HEAD のみ。署名と有効期限の検証は S3 側が行う） ---
app.use('/s3', (req, res) => {
  if (req.method !== 'GET' && req.method !== 'HEAD') return res.status(405).end();
  const headers = { host: S3_ENDPOINT.host }; // 署名対象ヘッダは host のみ
  if (req.headers.range) headers.range = req.headers.range;
  const upstream = http.request({
    hostname: S3_ENDPOINT.hostname, port: S3_ENDPOINT.port || 80,
    method: req.method, path: req.url, headers,
  }, (up) => {
    res.writeHead(up.statusCode, up.headers);
    up.pipe(res);
  });
  upstream.on('error', (e) => { console.error(e); if (!res.headersSent) res.status(502).end(); });
  upstream.end();
});
}

await ensureBucket();
await auth.onStart();
app.listen(PORT, () => {
  console.log(`listening on :${PORT} (FCM: ${messaging ? 'FCM' : 'MOCK'}, topic: ${TOPIC}, subscribe: ${subscribeEnabled})`);
});
