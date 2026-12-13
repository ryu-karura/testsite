#!/bin/sh
# Docker 起動時: config.ini を生成し、起動時処理（OTP 送信など）を www-data で実行してから Apache を起動する
set -e
: "${DATA_DIR:=/data}"
mkdir -p "$DATA_DIR" && chown -R www-data:www-data "$DATA_DIR"
/usr/local/bin/fcm-notify-write-config /srv/fcm-notify/app/config.ini www-data
su -s /bin/sh www-data -c "php /srv/fcm-notify/app/bin/startup.php"
. /etc/apache2/envvars
mkdir -p "$APACHE_RUN_DIR/socks" "$APACHE_LOCK_DIR" "$APACHE_LOG_DIR"
exec apache2 -DFOREGROUND
