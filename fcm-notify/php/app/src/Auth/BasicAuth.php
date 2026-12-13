<?php

declare(strict_types=1);

namespace FcmNotify\Auth;

/** ADMIN_PASS が設定されているときの Basic 認証。 */
final class BasicAuth
{
    public const MODE = 'basic';

    private readonly string $expected;

    public function __construct(string $user, string $password)
    {
        $this->expected = hash('sha256', "{$user}:{$password}", true);
    }

    public function check(?string $authorization): bool
    {
        $given = '';
        if ($authorization !== null && str_starts_with($authorization, 'Basic ')) {
            $given = (string) base64_decode(substr($authorization, 6), true);
        }
        return hash_equals($this->expected, hash('sha256', $given, true));
    }
}
