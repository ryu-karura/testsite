# fcm-notify Python バックエンド（Apache + CGI。ビルドコンテキストは fcm-notify/）
FROM debian:trixie-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends apache2 python3 python3-pip ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && a2dissite 000-default && a2enmod rewrite cgid \
 && sed -i 's/^Listen 80$//' /etc/apache2/ports.conf \
 && printf 'ServerTokens Prod\nServerSignature Off\n' > /etc/apache2/conf-enabled/zz-security.conf \
 && ln -sf /usr/bin/python3 /usr/local/bin/python3
ENV DATA_DIR=/data
COPY python/docker/apache.conf /etc/apache2/sites-enabled/fcm-notify.conf
COPY python/app/requirements.txt /srv/fcm-notify/app/requirements.txt
RUN pip3 install --no-cache-dir --break-system-packages --target /srv/fcm-notify/app/lib -r /srv/fcm-notify/app/requirements.txt
COPY python/app/fcm_notify /srv/fcm-notify/app/fcm_notify
COPY python/app/startup.py /srv/fcm-notify/app/startup.py
COPY frontend /srv/fcm-notify/app/frontend
# 利用者用の入口を / に、管理者用の入口を /admin/ に置く
COPY python/www /srv/fcm-notify/www
COPY python/www-admin /srv/fcm-notify/www/admin
COPY python/docker/entrypoint.sh /usr/local/bin/fcm-notify-entrypoint
COPY docker/write-config.sh /usr/local/bin/fcm-notify-write-config
RUN chmod +x /usr/local/bin/fcm-notify-entrypoint /usr/local/bin/fcm-notify-write-config \
 && chmod 755 /srv/fcm-notify/www/index.cgi /srv/fcm-notify/www/admin/index.cgi
EXPOSE 8080
ENTRYPOINT ["fcm-notify-entrypoint"]
