<?php

declare(strict_types=1);

namespace FcmNotify;

/** 未ログインで管理ルートにアクセスした（応答はモードとパスで決まる）。 */
final class NeedLogin extends \RuntimeException
{
}
