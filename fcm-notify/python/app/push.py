"""FCM 送信・トピック購読（サービスアカウント未設定なら MOCK）。"""
from __future__ import annotations

import firebase_admin
from firebase_admin import credentials, messaging

from .config import Settings


class Push:
    def __init__(self, settings: Settings):
        self.topic = settings.fcm_topic
        self.enabled = settings.fcm_service_account is not None
        if self.enabled:
            firebase_admin.initialize_app(credentials.Certificate(settings.fcm_service_account))

    @property
    def mode(self) -> str:
        return "FCM" if self.enabled else "MOCK"

    def send(self, title: str, body: str) -> dict:
        if not self.enabled:
            return {"mode": "MOCK", "id": None}
        message = messaging.Message(topic=self.topic, notification=messaging.Notification(title=title, body=body))
        return {"mode": "FCM", "id": messaging.send(message)}

    def subscribe(self, token: str) -> dict:
        r = messaging.subscribe_to_topic([token], self.topic)
        return {"success": r.success_count == 1, "errors": [e.reason for e in r.errors]}
