// 管理画面の認証。
//  - ADMIN_PASS あり: Basic 認証（従来どおり）
//  - ADMIN_PASS なし: メールのワンタイムパスワード（15 分・1 回限り）→ パスキー登録 → パスキーでは永続ログイン
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import express from 'express';
import nodemailer from 'nodemailer';
import {
  generateRegistrationOptions,
  verifyRegistrationResponse,
  generateAuthenticationOptions,
  verifyAuthenticationResponse,
} from '@simplewebauthn/server';

const env = process.env;
const MIN = 60_000;
const OTP_TTL = 15 * MIN; // OTP の有効期限
const OTP_SESSION_TTL = 15 * MIN; // OTP でログインしたセッションの有効期限
const PASSKEY_SESSION_TTL = 400 * 24 * 60 * MIN; // パスキーは永続扱い（ブラウザの Cookie 上限 400 日）
const OTP_MAX_ATTEMPTS = 5;
const OTP_RESEND_INTERVAL = 60_000;

export function createAuth() {
  const ADMIN_USER = env.ADMIN_USER || 'admin';
  const ADMIN_PASS = env.ADMIN_PASS || '';
  if (ADMIN_PASS) return createBasicAuth(ADMIN_USER, ADMIN_PASS);
  return createOtpPasskeyAuth();
}

// ---------- Basic 認証 ----------
function createBasicAuth(user, pass) {
  const sha = (s) => crypto.createHash('sha256').update(s).digest();
  const expected = sha(`${user}:${pass}`);
  const requireAdmin = (req, res, next) => {
    const [scheme, value] = (req.headers.authorization || '').split(' ');
    const given = scheme === 'Basic' && value ? Buffer.from(value, 'base64').toString('utf8') : '';
    if (crypto.timingSafeEqual(sha(given), expected)) return next();
    res.set('WWW-Authenticate', 'Basic realm="s3-share-notify admin", charset="UTF-8"');
    res.status(401).send('Unauthorized');
  };
  return { mode: 'basic', publicRouter: express.Router(), requireAdmin, adminRouter: express.Router(), onStart: async () => {} };
}

// ---------- OTP + パスキー ----------
function createOtpPasskeyAuth() {
  const origin = new URL(env.APP_ORIGIN || 'http://localhost:8090').origin;
  const rpID = new URL(origin).hostname;
  const secureCookie = origin.startsWith('https://');
  const stateFile = path.join(env.DATA_DIR || '/data', 'auth-state.json');
  const ownerName = env.GITHUB_USER || 'admin';
  const recipient = env.ADMIN_EMAIL || env.OWNER_EMAIL || '';

  // 永続状態（セッション署名鍵・パスキー）。volume に保存しコンテナ再作成でも残す
  let state;
  try {
    state = JSON.parse(fs.readFileSync(stateFile, 'utf8'));
  } catch {
    state = {
      sessionSecret: crypto.randomBytes(32).toString('base64url'),
      userId: crypto.randomBytes(16).toString('base64url'),
      passkeys: [],
    };
  }
  const save = () => {
    fs.mkdirSync(path.dirname(stateFile), { recursive: true });
    fs.writeFileSync(stateFile, JSON.stringify(state, null, 2), { mode: 0o600 });
  };
  save();

  // --- セッション（HMAC 署名付き Cookie。サーバー側に保存しない） ---
  const sign = (data) => crypto.createHmac('sha256', state.sessionSecret).update(data).digest('base64url');
  function issueSession(res, payload, ttl) {
    const body = Buffer.from(JSON.stringify({ ...payload, exp: Date.now() + ttl })).toString('base64url');
    res.cookie('sid', `${body}.${sign(body)}`, {
      httpOnly: true, secure: secureCookie, sameSite: 'strict', path: '/', maxAge: ttl,
    });
  }
  function readSession(req) {
    const raw = parseCookies(req.headers.cookie).sid;
    if (!raw) return null;
    const [body, mac] = raw.split('.');
    if (!body || !mac) return null;
    const expected = Buffer.from(sign(body));
    const given = Buffer.from(mac);
    if (given.length !== expected.length || !crypto.timingSafeEqual(given, expected)) return null;
    const s = JSON.parse(Buffer.from(body, 'base64url').toString('utf8'));
    if (s.exp < Date.now()) return null;
    // パスキーを削除したらそのパスキーのセッションも無効
    if (s.kind === 'passkey' && !state.passkeys.some((p) => p.id === s.cred)) return null;
    return s;
  }

  // --- OTP（メモリ保持。再起動で失効） ---
  let otp = null; // { hash, exp, attempts }
  let lastSentAt = 0;
  const hashOtp = (code) => crypto.createHash('sha256').update(`${state.sessionSecret}:${code}`).digest('hex');

  const transporter = createTransporter(env.SMTP_URL);

  async function issueAndSendOtp(reason) {
    const code = String(crypto.randomInt(0, 1_000_000)).padStart(6, '0');
    otp = { hash: hashOtp(code), exp: Date.now() + OTP_TTL, attempts: 0 };
    lastSentAt = Date.now();
    const loginUrl = `${origin}/login.html`;
    if (!transporter || !recipient) {
      console.warn(`[auth] メール未設定（SMTP_URL / 宛先）のため OTP をログにのみ出力: ${code}（15 分有効, ${reason}）`);
      return { sent: false };
    }
    try {
      await sendOtpMail(code, loginUrl, reason);
    } catch (e) {
      console.error(`[auth] OTP メール送信に失敗: ${e.code || ''} ${e.message}`);
      console.warn(`[auth] 送信失敗のため OTP をログに出力: ${code}（15 分有効, ${reason}）`);
      return { sent: false };
    }
    console.log(`[auth] OTP をメール送信: ${maskEmail(recipient)}（${reason}）`);
    return { sent: true };
  }

  async function sendOtpMail(code, loginUrl, reason) {
    await transporter.sendMail({
      from: env.MAIL_FROM || 's3-share-notify <no-reply@localhost>',
      to: recipient,
      subject: `[s3-share-notify] 管理画面のワンタイムパスワード: ${code}`,
      text: [
        `${ownerName} さん`,
        '',
        `管理画面のワンタイムパスワード: ${code}`,
        `有効期限: 15 分（1 回のみ使用可能）`,
        `ログイン: ${loginUrl}`,
        '',
        'ログイン後にパスキーを登録すると、以降はパスキーでログインできます。',
        `送信理由: ${reason}`,
      ].join('\n'),
    });
  }

  // --- WebAuthn のチャレンジ（短命・メモリ） ---
  const challenges = new Map(); // id -> { challenge, exp }
  function putChallenge(challenge) {
    const id = crypto.randomBytes(16).toString('base64url');
    challenges.set(id, { challenge, exp: Date.now() + 5 * MIN });
    for (const [k, v] of challenges) if (v.exp < Date.now()) challenges.delete(k);
    return id;
  }
  function takeChallenge(id) {
    const c = challenges.get(id);
    challenges.delete(id);
    return c && c.exp >= Date.now() ? c.challenge : null;
  }

  const wrap = (fn) => (req, res) => fn(req, res).catch((e) => {
    console.error(e);
    res.status(400).json({ error: String(e.message || e) });
  });

  // ===== 公開（未ログインで使う）ルート =====
  const publicRouter = express.Router();
  publicRouter.use(express.json());

  publicRouter.get('/auth/info', (req, res) => {
    res.json({
      mode: 'otp-passkey',
      loggedIn: Boolean(readSession(req)),
      hasPasskeys: state.passkeys.length > 0,
      mailTo: recipient ? maskEmail(recipient) : null,
      mailEnabled: Boolean(transporter && recipient),
    });
  });

  publicRouter.post('/auth/otp/send', wrap(async (_req, res) => {
    const wait = lastSentAt + OTP_RESEND_INTERVAL - Date.now();
    if (wait > 0) return res.status(429).json({ error: `${Math.ceil(wait / 1000)} 秒後に再送できます` });
    const r = await issueAndSendOtp('ログイン画面から再送');
    res.json(r);
  }));

  publicRouter.post('/auth/otp/verify', (req, res) => {
    const code = String(req.body?.code || '').trim();
    if (!otp || otp.exp < Date.now()) { otp = null; return res.status(401).json({ error: 'OTP が無効です（期限切れ・未発行）。再送してください' }); }
    if (++otp.attempts > OTP_MAX_ATTEMPTS) { otp = null; return res.status(401).json({ error: '試行回数を超えました。再送してください' }); }
    const given = Buffer.from(hashOtp(code));
    if (!crypto.timingSafeEqual(given, Buffer.from(otp.hash))) return res.status(401).json({ error: 'OTP が違います' });
    otp = null; // 1 回限り
    issueSession(res, { kind: 'otp' }, OTP_SESSION_TTL);
    res.json({ ok: true, sessionMinutes: OTP_SESSION_TTL / MIN });
  });

  publicRouter.post('/auth/passkey/login/options', wrap(async (_req, res) => {
    const options = await generateAuthenticationOptions({ rpID, userVerification: 'preferred' });
    res.json({ challengeId: putChallenge(options.challenge), options });
  }));

  publicRouter.post('/auth/passkey/login/verify', wrap(async (req, res) => {
    const expectedChallenge = takeChallenge(req.body?.challengeId);
    if (!expectedChallenge) return res.status(400).json({ error: 'チャレンジが無効です。やり直してください' });
    const response = req.body.response;
    const pk = state.passkeys.find((p) => p.id === response?.id);
    if (!pk) return res.status(401).json({ error: '登録されていないパスキーです' });
    const { verified, authenticationInfo } = await verifyAuthenticationResponse({
      response, expectedChallenge, expectedOrigin: origin, expectedRPID: rpID,
      credential: { id: pk.id, publicKey: Buffer.from(pk.publicKey, 'base64url'), counter: pk.counter, transports: pk.transports },
    });
    if (!verified) return res.status(401).json({ error: '検証に失敗しました' });
    pk.counter = authenticationInfo.newCounter;
    pk.lastUsedAt = new Date().toISOString();
    save();
    issueSession(res, { kind: 'passkey', cred: pk.id }, PASSKEY_SESSION_TTL);
    res.json({ ok: true });
  }));

  publicRouter.post('/auth/logout', (_req, res) => {
    res.clearCookie('sid', { path: '/' });
    res.json({ ok: true });
  });

  // ===== 管理（要ログイン）ルートの関門 =====
  function requireAdmin(req, res, next) {
    const s = readSession(req);
    if (s) { req.session = s; return next(); }
    const isApi = req.path.startsWith('/api/') || req.path.startsWith('/auth/');
    if (!isApi && req.method === 'GET') return res.redirect('/login.html');
    res.status(401).json({ error: 'login required' });
  }

  // ===== ログイン後のルート（パスキー管理） =====
  const adminRouter = express.Router();
  adminRouter.use(express.json());

  adminRouter.get('/auth/session', (req, res) => {
    res.json({
      kind: req.session.kind,
      expiresAt: new Date(req.session.exp).toISOString(),
      passkeys: state.passkeys.map(({ id, name, createdAt, lastUsedAt }) => ({ id, name, createdAt, lastUsedAt })),
    });
  });

  adminRouter.post('/auth/passkey/register/options', wrap(async (_req, res) => {
    const options = await generateRegistrationOptions({
      rpName: 's3-share-notify',
      rpID,
      userID: Buffer.from(state.userId, 'base64url'),
      userName: ownerName,
      attestationType: 'none',
      excludeCredentials: state.passkeys.map((p) => ({ id: p.id, transports: p.transports })),
      authenticatorSelection: { residentKey: 'required', userVerification: 'preferred' },
    });
    res.json({ challengeId: putChallenge(options.challenge), options });
  }));

  adminRouter.post('/auth/passkey/register/verify', wrap(async (req, res) => {
    const expectedChallenge = takeChallenge(req.body?.challengeId);
    if (!expectedChallenge) return res.status(400).json({ error: 'チャレンジが無効です。やり直してください' });
    const { verified, registrationInfo } = await verifyRegistrationResponse({
      response: req.body.response, expectedChallenge, expectedOrigin: origin, expectedRPID: rpID,
    });
    if (!verified) return res.status(400).json({ error: '検証に失敗しました' });
    const { credential } = registrationInfo;
    const pk = {
      id: credential.id,
      publicKey: Buffer.from(credential.publicKey).toString('base64url'),
      counter: credential.counter,
      transports: credential.transports || [],
      name: String(req.body.name || '').slice(0, 50) || `パスキー ${state.passkeys.length + 1}`,
      createdAt: new Date().toISOString(),
      lastUsedAt: null,
    };
    state.passkeys.push(pk);
    save();
    // 登録したパスキーで永続セッションに切り替える
    issueSession(res, { kind: 'passkey', cred: pk.id }, PASSKEY_SESSION_TTL);
    res.json({ ok: true, id: pk.id });
  }));

  adminRouter.delete('/auth/passkeys/:id', (req, res) => {
    const before = state.passkeys.length;
    state.passkeys = state.passkeys.filter((p) => p.id !== req.params.id);
    save();
    res.json({ deleted: before - state.passkeys.length });
  });

  async function onStart() {
    console.log(`[auth] OTP + パスキー認証（origin: ${origin}, 登録済みパスキー: ${state.passkeys.length}）`);
    // パスキー未登録のときだけ起動時に OTP を送る（登録済みならログイン画面から再送できる）
    if (state.passkeys.length === 0) {
      try {
        await issueAndSendOtp('起動時（パスキー未登録）');
      } catch (e) {
        console.error('[auth] OTP メール送信に失敗:', e.message);
      }
    }
  }

  return { mode: 'otp-passkey', publicRouter, requireAdmin, adminRouter, onStart };
}

// SMTP_URL（smtp:// または smtps://user:pass@host:port）を検証して transporter を作る。
// URL 文字列を nodemailer にそのまま渡すと、不正な URL のとき Node の警告にパスワードごと出力されるため、
// ここで分解して渡し、エラー時も値は表示しない。
function createTransporter(raw) {
  if (!raw) return null;
  const hint = '形式: smtps://ユーザー%40gmail.com:アプリパスワード@smtp.gmail.com:465（ユーザー名の @ は %40）';
  let u;
  try {
    u = new URL(raw);
  } catch {
    console.error(`[auth] SMTP_URL の形式が不正です（値は表示しません）。${hint}`);
    return null;
  }
  const problems = [];
  if (u.protocol !== 'smtp:' && u.protocol !== 'smtps:') problems.push('スキームが smtp:// / smtps:// ではない');
  if (!u.hostname) problems.push('ホスト名が空');
  if (!u.username || !u.password) problems.push('ユーザー名またはパスワードが空');
  if (problems.length) {
    console.error(`[auth] SMTP_URL の形式が不正です: ${problems.join(' / ')}。${hint}`);
    return null;
  }
  const secure = u.protocol === 'smtps:';
  console.log(`[auth] SMTP: ${u.protocol}//${maskEmail(decodeURIComponent(u.username))}@${u.hostname}:${u.port || (secure ? 465 : 587)}`);
  return nodemailer.createTransport({
    host: u.hostname,
    port: Number(u.port) || (secure ? 465 : 587),
    secure,
    auth: { user: decodeURIComponent(u.username), pass: decodeURIComponent(u.password) },
    connectionTimeout: 15_000,
    greetingTimeout: 15_000,
    socketTimeout: 30_000,
  });
}

function parseCookies(header = '') {
  const out = {};
  for (const part of header.split(';')) {
    const i = part.indexOf('=');
    if (i > 0) out[part.slice(0, i).trim()] = decodeURIComponent(part.slice(i + 1).trim());
  }
  return out;
}

function maskEmail(e) {
  if (!e.includes('@')) return `${e.slice(0, 2)}***`;
  const [user, domain] = e.split('@');
  return `${user.slice(0, 2)}***@${domain}`;
}
