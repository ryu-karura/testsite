# fcm-notify PHP バックエンド（Apache + php-cgi。ビルドコンテキストは fcm-notify/）
FROM composer:2 AS vendor
WORKDIR /app
COPY php/app/composer.json php/app/composer.lock ./
RUN composer install --no-dev --no-interaction --no-progress --optimize-autoloader --ignore-platform-reqs --no-scripts

FROM debian:trixie-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends apache2 php8.4-cgi php8.4-cli php8.4-mbstring php8.4-xml php8.4-curl php8.4-bcmath ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && a2dissite 000-default && a2enmod rewrite cgid actions && a2enconf php8.4-cgi serve-cgi-bin \
 && sed -i 's/^Listen 80$//' /etc/apache2/ports.conf \
 && printf 'ServerTokens Prod\nServerSignature Off\n' > /etc/apache2/conf-enabled/zz-security.conf \
 && printf 'expose_php=Off\nlog_errors=On\ndisplay_errors=Off\n' > /etc/php/8.4/cgi/conf.d/99-app.ini
ENV DATA_DIR=/data
COPY php/docker/apache.conf /etc/apache2/sites-enabled/fcm-notify.conf
COPY --from=vendor /app/vendor /srv/fcm-notify/app/vendor
COPY php/app/src /srv/fcm-notify/app/src
COPY php/app/bin /srv/fcm-notify/app/bin
COPY frontend /srv/fcm-notify/app/frontend
# 利用者用の入口を / に、管理者用の入口を /admin/ に置く
COPY php/www /srv/fcm-notify/www
COPY php/www-admin /srv/fcm-notify/www/admin
COPY php/docker/entrypoint.sh /usr/local/bin/fcm-notify-entrypoint
COPY docker/write-config.sh /usr/local/bin/fcm-notify-write-config
RUN chmod +x /usr/local/bin/fcm-notify-entrypoint /usr/local/bin/fcm-notify-write-config
EXPOSE 8080
ENTRYPOINT ["fcm-notify-entrypoint"]
