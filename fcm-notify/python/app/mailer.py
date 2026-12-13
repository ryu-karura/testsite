"""OTP メール送信（SMTP）。SMTP_URL の値はログに出さない。"""
from __future__ import annotations

import logging
import smtplib
import ssl
from dataclasses import dataclass
from email.message import EmailMessage
from urllib.parse import unquote, urlparse

log = logging.getLogger("fcm-notify.mail")

HINT = "形式: smtps://ユーザー%40gmail.com:アプリパスワード@smtp.gmail.com:465（ユーザー名の @ は %40）"


def mask_email(addr: str) -> str:
    if "@" not in addr:
        return addr[:2] + "***"
    user, domain = addr.split("@", 1)
    return f"{user[:2]}***@{domain}"


@dataclass(frozen=True)
class SmtpConfig:
    host: str
    port: int
    secure: bool
    user: str
    password: str


def parse_smtp_url(raw: str) -> SmtpConfig | None:
    if not raw:
        return None
    try:
        u = urlparse(raw)
        port = u.port
    except ValueError:
        log.error("[auth] SMTP_URL の形式が不正です（値は表示しません）。%s", HINT)
        return None
    problems = []
    if u.scheme not in ("smtp", "smtps"):
        problems.append("スキームが smtp:// / smtps:// ではない")
    if not u.hostname:
        problems.append("ホスト名が空")
    if bool(u.username) != bool(u.password):
        problems.append("ユーザー名とパスワードは両方指定するか、両方省略する")
    if problems:
        log.error("[auth] SMTP_URL の形式が不正です: %s。%s", " / ".join(problems), HINT)
        return None
    secure = u.scheme == "smtps"
    cfg = SmtpConfig(
        host=u.hostname,
        port=port or (465 if secure else 587),
        secure=secure,
        user=unquote(u.username or ""),
        password=unquote(u.password or ""),
    )
    who = f"{mask_email(cfg.user)}@" if cfg.user else ""
    log.info("[auth] SMTP: %s://%s%s:%d", u.scheme, who, cfg.host, cfg.port)
    return cfg


def send_mail(cfg: SmtpConfig, mail_from: str, to: str, subject: str, text: str) -> None:
    msg = EmailMessage()
    msg["From"] = mail_from
    msg["To"] = to
    msg["Subject"] = subject
    msg.set_content(text)
    context = ssl.create_default_context()
    if cfg.secure:
        with smtplib.SMTP_SSL(cfg.host, cfg.port, timeout=15, context=context) as s:
            if cfg.user:
                s.login(cfg.user, cfg.password)
            s.send_message(msg)
    else:
        with smtplib.SMTP(cfg.host, cfg.port, timeout=15) as s:
            s.ehlo()
            if s.has_extn("starttls"):
                s.starttls(context=context)
                s.ehlo()
            if cfg.user:
                s.login(cfg.user, cfg.password)
            s.send_message(msg)
