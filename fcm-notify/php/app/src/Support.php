<?php

declare(strict_types=1);

namespace FcmNotify;

/** 共通の小道具: ログ、base64url、時刻、ファイルロック付き JSON 保存。 */
final class Support
{
    public static function log(string $message): void
    {
        file_put_contents('php://stderr', $message . "\n");
    }

    public static function b64u(string $bin): string
    {
        return rtrim(strtr(base64_encode($bin), '+/', '-_'), '=');
    }

    public static function b64uDecode(string $s): string
    {
        $bin = base64_decode(strtr($s, '-_', '+/') . str_repeat('=', (4 - strlen($s) % 4) % 4), true);
        return $bin === false ? '' : $bin;
    }

    public static function nowMs(): int
    {
        return (int) floor(microtime(true) * 1000);
    }

    public static function iso(int $ms): string
    {
        return gmdate('Y-m-d\TH:i:s', intdiv($ms, 1000)) . sprintf('.%03dZ', $ms % 1000);
    }

    public static function maskEmail(string $addr): string
    {
        if (!str_contains($addr, '@')) {
            return substr($addr, 0, 2) . '***';
        }
        [$user, $domain] = explode('@', $addr, 2);
        return substr($user, 0, 2) . '***@' . $domain;
    }

    /** JSON ファイルを排他ロックして読み、$fn で変更して書き戻す。$fn の戻り値を返す。 */
    public static function withJsonFile(string $path, callable $fn, mixed $default = []): mixed
    {
        $dir = dirname($path);
        if (!is_dir($dir)) {
            mkdir($dir, 0700, true);
        }
        $fp = fopen($path, 'c+');
        if ($fp === false) {
            throw new \RuntimeException("cannot open {$path}");
        }
        try {
            flock($fp, LOCK_EX);
            $raw = stream_get_contents($fp);
            $data = $raw === '' || $raw === false ? $default : json_decode($raw, true);
            if ($data === null) {
                $data = $default;
            }
            $result = $fn($data);
            ftruncate($fp, 0);
            rewind($fp);
            fwrite($fp, json_encode($data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_PRETTY_PRINT));
            fflush($fp);
            chmod($path, 0600);
            return $result;
        } finally {
            flock($fp, LOCK_UN);
            fclose($fp);
        }
    }

    /** 共有ロックで読むだけ。 */
    public static function readJsonFile(string $path, mixed $default = []): mixed
    {
        if (!is_file($path)) {
            return $default;
        }
        $fp = fopen($path, 'r');
        if ($fp === false) {
            return $default;
        }
        try {
            flock($fp, LOCK_SH);
            $data = json_decode((string) stream_get_contents($fp), true);
            return $data ?? $default;
        } finally {
            flock($fp, LOCK_UN);
            fclose($fp);
        }
    }
}
