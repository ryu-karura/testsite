#!/bin/sh
# 自己署名CAとサーバ証明書を生成する（検証用）
set -eu
cd "$(dirname "$0")"
SAN="${CERT_SAN:-DNS:rustfs,DNS:localhost,DNS:gw-sftp,IP:127.0.0.1}"
openssl req -x509 -newkey rsa:2048 -nodes -days 825 -subj "/CN=testsite-ca" \
  -keyout ca.key -out ca.crt
openssl req -newkey rsa:2048 -nodes -subj "/CN=rustfs" -keyout rustfs_key.pem -out server.csr
printf "subjectAltName=%s\nextendedKeyUsage=serverAuth\n" "$SAN" > san.ext
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days 825 \
  -extfile san.ext -out rustfs_cert.pem
rm -f server.csr san.ext ca.srl
# コンテナ内ユーザ(10001)が読めるように
chmod 644 rustfs_cert.pem rustfs_key.pem ca.crt
# Java用truststore
rm -f truststore.p12
keytool -importcert -noprompt -alias testsite-ca -file ca.crt \
  -keystore truststore.p12 -storetype PKCS12 -storepass changeit >/dev/null 2>&1 || \
  echo "keytool not found: truststore.p12 skipped"
echo "generated: ca.crt rustfs_cert.pem rustfs_key.pem truststore.p12"
