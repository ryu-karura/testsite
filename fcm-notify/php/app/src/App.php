<?php

declare(strict_types=1);

namespace FcmNotify;

use FcmNotify\Auth\BasicAuth;
use FcmNotify\Auth\OtpPasskeyAuth;
use Psr\Http\Message\ResponseInterface as Response;
use Psr\Http\Message\ServerRequestInterface as Request;
use Slim\App as SlimApp;
use Slim\Exception\HttpMethodNotAllowedException;
use Slim\Exception\HttpNotFoundException;
use Slim\Factory\AppFactory;

/** fcm-notify PHP バックエンド（Slim 4）。仕様: docs/fcm-notify/01-api.md */
final class App
{
    private const FIREBASE_SDK = 'https://www.gstatic.com/firebasejs/11.0.2';
    private const HISTORY_MAX = 100;
    /** 利用者用の入口だけが受け付けるパス。これ以外の API は管理者用の入口だけが受け付ける */
    private const PUBLIC_ROUTES = ['/config.js', '/firebase-messaging-sw.js', '/api/subscribe'];

    /** 入口の種類。public: 利用者用（受信ページだけ）、admin: 管理者用（管理画面・ログインだけ） */
    private readonly string $mode;

    private readonly Settings $s;
    private readonly Push $push;
    /** 利用者用の入口（public）では null（ログインを扱わない） */
    private readonly BasicAuth|OtpPasskeyAuth|null $auth;
    private readonly bool $subscribeEnabled;
    /** 設置先のパス（例: /notify）。ルート直下なら空文字。 */
    private string $basePath = '';

    public function __construct(string $appDir, ?Settings $settings = null, bool $quiet = true, ?string $mode = null)
    {
        $mode = strtolower(trim($mode ?? (getenv('APP_MODE') ?: 'public')));
        if (!in_array($mode, ['public', 'admin'], true)) {
            throw new \InvalidArgumentException("APP_MODE は public か admin: {$mode}");
        }
        $this->mode = $mode;
        $this->s = $settings ?? Settings::load($appDir);
        $this->push = new Push($this->s);
        $this->auth = $this->mode === 'public' ? null : ($this->s->adminPass !== ''
            ? new BasicAuth($this->s->adminUser, $this->s->adminPass)
            : new OtpPasskeyAuth($this->s, Mailer::fromUrl($this->s->smtpUrl, $quiet)));
        $this->subscribeEnabled = $this->push->enabled() && $this->s->firebaseWebConfig !== null && $this->s->vapidKey !== '';
    }

    /** コンテナ起動時の処理（bin/startup.php）。 */
    public function startup(): void
    {
        if ($this->auth instanceof OtpPasskeyAuth) {
            $this->auth->onStart();
        }
        Support::log("listening on :8080 (backend: php, FCM: {$this->push->mode()}, topic: {$this->s->fcmTopic}, auth: " . ($this->auth === null ? '-' : $this->auth::MODE) . ')');
    }

    public function build(): SlimApp
    {
        $app = AppFactory::create();
        // CGI では SCRIPT_NAME が /<設置パス>/index.php になる
        $dir = str_replace('\\', '/', dirname((string) ($_SERVER['SCRIPT_NAME'] ?? '/index.php')));
        $this->basePath = rtrim($dir === '.' ? '' : $dir, '/');
        $app->setBasePath($this->basePath);
        $app->addBodyParsingMiddleware();
        // 入口の種類に合わない API は、存在しないものとして扱う（静的ファイルは下の最後のルートで振り分ける）
        $app->add(function (Request $req, $handler): Response {
            $route = \Slim\Routing\RouteContext::fromRequest($req)->getRoute();
            $pattern = $route?->getPattern();
            if ($pattern !== null && $pattern !== '/[{path:.*}]'
                && in_array($pattern, self::PUBLIC_ROUTES, true) !== ($this->mode === 'public')) {
                throw new ApiError(404, 'not found');
            }
            return $handler->handle($req);
        });
        $app->addRoutingMiddleware();
        $errors = $app->addErrorMiddleware(false, false, false);
        $errors->setDefaultErrorHandler(function (Request $req, \Throwable $e) use ($app): Response {
            $res = $app->getResponseFactory()->createResponse();
            return match (true) {
                $e instanceof ApiError => self::json($res, ['error' => $e->getMessage()], $e->status),
                $e instanceof NeedLogin => $this->needLogin($req, $res),
                $e instanceof HttpNotFoundException => self::json($res, ['error' => 'not found'], 404),
                $e instanceof HttpMethodNotAllowedException => self::json($res, ['error' => 'method not allowed'], 405),
                default => $this->internalError($res, $e),
            };
        });

        // ---------- 公開: 受信ページ ----------
        $app->get('/config.js', function (Request $req, Response $res): Response {
            $cfg = [
                'subscribeEnabled' => $this->subscribeEnabled,
                'firebase' => $this->subscribeEnabled ? $this->s->firebaseWebConfig : null,
                'vapidKey' => $this->subscribeEnabled ? $this->s->vapidKey : null,
            ];
            return self::js($res, 'window.APP_CONFIG = ' . json_encode($cfg, JSON_UNESCAPED_SLASHES) . ';');
        });
        $app->get('/firebase-messaging-sw.js', function (Request $req, Response $res): Response {
            if (!$this->subscribeEnabled) {
                return $res->withStatus(404);
            }
            $sdk = self::FIREBASE_SDK;
            $cfg = json_encode($this->s->firebaseWebConfig, JSON_UNESCAPED_SLASHES);
            return self::js($res, "importScripts('{$sdk}/firebase-app-compat.js');\nimportScripts('{$sdk}/firebase-messaging-compat.js');\nfirebase.initializeApp({$cfg});\nfirebase.messaging();\n");
        });
        $app->post('/api/subscribe', function (Request $req, Response $res): Response {
            if (!$this->subscribeEnabled) {
                throw new ApiError(404, 'subscribe disabled');
            }
            $token = self::body($req)['token'] ?? null;
            if (!is_string($token) || $token === '') {
                throw new ApiError(400, 'token is required');
            }
            try {
                return self::json($res, $this->push->subscribe($token));
            } catch (\Throwable $e) {
                throw new ApiError(502, '購読に失敗しました: ' . $e->getMessage());
            }
        });

        // ---------- 公開: ログイン ----------
        $app->get('/auth/info', function (Request $req, Response $res): Response {
            if ($this->auth instanceof BasicAuth) {
                return self::json($res, ['mode' => BasicAuth::MODE]);
            }
            return self::json($res, [
                'mode' => OtpPasskeyAuth::MODE,
                'loggedIn' => $this->currentSession($req) !== null,
                'hasPasskeys' => $this->auth->passkeys() !== [],
                'mailTo' => $this->s->recipient !== '' ? Support::maskEmail($this->s->recipient) : null,
                'mailEnabled' => $this->auth->mailEnabled(),
            ]);
        });
        $app->post('/auth/otp/send', fn (Request $req, Response $res) => self::json($res, $this->otp()->resendOtp($this->basePath)));
        $app->post('/auth/otp/verify', function (Request $req, Response $res): Response {
            $a = $this->otp();
            $a->verifyOtp((string) (self::body($req)['code'] ?? ''));
            [$v, $age] = $a->makeSession('otp', OtpPasskeyAuth::OTP_SESSION_TTL_MS);
            return $this->withSession(self::json($res, ['ok' => true, 'sessionMinutes' => 15]), $v, $age);
        });
        $app->post('/auth/passkey/login/options', fn (Request $req, Response $res) => self::json($res, $this->otp()->authenticationOptions()));
        $app->post('/auth/passkey/login/verify', function (Request $req, Response $res): Response {
            $a = $this->otp();
            $b = self::body($req);
            $pk = $a->authenticate($b['challengeId'] ?? null, (array) ($b['response'] ?? []));
            [$v, $age] = $a->makeSession('passkey', OtpPasskeyAuth::PASSKEY_SESSION_TTL_MS, $pk['id']);
            return $this->withSession(self::json($res, ['ok' => true]), $v, $age);
        });
        $app->post('/auth/logout', fn (Request $req, Response $res) => $this->withSession(self::json($res, ['ok' => true]), '', 0));

        // ---------- 要ログイン: API ----------
        $app->get('/api/status', function (Request $req, Response $res): Response {
            $this->requireAdmin($req);
            return self::json($res, [
                'backend' => 'php',
                'fcmMode' => $this->push->mode(),
                'topic' => $this->s->fcmTopic,
                'subscribeEnabled' => $this->subscribeEnabled,
                'authMode' => $this->auth::MODE,
            ]);
        });
        $app->get('/api/history', function (Request $req, Response $res): Response {
            $this->requireAdmin($req);
            return self::json($res, Support::readJsonFile($this->historyFile()));
        });
        $app->post('/api/notify', function (Request $req, Response $res): Response {
            $this->requireAdmin($req);
            $b = self::body($req);
            $title = trim((string) ($b['title'] ?? ''));
            $body = trim((string) ($b['body'] ?? ''));
            if ($title === '' && $body === '') {
                throw new ApiError(400, '通知タイトルか本文を入力してください');
            }
            if (mb_strlen($title) > 100 || mb_strlen($body) > 1000) {
                throw new ApiError(400, 'タイトルは 100 文字、本文は 1000 文字までです');
            }
            try {
                $result = $this->push->send($title, $body);
            } catch (\Throwable $e) {
                Support::log('FCM 送信に失敗: ' . $e->getMessage());
                throw new ApiError(502, 'FCM 送信に失敗しました: ' . $e->getMessage());
            }
            $entry = ['at' => Support::iso(Support::nowMs()), 'title' => $title, 'body' => $body, 'push' => $result];
            Support::withJsonFile($this->historyFile(), static function (array &$h) use ($entry): void {
                array_unshift($h, $entry);
                $h = array_slice($h, 0, self::HISTORY_MAX);
            });
            return self::json($res, $entry);
        });
        $app->get('/auth/session', function (Request $req, Response $res): Response {
            $s = $this->requireAdmin($req);
            $a = $this->otp();
            return self::json($res, [
                'kind' => $s['kind'],
                'expiresAt' => Support::iso((int) $s['exp']),
                'passkeys' => array_map(static fn ($p) => [
                    'id' => $p['id'], 'name' => $p['name'], 'createdAt' => $p['createdAt'], 'lastUsedAt' => $p['lastUsedAt'],
                ], $a->passkeys()),
            ]);
        });
        $app->post('/auth/passkey/register/options', function (Request $req, Response $res): Response {
            $this->requireAdmin($req);
            return self::json($res, $this->otp()->registrationOptions());
        });
        $app->post('/auth/passkey/register/verify', function (Request $req, Response $res): Response {
            $this->requireAdmin($req);
            $a = $this->otp();
            $b = self::body($req);
            $pk = $a->register($b['challengeId'] ?? null, (array) ($b['response'] ?? []), (string) ($b['name'] ?? ''));
            [$v, $age] = $a->makeSession('passkey', OtpPasskeyAuth::PASSKEY_SESSION_TTL_MS, $pk['id']);
            return $this->withSession(self::json($res, ['ok' => true, 'id' => $pk['id']]), $v, $age);
        });
        $app->delete('/auth/passkeys/{id}', function (Request $req, Response $res, array $args): Response {
            $this->requireAdmin($req);
            return self::json($res, ['deleted' => $this->otp()->deletePasskey($args['id'])]);
        });

        // ---------- 静的ファイル（最後に評価） ----------
        $app->get('/[{path:.*}]', function (Request $req, Response $res, array $args): Response {
            $path = $args['path'] ?? '';
            if ($this->mode === 'public') {
                // 利用者用: 受信ページだけ（入口の URL を開くと受信ページ）
                if ($file = self::safeFile($this->s->frontendDir . '/public', $path === '' ? 'subscribe.html' : $path)) {
                    return self::file($res, $file);
                }
                throw new ApiError(404, 'not found');
            }
            // 管理者用: ログイン画面とその部品はログインなしで返す。それ以外はログインが必要
            if ($path !== '' && ($file = self::safeFile($this->s->frontendDir . '/login', $path))) {
                return self::file($res, $file);
            }
            $this->requireAdmin($req);
            if ($file = self::safeFile($this->s->frontendDir . '/admin', $path === '' ? 'index.html' : $path)) {
                return self::file($res, $file);
            }
            throw new ApiError(404, 'not found');
        });

        return $app;
    }

    // ---------- 認証まわり ----------
    private function otp(): OtpPasskeyAuth
    {
        if (!$this->auth instanceof OtpPasskeyAuth) {
            throw new ApiError(404, 'not found');
        }
        return $this->auth;
    }

    private function currentSession(Request $req): ?array
    {
        if ($this->auth instanceof BasicAuth) {
            return $this->auth->check($req->getHeaderLine('Authorization') ?: null) ? [] : null;
        }
        return $this->auth->readSession($req->getCookieParams()['sid'] ?? null);
    }

    private function requireAdmin(Request $req): array
    {
        return $this->currentSession($req) ?? throw new NeedLogin();
    }

    private function needLogin(Request $req, Response $res): Response
    {
        if ($this->auth instanceof BasicAuth) {
            $res->getBody()->write('Unauthorized');
            return $res->withStatus(401)->withHeader('WWW-Authenticate', 'Basic realm="fcm-notify admin", charset="UTF-8"');
        }
        $path = substr($req->getUri()->getPath(), strlen($this->basePath));
        if ($req->getMethod() === 'GET' && !str_starts_with($path, '/api/') && !str_starts_with($path, '/auth/')) {
            return $res->withStatus(302)->withHeader('Location', $this->basePath . '/login.html');
        }
        return self::json($res, ['error' => 'login required'], 401);
    }

    private function withSession(Response $res, string $value, int $maxAge): Response
    {
        $cookie = 'sid=' . $value . '; Path=' . $this->basePath . '/; HttpOnly; SameSite=Strict; Max-Age=' . $maxAge;
        if ($this->s->secureCookie) {
            $cookie .= '; Secure';
        }
        return $res->withAddedHeader('Set-Cookie', $cookie);
    }

    private function historyFile(): string
    {
        return $this->s->runtimeDir() . '/history.json';
    }

    private function internalError(Response $res, \Throwable $e): Response
    {
        Support::log('internal error: ' . get_class($e) . ': ' . $e->getMessage());
        return self::json($res, ['error' => 'internal error'], 500);
    }

    // ---------- 応答の組み立て ----------
    private static function body(Request $req): array
    {
        $b = $req->getParsedBody();
        return is_array($b) ? $b : [];
    }

    private static function json(Response $res, mixed $data, int $status = 200): Response
    {
        $res->getBody()->write(json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES));
        return $res->withStatus($status)->withHeader('Content-Type', 'application/json; charset=utf-8');
    }

    private static function js(Response $res, string $code): Response
    {
        $res->getBody()->write($code);
        return $res->withHeader('Content-Type', 'application/javascript; charset=utf-8');
    }

    private static function safeFile(string $base, string $rel): ?string
    {
        $baseReal = realpath($base);
        $p = realpath($base . '/' . $rel);
        if ($baseReal === false || $p === false || !str_starts_with($p, $baseReal . '/') || !is_file($p)) {
            return null;
        }
        return $p;
    }

    private static function file(Response $res, string $path): Response
    {
        $types = ['html' => 'text/html; charset=utf-8', 'js' => 'application/javascript; charset=utf-8', 'css' => 'text/css; charset=utf-8'];
        $type = $types[pathinfo($path, PATHINFO_EXTENSION)] ?? 'application/octet-stream';
        $res->getBody()->write((string) file_get_contents($path));
        return $res->withHeader('Content-Type', $type)->withHeader('Cache-Control', 'no-cache');
    }
}
