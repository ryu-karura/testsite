<?php

declare(strict_types=1);

namespace FcmNotify\Auth;

use FcmNotify\ApiError;
use FcmNotify\Mailer;
use FcmNotify\Settings;
use FcmNotify\Support;
use lbuchs\WebAuthn\Binary\ByteBuffer;
use lbuchs\WebAuthn\WebAuthn;
use lbuchs\WebAuthn\WebAuthnException;

/**
 * ADMIN_PASS が空のときの認証: メールのワンタイムパスワード → パスキー登録 → パスキーで永続ログイン。
 *
 * PHP はリクエストごとにプロセスが分かれるため、OTP・チャレンジは DATA_DIR/runtime/ にファイルで持つ
 * （コンテナ起動時に消去するので「再起動で失効」は他の実装と同じ）。
 */
final class OtpPasskeyAuth
{
    public const MODE = 'otp-passkey';
    private const MIN_MS = 60_000;
    public const OTP_TTL_MS = 15 * self::MIN_MS;
    public const OTP_SESSION_TTL_MS = 15 * self::MIN_MS;
    public const PASSKEY_SESSION_TTL_MS = 400 * 24 * 60 * self::MIN_MS;
    private const OTP_MAX_ATTEMPTS = 5;
    private const OTP_RESEND_INTERVAL_MS = 60_000;
    private const CHALLENGE_TTL_MS = 5 * self::MIN_MS;

    private array $state;
    private readonly string $stateFile;

    public function __construct(private readonly Settings $s, private readonly ?Mailer $mailer)
    {
        $this->stateFile = $s->dataDir . '/auth-state.json';
        $this->state = Support::withJsonFile($this->stateFile, static function (array &$st): array {
            if (!isset($st['sessionSecret'])) {
                $st = [
                    'sessionSecret' => Support::b64u(random_bytes(32)),
                    'userId' => Support::b64u(random_bytes(16)),
                    'passkeys' => [],
                ];
            }
            return $st;
        });
    }

    /** @return list<array<string, mixed>> */
    public function passkeys(): array
    {
        return $this->state['passkeys'];
    }

    public function mailEnabled(): bool
    {
        return $this->mailer !== null && $this->s->recipient !== '';
    }

    // ---------- セッション Cookie ----------
    private function sign(string $body): string
    {
        return Support::b64u(hash_hmac('sha256', $body, $this->state['sessionSecret'], true));
    }

    /** @return array{0: string, 1: int} Cookie 値と Max-Age 秒 */
    public function makeSession(string $kind, int $ttlMs, ?string $cred = null): array
    {
        $payload = ['kind' => $kind, 'exp' => Support::nowMs() + $ttlMs];
        if ($cred !== null) {
            $payload['cred'] = $cred;
        }
        $body = Support::b64u(json_encode($payload, JSON_UNESCAPED_SLASHES));
        return ["{$body}.{$this->sign($body)}", intdiv($ttlMs, 1000)];
    }

    public function readSession(?string $raw): ?array
    {
        if ($raw === null || !str_contains($raw, '.')) {
            return null;
        }
        [$body, $mac] = explode('.', $raw, 2);
        if (!hash_equals($this->sign($body), $mac)) {
            return null;
        }
        $s = json_decode(Support::b64uDecode($body), true);
        if (!is_array($s) || ($s['exp'] ?? 0) < Support::nowMs()) {
            return null;
        }
        if (($s['kind'] ?? '') === 'passkey') {
            $ids = array_column($this->passkeys(), 'id');
            if (!in_array($s['cred'] ?? null, $ids, true)) {
                return null;
            }
        }
        return $s;
    }

    // ---------- OTP ----------
    private function otpFile(): string
    {
        return $this->s->runtimeDir() . '/otp.json';
    }

    private function hashOtp(string $code): string
    {
        return hash('sha256', $this->state['sessionSecret'] . ':' . $code);
    }

    /** @return array{sent: bool} */
    public function issueAndSendOtp(string $reason, string $basePath = ''): array
    {
        $code = sprintf('%06d', random_int(0, 999_999));
        Support::withJsonFile($this->otpFile(), function (array &$o) use ($code): void {
            $o = ['hash' => $this->hashOtp($code), 'exp' => Support::nowMs() + self::OTP_TTL_MS, 'attempts' => 0, 'lastSentAt' => Support::nowMs()];
        });
        if (!$this->mailEnabled()) {
            Support::log("[auth] メール未設定（SMTP_URL / 宛先）のため OTP をログにのみ出力: {$code}（15 分有効, {$reason}）");
            return ['sent' => false];
        }
        $text = implode("\n", [
            "{$this->s->ownerName} さん",
            '',
            "管理画面のワンタイムパスワード: {$code}",
            '有効期限: 15 分（1 回のみ使用可能）',
            "ログイン: {$this->s->origin}{$basePath}/login.html",
            '',
            'ログイン後にパスキーを登録すると、以降はパスキーでログインできます。',
            "送信理由: {$reason}",
        ]);
        try {
            $this->mailer->send($this->s->mailFrom, $this->s->recipient, "[fcm-notify] 管理画面のワンタイムパスワード: {$code}", $text);
        } catch (\Throwable $e) {
            Support::log('[auth] OTP メール送信に失敗: ' . get_class($e) . ' ' . $e->getMessage());
            Support::log("[auth] 送信失敗のため OTP をログに出力: {$code}（15 分有効, {$reason}）");
            return ['sent' => false];
        }
        Support::log('[auth] OTP をメール送信: ' . Support::maskEmail($this->s->recipient) . "（{$reason}）");
        return ['sent' => true];
    }

    /** @return array{sent: bool} */
    public function resendOtp(string $basePath = ''): array
    {
        $last = (int) (Support::readJsonFile($this->otpFile())['lastSentAt'] ?? 0);
        $wait = $last + self::OTP_RESEND_INTERVAL_MS - Support::nowMs();
        if ($wait > 0) {
            throw new ApiError(429, (int) ceil($wait / 1000) . ' 秒後に再送できます');
        }
        return $this->issueAndSendOtp('ログイン画面から再送', $basePath);
    }

    public function verifyOtp(string $code): void
    {
        $code = trim($code);
        $error = Support::withJsonFile($this->otpFile(), function (array &$o) use ($code): ?ApiError {
            if (!isset($o['hash']) || $o['exp'] < Support::nowMs()) {
                unset($o['hash'], $o['exp'], $o['attempts']);
                return new ApiError(401, 'OTP が無効です（期限切れ・未発行）。再送してください');
            }
            $o['attempts']++;
            if ($o['attempts'] > self::OTP_MAX_ATTEMPTS) {
                unset($o['hash'], $o['exp'], $o['attempts']);
                return new ApiError(401, '試行回数を超えました。再送してください');
            }
            if (!hash_equals($o['hash'], $this->hashOtp($code))) {
                return new ApiError(401, 'OTP が違います');
            }
            unset($o['hash'], $o['exp'], $o['attempts']); // 1 回限り
            return null;
        });
        if ($error !== null) {
            throw $error;
        }
    }

    // ---------- WebAuthn ----------
    private function webAuthn(): WebAuthn
    {
        // フォーマットは制限しない（attestation は none を要求するが、返ってきた形式は受け付ける）
        return new WebAuthn('fcm-notify', $this->s->rpId, null, true);
    }

    private function challengeFile(): string
    {
        return $this->s->runtimeDir() . '/challenges.json';
    }

    private function putChallenge(string $challenge): string
    {
        $id = Support::b64u(random_bytes(16));
        Support::withJsonFile($this->challengeFile(), static function (array &$c) use ($id, $challenge): void {
            $now = Support::nowMs();
            $c = array_filter($c, static fn ($v) => $v['exp'] >= $now);
            $c[$id] = ['challenge' => Support::b64u($challenge), 'exp' => $now + self::CHALLENGE_TTL_MS];
        });
        return $id;
    }

    private function takeChallenge(?string $id): string
    {
        $item = Support::withJsonFile($this->challengeFile(), static function (array &$c) use ($id): ?array {
            $v = $c[(string) $id] ?? null;
            unset($c[(string) $id]);
            return $v;
        });
        if ($item === null || $item['exp'] < Support::nowMs()) {
            throw new ApiError(400, 'チャレンジが無効です。やり直してください');
        }
        return Support::b64uDecode($item['challenge']);
    }

    /** clientDataJSON の origin が APP_ORIGIN と完全一致するか（ライブラリの検査はホスト名の後方一致のみのため）。 */
    private function assertOrigin(string $clientDataJson): void
    {
        $origin = json_decode($clientDataJson, true)['origin'] ?? null;
        if ($origin !== $this->s->origin) {
            throw new ApiError(400, '検証に失敗しました: origin が一致しません');
        }
    }

    /** @return array{challengeId: string, options: mixed} */
    public function registrationOptions(): array
    {
        $wa = $this->webAuthn();
        $exclude = array_map(static fn (array $p) => Support::b64uDecode($p['id']), $this->passkeys());
        $args = $wa->getCreateArgs(
            Support::b64uDecode($this->state['userId']),
            $this->s->ownerName,
            $this->s->ownerName,
            60,
            'required',
            'preferred',
            null,
            $exclude,
        );
        $args->publicKey->attestation = 'none';
        unset($args->publicKey->extensions);
        $challengeId = $this->putChallenge($wa->getChallenge()->getBinaryString());
        return ['challengeId' => $challengeId, 'options' => json_decode(json_encode($args->publicKey), true)];
    }

    /** @return array<string, mixed> 登録したパスキー */
    public function register(?string $challengeId, array $response, string $name): array
    {
        $challenge = $this->takeChallenge($challengeId);
        $clientData = Support::b64uDecode((string) ($response['response']['clientDataJSON'] ?? ''));
        $this->assertOrigin($clientData);
        try {
            $data = $this->webAuthn()->processCreate(
                $clientData,
                Support::b64uDecode((string) ($response['response']['attestationObject'] ?? '')),
                new ByteBuffer($challenge),
                false,
                true,
                false,
            );
        } catch (WebAuthnException $e) {
            throw new ApiError(400, '検証に失敗しました: ' . $e->getMessage());
        }
        $credId = $data->credentialId instanceof ByteBuffer ? $data->credentialId->getBinaryString() : (string) $data->credentialId;
        $pk = [
            'id' => Support::b64u($credId),
            'publicKey' => $data->credentialPublicKey, // PEM
            'counter' => (int) ($data->signatureCounter ?? 0),
            'transports' => $response['response']['transports'] ?? [],
            'name' => mb_substr(trim($name), 0, 50) ?: 'パスキー ' . (count($this->passkeys()) + 1),
            'createdAt' => Support::iso(Support::nowMs()),
            'lastUsedAt' => null,
        ];
        $this->updateState(static function (array &$st) use ($pk): void {
            $st['passkeys'][] = $pk;
        });
        return $pk;
    }

    /** @return array{challengeId: string, options: mixed} */
    public function authenticationOptions(): array
    {
        $wa = $this->webAuthn();
        $args = $wa->getGetArgs([], 60, true, true, true, true, true, 'preferred');
        $challengeId = $this->putChallenge($wa->getChallenge()->getBinaryString());
        $opts = json_decode(json_encode($args->publicKey), true);
        $opts['userVerification'] = 'preferred';
        unset($opts['allowCredentials']);
        return ['challengeId' => $challengeId, 'options' => $opts];
    }

    /** @return array<string, mixed> 使ったパスキー */
    public function authenticate(?string $challengeId, array $response): array
    {
        $challenge = $this->takeChallenge($challengeId);
        $pk = null;
        foreach ($this->passkeys() as $p) {
            if ($p['id'] === ($response['id'] ?? null)) {
                $pk = $p;
            }
        }
        if ($pk === null) {
            throw new ApiError(401, '登録されていないパスキーです');
        }
        $clientData = Support::b64uDecode((string) ($response['response']['clientDataJSON'] ?? ''));
        $this->assertOrigin($clientData);
        $wa = $this->webAuthn();
        try {
            $wa->processGet(
                $clientData,
                Support::b64uDecode((string) ($response['response']['authenticatorData'] ?? '')),
                Support::b64uDecode((string) ($response['response']['signature'] ?? '')),
                $pk['publicKey'],
                new ByteBuffer($challenge),
                (int) $pk['counter'],
            );
        } catch (WebAuthnException $e) {
            throw new ApiError(401, '検証に失敗しました: ' . $e->getMessage());
        }
        $counter = $wa->getSignatureCounter() ?? (int) $pk['counter'];
        $id = $pk['id'];
        $this->updateState(static function (array &$st) use ($id, $counter): void {
            foreach ($st['passkeys'] as &$p) {
                if ($p['id'] === $id) {
                    $p['counter'] = $counter;
                    $p['lastUsedAt'] = Support::iso(Support::nowMs());
                }
            }
        });
        return $pk;
    }

    public function deletePasskey(string $id): int
    {
        return $this->updateState(static function (array &$st) use ($id): int {
            $before = count($st['passkeys']);
            $st['passkeys'] = array_values(array_filter($st['passkeys'], static fn ($p) => $p['id'] !== $id));
            return $before - count($st['passkeys']);
        });
    }

    private function updateState(callable $fn): mixed
    {
        $result = null;
        $this->state = Support::withJsonFile($this->stateFile, static function (array &$st) use ($fn, &$result): array {
            $result = $fn($st);
            return $st;
        });
        return $result;
    }

    /** コンテナ起動時に bin/startup.php から呼ぶ。 */
    public function onStart(): void
    {
        Support::log("[auth] OTP + パスキー認証（origin: {$this->s->origin}, 登録済みパスキー: " . count($this->passkeys()) . '）');
        if ($this->passkeys() === []) {
            $this->issueAndSendOtp('起動時（パスキー未登録）');
        }
    }
}
