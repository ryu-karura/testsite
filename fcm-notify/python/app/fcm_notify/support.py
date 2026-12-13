"""共通の小道具: ログ、base64url、時刻、ファイルロック付き JSON 保存。

CGI ではリクエストごとにプロセスが分かれるため、状態はすべてファイルに置き fcntl.flock で排他する。
Python 3.8 以降で動くように書く（レンタルサーバーの python3 を想定）。
"""
import base64
import fcntl
import json
import os
import sys
import time
from datetime import datetime, timezone


def log(message):
    sys.stderr.write(message + "\n")
    sys.stderr.flush()


def b64u(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def b64u_decode(s):
    if isinstance(s, str):
        s = s.encode("ascii")
    return base64.urlsafe_b64decode(s + b"=" * (-len(s) % 4))


def now_ms():
    return int(time.time() * 1000)


def iso(ms):
    dt = datetime.fromtimestamp(ms / 1000, tz=timezone.utc)
    return dt.strftime("%Y-%m-%dT%H:%M:%S.") + "%03dZ" % (ms % 1000)


def mask_email(addr):
    if "@" not in addr:
        return addr[:2] + "***"
    user, domain = addr.split("@", 1)
    return "%s***@%s" % (user[:2], domain)


def update_json(path, fn, default=None):
    """JSON ファイルを排他ロックして読み、fn(data) で変更して書き戻す。fn の戻り値を返す。

    fn は data を直接書き換える。丸ごと置き換えたいときは (戻り値, 新しい data) のタプルを返す代わりに
    data.clear() / data.update() を使う。
    """
    os.makedirs(os.path.dirname(path), mode=0o700, exist_ok=True)
    fd = os.open(path, os.O_RDWR | os.O_CREAT, 0o600)
    with os.fdopen(fd, "r+", encoding="utf-8") as f:
        fcntl.flock(f, fcntl.LOCK_EX)
        try:
            raw = f.read()
            try:
                data = json.loads(raw) if raw else None
            except ValueError:
                data = None
            if data is None:
                data = {} if default is None else default
            result = fn(data)
            f.seek(0)
            f.truncate()
            f.write(json.dumps(data, ensure_ascii=False, indent=2))
            f.flush()
            return result
        finally:
            fcntl.flock(f, fcntl.LOCK_UN)


def read_json(path, default=None):
    try:
        with open(path, "r", encoding="utf-8") as f:
            fcntl.flock(f, fcntl.LOCK_SH)
            try:
                raw = f.read()
            finally:
                fcntl.flock(f, fcntl.LOCK_UN)
        return json.loads(raw) if raw else default
    except (FileNotFoundError, ValueError):
        return default


class ApiError(Exception):
    """API のエラー応答（{"error": message} とステータス）。"""

    def __init__(self, status, message):
        Exception.__init__(self, message)
        self.status = status
        self.message = message
