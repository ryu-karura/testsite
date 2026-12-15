#!/usr/bin/env bash
# レンタルサーバー（さくら等）に置く一式を作る。Docker だけ必要。
# 使い方: bash scripts/package.sh php|python   → dist/fcm-notify-<php|python>.zip
#   app/  … アプリ本体・依存ライブラリ・フロントエンド・config.sample.ini（公開ディレクトリの外に置く）
#   www/        … 利用者用の入口（受信ページ）: index.php / index.cgi と .htaccess（公開ディレクトリに置く）
#   www-admin/  … 管理者用の入口（管理画面）: 同上（公開ディレクトリの、利用者に知らせない名前のフォルダに置く）
set -euo pipefail
cd "$(dirname "$0")/.."

b=${1:?usage: scripts/package.sh php|python}
out="dist/fcm-notify-$b"
rm -rf "$out" "$out.zip"
mkdir -p "$out/app" "$out/www" "$out/www-admin"

case "$b" in
  php)
    cp -r php/app/src php/app/composer.json php/app/composer.lock "$out/app/"
    # 依存ライブラリ（vendor/）を composer で入れる
    docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/$out/app:/app" -w /app composer:2 \
      install --no-dev --no-interaction --no-progress --optimize-autoloader --ignore-platform-reqs --no-scripts
    cp php/www/index.php php/www/.htaccess "$out/www/"
    cp php/www-admin/index.php php/www-admin/.htaccess "$out/www-admin/"
    ;;
  python)
    cp -r python/app/fcm_notify python/app/requirements.txt "$out/app/"
    # 純 Python の依存ライブラリだけを app/lib に入れる（レンタルサーバー側でコンパイル不要）
    docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp -v "$PWD/$out/app:/app" -w /app python:3.8-slim \
      pip install --no-cache-dir --disable-pip-version-check --no-compile --target lib -r requirements.txt
    cp python/www/index.cgi python/www/.htaccess "$out/www/"
    cp python/www-admin/index.cgi python/www-admin/.htaccess "$out/www-admin/"
    chmod 755 "$out/www/index.cgi" "$out/www-admin/index.cgi"
    ;;
  *) echo "php か python を指定してください" >&2; exit 1 ;;
esac

cp -r frontend "$out/app/frontend"
cp config.sample.ini "$out/app/config.sample.ini"
find "$out" -name __pycache__ -prune -exec rm -rf {} +
(cd dist && rm -f "fcm-notify-$b.zip" && python3 -c "
import os, sys, zipfile
root = sys.argv[1]
with zipfile.ZipFile(root + '.zip', 'w', zipfile.ZIP_DEFLATED) as z:
    for d, _, fs in os.walk(root):
        for f in fs:
            p = os.path.join(d, f)
            info = zipfile.ZipInfo.from_file(p, p)
            info.external_attr = (os.stat(p).st_mode & 0o777 | 0o100000) << 16
            with open(p, 'rb') as fh:
                z.writestr(info, fh.read(), zipfile.ZIP_DEFLATED)
" "fcm-notify-$b")
echo "作成: $out.zip（展開すると app/・www/・www-admin/）"
