"""OTP メール送信（SMTP、標準ライブラリのみ）。SMTP_URL の値はログに出さない。"""
import smtplib
import ssl
from email.message import EmailMessage
from email.utils import parseaddr, formataddr
from urllib.parse import unquote, urlparse

from .support import log, mask_email

HINT = "形式: smtps://ユーザー%40gmail.com:アプリパスワード@smtp.gmail.com:465（ユーザー名の @ は %40）"


class SmtpConfig(object):
    def __init__(self, host, port, secure, user, password):
        self.host = host
        self.port = port
        self.secure = secure
        self.user = user
        self.password = password


def parse_smtp_url(raw, quiet=True):
    if not raw:
        return None
    try:
        u = urlparse(raw)
        port = u.port
    except ValueError:
        if not quiet:
            log("[auth] SMTP_URL の形式が不正です（値は表示しません）。" + HINT)
        return None
    problems = []
    if u.scheme not in ("smtp", "smtps"):
        problems.append("スキームが smtp:// / smtps:// ではない")
    if not u.hostname:
        problems.append("ホスト名が空")
    if bool(u.username) != bool(u.password):
        problems.append("ユーザー名とパスワードは両方指定するか、両方省略する")
    if problems:
        if not quiet:
            log("[auth] SMTP_URL の形式が不正です: %s。%s" % (" / ".join(problems), HINT))
        return None
    secure = u.scheme == "smtps"
    cfg = SmtpConfig(u.hostname, port or (465 if secure else 587), secure,
                     unquote(u.username or ""), unquote(u.password or ""))
    if not quiet:
        who = mask_email(cfg.user) + "@" if cfg.user else ""
        log("[auth] SMTP: %s://%s%s:%d" % (u.scheme, who, cfg.host, cfg.port))
    return cfg


def send_mail(cfg, mail_from, to, subject, text):
    msg = EmailMessage()
    name, addr = parseaddr(mail_from)
    msg["From"] = formataddr((name, addr or "no-reply@localhost"))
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
