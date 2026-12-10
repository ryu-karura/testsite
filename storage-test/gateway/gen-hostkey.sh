#!/bin/sh
# SFTP ゲートウェイのホスト鍵を生成（一度だけ。再生成するとクライアントのフィンガープリント登録が無効になる）
# Ed25519 は Apache MINA SSHD が追加ライブラリ(net.i2p eddsa / BouncyCastle)なしでは扱えないため ECDSA P-256 を使う
set -eu
cd "$(dirname "$0")"
mkdir -p keys
if [ -f keys/ssh_host_ecdsa_key ]; then
  echo "keys/ssh_host_ecdsa_key already exists"; exit 0
fi
openssl ecparam -name prime256v1 -genkey -noout -out keys/ssh_host_ecdsa_key
chmod 644 keys/ssh_host_ecdsa_key
echo "generated keys/ssh_host_ecdsa_key"
