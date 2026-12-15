<?php

declare(strict_types=1);

// Docker コンテナ起動時に 1 回だけ実行（レンタルサーバーでは不要）:
// 実行時データ（OTP・チャレンジ・配信履歴）を消去し、パスキー未登録なら OTP を送る。
require __DIR__ . '/../vendor/autoload.php';

$appDir = dirname(__DIR__);
$settings = FcmNotify\Settings::load($appDir);
$runtime = $settings->runtimeDir();
if (is_dir($runtime)) {
    array_map('unlink', glob($runtime . '/*.json') ?: []);
}
(new FcmNotify\App($appDir, $settings, false, 'admin'))->startup();
