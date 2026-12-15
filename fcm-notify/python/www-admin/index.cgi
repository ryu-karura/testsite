#!/usr/local/bin/python3
# -*- coding: utf-8 -*-
# fcm-notify（Python / CGI）の管理者用の入口（管理画面とログインだけ。受信ページは www/ の入口）。
# 利用者に知らせない名前のフォルダに、このファイルと .htaccess だけを置く。
# アプリ本体（app/）は公開ディレクトリの外に置き、下の APP_DIR を設置先に合わせて書き換える。
# 1 行目は python3 の場所（さくらのレンタルサーバーは /usr/local/bin/python3）。パーミッションは 755。
import os
import sys

APP_DIR = os.environ.get("FCM_NOTIFY_APP_DIR") or os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app")
sys.path[:0] = [APP_DIR, os.path.join(APP_DIR, "lib")]

# CGI では Authorization ヘッダーが渡らないため、.htaccess で環境変数に入れたものを戻す
if "HTTP_AUTHORIZATION" not in os.environ and os.environ.get("REDIRECT_HTTP_AUTHORIZATION"):
    os.environ["HTTP_AUTHORIZATION"] = os.environ["REDIRECT_HTTP_AUTHORIZATION"]

from wsgiref.handlers import CGIHandler  # noqa: E402

from fcm_notify.app import App  # noqa: E402

CGIHandler().run(App(APP_DIR, mode="admin"))
