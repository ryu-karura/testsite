"""設定。値は「環境変数 → config.ini」の順に探す（レンタルサーバーでは config.ini、Docker では環境変数）。

config.ini の場所: 環境変数 FCM_NOTIFY_CONFIG、なければ app/config.ini。
JSON 値（サービスアカウント鍵・Firebase Web 設定）は *_FILE でファイルパスを指定してもよい。
"""
import configparser
import json
import os
from urllib.parse import urlparse

SECTION = "fcm-notify"


class Settings(object):
    def __init__(self, app_dir):
        self.app_dir = app_dir
        ini_path = os.environ.get("FCM_NOTIFY_CONFIG") or os.path.join(app_dir, "config.ini")
        parser = configparser.RawConfigParser()
        parser.optionxform = str  # キーの大文字小文字を保つ
        if os.path.isfile(ini_path):
            parser.read(ini_path, encoding="utf-8")
        self._ini = dict(parser.items(SECTION)) if parser.has_section(SECTION) else {}

        origin = urlparse(self.get("APP_ORIGIN", "http://localhost:8090"))
        self.origin = "%s://%s" % (origin.scheme, origin.netloc)
        self.rp_id = origin.hostname or "localhost"
        self.secure_cookie = origin.scheme == "https"
        self.frontend_dir = self._path(self.get("FRONTEND_DIR", "frontend"))
        self.data_dir = self._path(self.get("DATA_DIR", "data"))
        self.runtime_dir = os.path.join(self.data_dir, "runtime")
        self.admin_user = self.get("ADMIN_USER", "admin")
        self.admin_pass = self.get("ADMIN_PASS")
        self.smtp_url = self.get("SMTP_URL")
        self.mail_from = self.get("MAIL_FROM", "fcm-notify <no-reply@localhost>")
        self.recipient = self.get("ADMIN_EMAIL") or self.get("OWNER_EMAIL")
        self.owner_name = self.get("GITHUB_USER", "admin")
        self.fcm_topic = self.get("FCM_TOPIC", "notify")
        self.fcm_service_account = self._json("FCM_SERVICE_ACCOUNT_JSON")
        self.firebase_web_config = self._json("FIREBASE_WEB_CONFIG")
        self.vapid_key = self.get("FCM_VAPID_KEY")

    def get(self, key, default=""):
        v = os.environ.get(key)
        if v:
            return v
        v = self._ini.get(key, "").strip()
        if len(v) >= 2 and v[0] == v[-1] == '"':
            v = v[1:-1]
        return v or default

    def _path(self, p):
        return p if os.path.isabs(p) else os.path.join(self.app_dir, p)

    def _json(self, key):
        raw = self.get(key)
        if not raw:
            path = self.get(key + "_FILE")
            if path:
                with open(path, "r", encoding="utf-8") as f:
                    raw = f.read()
        return json.loads(raw) if raw else None
