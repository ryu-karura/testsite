"""環境変数からの設定読み込み。"""
from __future__ import annotations

import json
import os
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import urlparse


@dataclass(frozen=True)
class Settings:
    port: int
    frontend_dir: Path
    data_dir: Path
    origin: str
    rp_id: str
    secure_cookie: bool
    admin_user: str
    admin_pass: str
    smtp_url: str
    mail_from: str
    recipient: str
    owner_name: str
    fcm_topic: str
    fcm_service_account: dict | None
    firebase_web_config: dict | None
    vapid_key: str


def load_settings() -> Settings:
    env = os.environ
    origin_url = urlparse(env.get("APP_ORIGIN") or "http://localhost:8090")
    origin = f"{origin_url.scheme}://{origin_url.netloc}"
    sa = env.get("FCM_SERVICE_ACCOUNT_JSON") or ""
    web = env.get("FIREBASE_WEB_CONFIG") or ""
    return Settings(
        port=int(env.get("PORT") or 8080),
        frontend_dir=Path(env.get("FRONTEND_DIR") or "/app/frontend"),
        data_dir=Path(env.get("DATA_DIR") or "/data"),
        origin=origin,
        rp_id=origin_url.hostname or "localhost",
        secure_cookie=origin_url.scheme == "https",
        admin_user=env.get("ADMIN_USER") or "admin",
        admin_pass=env.get("ADMIN_PASS") or "",
        smtp_url=env.get("SMTP_URL") or "",
        mail_from=env.get("MAIL_FROM") or "fcm-notify <no-reply@localhost>",
        recipient=env.get("ADMIN_EMAIL") or env.get("OWNER_EMAIL") or "",
        owner_name=env.get("GITHUB_USER") or "admin",
        fcm_topic=env.get("FCM_TOPIC") or "notify",
        fcm_service_account=json.loads(sa) if sa else None,
        firebase_web_config=json.loads(web) if web else None,
        vapid_key=env.get("FCM_VAPID_KEY") or "",
    )
