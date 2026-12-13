<?php

declare(strict_types=1);

namespace FcmNotify;

use PHPMailer\PHPMailer\PHPMailer;

/** OTP メール送信（SMTP）。SMTP_URL の値はログに出さない。 */
final class Mailer
{
    private const HINT = '形式: smtps://ユーザー%40gmail.com:アプリパスワード@smtp.gmail.com:465（ユーザー名の @ は %40）';

    private function __construct(
        private readonly string $host,
        private readonly int $port,
        private readonly bool $secure,
        private readonly string $user,
        private readonly string $password,
    ) {
    }

    public static function fromUrl(string $raw, bool $quiet = false): ?self
    {
        if ($raw === '') {
            return null;
        }
        $u = parse_url($raw);
        if ($u === false) {
            $quiet || Support::log('[auth] SMTP_URL の形式が不正です（値は表示しません）。' . self::HINT);
            return null;
        }
        $problems = [];
        $scheme = $u['scheme'] ?? '';
        if ($scheme !== 'smtp' && $scheme !== 'smtps') {
            $problems[] = 'スキームが smtp:// / smtps:// ではない';
        }
        if (($u['host'] ?? '') === '') {
            $problems[] = 'ホスト名が空';
        }
        if (isset($u['user']) !== isset($u['pass'])) {
            $problems[] = 'ユーザー名とパスワードは両方指定するか、両方省略する';
        }
        if ($problems) {
            $quiet || Support::log('[auth] SMTP_URL の形式が不正です: ' . implode(' / ', $problems) . '。' . self::HINT);
            return null;
        }
        $secure = $scheme === 'smtps';
        $m = new self(
            $u['host'],
            (int) ($u['port'] ?? ($secure ? 465 : 587)),
            $secure,
            rawurldecode($u['user'] ?? ''),
            rawurldecode($u['pass'] ?? ''),
        );
        if (!$quiet) {
            $who = $m->user !== '' ? Support::maskEmail($m->user) . '@' : '';
            Support::log("[auth] SMTP: {$scheme}://{$who}{$m->host}:{$m->port}");
        }
        return $m;
    }

    public function send(string $from, string $to, string $subject, string $text): void
    {
        $mail = new PHPMailer(true);
        $mail->isSMTP();
        $mail->Host = $this->host;
        $mail->Port = $this->port;
        $mail->Timeout = 15;
        $mail->CharSet = PHPMailer::CHARSET_UTF8;
        if ($this->secure) {
            $mail->SMTPSecure = PHPMailer::ENCRYPTION_SMTPS;
        } else {
            $mail->SMTPSecure = '';
            $mail->SMTPAutoTLS = true;
        }
        if ($this->user !== '') {
            $mail->SMTPAuth = true;
            $mail->Username = $this->user;
            $mail->Password = $this->password;
        }
        $parsed = PHPMailer::parseAddresses($from);
        $mail->setFrom($parsed[0]['address'] ?? 'no-reply@localhost', $parsed[0]['name'] ?? '');
        $mail->addAddress($to);
        $mail->Subject = $subject;
        $mail->Body = $text;
        $mail->send();
    }
}
