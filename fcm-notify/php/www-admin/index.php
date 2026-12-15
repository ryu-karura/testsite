<?php

declare(strict_types=1);

// fcm-notify（PHP / CGI）の管理者用の入口（管理画面とログインだけ。受信ページは www/ の入口）。
// 利用者に知らせない名前のフォルダに、このファイルと .htaccess だけを置く。
// アプリ本体（app/）は公開ディレクトリの外に置き、下の場所を設置先に合わせて書き換える。
$appDir = getenv('FCM_NOTIFY_APP_DIR') ?: __DIR__ . '/../app';

// CGI では Authorization ヘッダーが渡らないため、.htaccess で環境変数に入れたものを戻す
if (!isset($_SERVER['HTTP_AUTHORIZATION']) && isset($_SERVER['REDIRECT_HTTP_AUTHORIZATION'])) {
    $_SERVER['HTTP_AUTHORIZATION'] = $_SERVER['REDIRECT_HTTP_AUTHORIZATION'];
}

require $appDir . '/vendor/autoload.php';

(new FcmNotify\App($appDir, mode: 'admin'))->build()->run();
