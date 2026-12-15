"""Docker コンテナ起動時に 1 回だけ実行（レンタルサーバーでは不要）:
実行時データ（OTP・チャレンジ・配信履歴・FCM トークン）を消去し、パスキー未登録なら OTP を送る。
"""
import glob
import os
import sys

APP_DIR = os.path.dirname(os.path.abspath(__file__))
sys.path[:0] = [APP_DIR, os.path.join(APP_DIR, "lib")]

from fcm_notify.app import App  # noqa: E402
from fcm_notify.settings import Settings  # noqa: E402

settings = Settings(APP_DIR)
for f in glob.glob(os.path.join(settings.runtime_dir, "*.json")):
    os.remove(f)
App(APP_DIR, settings, quiet=False, mode="admin").startup()
