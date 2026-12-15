# Tomcat 9 に管理サーバーの設定ファイルの場所を知らせる。
# Tomcat の bin/setenv.sh に置く。既にあるときは、次の行を書き足す
export CATALINA_OPTS="$CATALINA_OPTS -DFCM_NOTIFY_CONFIG=/etc/fcm-notify/config.ini"
