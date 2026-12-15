#!/usr/bin/env bash
# 用途ごとの配布物を dist/ に作る。GitHub Actions からも使う。
# 使い方: bash scripts/package.sh バージョン [site|admin-standalone|admin-tomcat|firebase ...]
# 用途を書かないと、すべて作る。管理サーバーを作るには Java 17 と Maven が必要
set -euo pipefail
cd "$(dirname "$0")/.."

version=${1:?使い方: bash scripts/package.sh バージョン [用途 ...]}
shift
[[ "$version" =~ ^[0-9A-Za-z][0-9A-Za-z.-]*$ ]] || { echo "バージョンに使えるのは英数字と . - です: $version" >&2; exit 1; }
[ $# -gt 0 ] || set -- site admin-standalone admin-tomcat firebase

built=
war() {
  [ -n "$built" ] || mvn -q -B -ntp -f admin/pom.xml clean package -DskipTests
  built=1
  cp admin/target/fcm-notify-admin.war admin/config.sample.ini site/topics.json "$1/"
}

for target in "$@"; do
  out="dist/fcm-notify-$target-$version"
  rm -rf "$out" "$out.zip"
  mkdir -p "$out"
  case "$target" in
    site) cp -r site/. "$out/" ;;
    admin-standalone) war "$out"; cp admin/deploy/fcm-notify.service "$out/" ;;
    admin-tomcat) war "$out"; cp admin/deploy/setenv.sh "$out/" ;;
    firebase) cp firebase/firestore.rules "$out/" ;;
    *) echo "用途は site / admin-standalone / admin-tomcat / firebase のどれかです: $target" >&2; exit 1 ;;
  esac
  (cd "$out" && zip -qr "../$(basename "$out").zip" .)
  echo "$out.zip"
done
