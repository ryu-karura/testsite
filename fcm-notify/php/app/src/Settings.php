<?php

declare(strict_types=1);

namespace FcmNotify;

/**
 * 設定。値は「環境変数 → config.ini」の順に探す（レンタルサーバーでは config.ini、Docker では環境変数）。
 * config.ini の場所: 環境変数 FCM_NOTIFY_CONFIG、なければ app/config.ini。
 * JSON 値（サービスアカウント鍵・Firebase Web 設定）は *_FILE でファイルパスを指定してもよい。
 */
final class Settings
{
    public function __construct(
        public readonly string $appDir,
        public readonly string $frontendDir,
        public readonly string $dataDir,
        public readonly string $origin,
        public readonly string $rpId,
        public readonly bool $secureCookie,
        public readonly string $adminUser,
        public readonly string $adminPass,
        public readonly string $smtpUrl,
        public readonly string $mailFrom,
        public readonly string $recipient,
        public readonly string $ownerName,
        public readonly string $fcmTopic,
        public readonly ?array $fcmServiceAccount,
        public readonly ?array $firebaseWebConfig,
        public readonly string $vapidKey,
    ) {
    }

    public static function load(string $appDir): self
    {
        $iniPath = (string) (getenv('FCM_NOTIFY_CONFIG') ?: $appDir . '/config.ini');
        $ini = is_file($iniPath) ? (parse_ini_file($iniPath, false, INI_SCANNER_RAW) ?: []) : [];
        $get = static function (string $k, string $default = '') use ($ini): string {
            $v = getenv($k);
            if ($v !== false && $v !== '') {
                return $v;
            }
            $v = $ini[$k] ?? '';
            return $v !== '' ? (string) $v : $default;
        };
        $json = static function (string $key) use ($get): ?array {
            $raw = $get($key);
            if ($raw === '' && ($file = $get($key . '_FILE')) !== '') {
                $raw = (string) @file_get_contents($file);
            }
            if ($raw === '') {
                return null;
            }
            $v = json_decode($raw, true, 512, JSON_THROW_ON_ERROR);
            return is_array($v) ? $v : null;
        };
        $rel = static fn (string $p): string => str_starts_with($p, '/') ? $p : $appDir . '/' . $p;

        $u = parse_url($get('APP_ORIGIN', 'http://localhost:8090')) ?: [];
        $scheme = $u['scheme'] ?? 'http';
        $host = $u['host'] ?? 'localhost';

        return new self(
            appDir: $appDir,
            frontendDir: rtrim($rel($get('FRONTEND_DIR', 'frontend')), '/'),
            dataDir: rtrim($rel($get('DATA_DIR', 'data')), '/'),
            origin: $scheme . '://' . $host . (isset($u['port']) ? ':' . $u['port'] : ''),
            rpId: $host,
            secureCookie: $scheme === 'https',
            adminUser: $get('ADMIN_USER', 'admin'),
            adminPass: $get('ADMIN_PASS'),
            smtpUrl: $get('SMTP_URL'),
            mailFrom: $get('MAIL_FROM', 'fcm-notify <no-reply@localhost>'),
            recipient: $get('ADMIN_EMAIL') ?: $get('OWNER_EMAIL'),
            ownerName: $get('GITHUB_USER', 'admin'),
            fcmTopic: $get('FCM_TOPIC', 'notify'),
            fcmServiceAccount: $json('FCM_SERVICE_ACCOUNT_JSON'),
            firebaseWebConfig: $json('FIREBASE_WEB_CONFIG'),
            vapidKey: $get('FCM_VAPID_KEY'),
        );
    }

    public function runtimeDir(): string
    {
        return $this->dataDir . '/runtime';
    }
}
