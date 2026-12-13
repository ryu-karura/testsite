"""WebAuthn（パスキー）の登録・認証の検証。純 Python（ecdsa / rsa）で実装する。

W3C WebAuthn Level 2 の §7.1（登録）と §7.2（認証）の手順に従う。
- 対応アルゴリズム: ES256（-7, P-256）と RS256（-257）
- attestation は "none" を要求し、返ってきた attestation statement の検証は行わない
  （認証器の真正性は使わないため。公開鍵と署名の検証で本人性を確認する）
"""
import hashlib
import json
import struct

import rsa
from ecdsa import NIST256p, VerifyingKey
from ecdsa.keys import BadSignatureError
from ecdsa.util import sigdecode_der

from .support import b64u, b64u_decode

ALG_ES256 = -7
ALG_RS256 = -257
SUPPORTED_ALGS = (ALG_ES256, ALG_RS256)

FLAG_UP = 0x01
FLAG_UV = 0x04
FLAG_AT = 0x40


class WebAuthnError(Exception):
    pass


# ---------- CBOR（WebAuthn で使う範囲のデコーダ） ----------
def cbor_decode(data, pos=0):
    """data[pos:] の先頭の CBOR 項目を 1 つ読み、(値, 次の位置) を返す。"""
    if pos >= len(data):
        raise WebAuthnError("CBOR: データが途中で終わっています")
    initial = data[pos]
    major, info = initial >> 5, initial & 0x1F
    pos += 1
    if info < 24:
        arg = info
    elif info in (24, 25, 26, 27):
        size = 1 << (info - 24)
        if pos + size > len(data):
            raise WebAuthnError("CBOR: データが途中で終わっています")
        arg = int.from_bytes(data[pos:pos + size], "big")
        pos += size
    else:
        raise WebAuthnError("CBOR: 不定長などは非対応です")

    if major == 0:
        return arg, pos
    if major == 1:
        return -1 - arg, pos
    if major in (2, 3):
        end = pos + arg
        if end > len(data):
            raise WebAuthnError("CBOR: データが途中で終わっています")
        chunk = bytes(data[pos:end])
        return (chunk if major == 2 else chunk.decode("utf-8")), end
    if major == 4:
        items = []
        for _ in range(arg):
            v, pos = cbor_decode(data, pos)
            items.append(v)
        return items, pos
    if major == 5:
        m = {}
        for _ in range(arg):
            k, pos = cbor_decode(data, pos)
            v, pos = cbor_decode(data, pos)
            m[k] = v
        return m, pos
    if major == 6:  # タグは中身だけ返す
        return cbor_decode(data, pos)
    # major 7: simple / float
    if info == 20:
        return False, pos
    if info == 21:
        return True, pos
    if info in (22, 23):
        return None, pos
    if info == 26:
        return struct.unpack(">f", arg.to_bytes(4, "big"))[0], pos
    if info == 27:
        return struct.unpack(">d", arg.to_bytes(8, "big"))[0], pos
    raise WebAuthnError("CBOR: 非対応の値です")


# ---------- authenticatorData ----------
class AuthData(object):
    def __init__(self, raw):
        if len(raw) < 37:
            raise WebAuthnError("authenticatorData が短すぎます")
        self.raw = raw
        self.rp_id_hash = raw[:32]
        self.flags = raw[32]
        self.sign_count = int.from_bytes(raw[33:37], "big")
        self.credential_id = None
        self.credential_public_key = None  # COSE_Key（CBOR のバイト列）
        if self.flags & FLAG_AT:
            if len(raw) < 55:
                raise WebAuthnError("attestedCredentialData が短すぎます")
            id_len = int.from_bytes(raw[53:55], "big")
            start = 55 + id_len
            self.credential_id = raw[55:start]
            _, end = cbor_decode(raw, start)
            self.credential_public_key = raw[start:end]


def _client_data(client_data_json, expected_type, expected_challenge, expected_origin):
    try:
        c = json.loads(client_data_json.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        raise WebAuthnError("clientDataJSON を解析できません")
    if c.get("type") != expected_type:
        raise WebAuthnError("clientData.type が不正です")
    try:
        challenge = b64u_decode(c.get("challenge", ""))
    except ValueError:
        raise WebAuthnError("challenge が不正です")
    if challenge != expected_challenge:
        raise WebAuthnError("challenge が一致しません")
    if c.get("origin") != expected_origin:
        raise WebAuthnError("origin が一致しません")
    if c.get("crossOrigin") is True:
        raise WebAuthnError("crossOrigin は許可していません")
    return c


def _check_auth_data(auth, rp_id):
    if auth.rp_id_hash != hashlib.sha256(rp_id.encode("utf-8")).digest():
        raise WebAuthnError("rpIdHash が一致しません")
    if not auth.flags & FLAG_UP:
        raise WebAuthnError("ユーザーの操作（UP）がありません")


def _parse_cose_key(cose_bytes):
    key, _ = cbor_decode(cose_bytes)
    if not isinstance(key, dict):
        raise WebAuthnError("公開鍵の形式が不正です")
    alg = key.get(3)
    if alg not in SUPPORTED_ALGS:
        raise WebAuthnError("非対応のアルゴリズムです: %r" % (alg,))
    return key


def verify_signature(cose_bytes, signed_data, signature):
    key = _parse_cose_key(cose_bytes)
    alg = key[3]
    if alg == ALG_ES256:
        if key.get(1) != 2 or key.get(-1) != 1:
            raise WebAuthnError("ES256 の鍵が不正です")
        x, y = key.get(-2), key.get(-3)
        if not (isinstance(x, bytes) and isinstance(y, bytes) and len(x) == 32 and len(y) == 32):
            raise WebAuthnError("ES256 の鍵が不正です")
        vk = VerifyingKey.from_string(b"\x04" + x + y, curve=NIST256p)
        try:
            vk.verify(signature, signed_data, hashfunc=hashlib.sha256, sigdecode=sigdecode_der)
        except (BadSignatureError, Exception):
            raise WebAuthnError("署名の検証に失敗しました")
        return
    # RS256（PKCS#1 v1.5 + SHA-256）
    if key.get(1) != 3:
        raise WebAuthnError("RS256 の鍵が不正です")
    n, e = key.get(-1), key.get(-2)
    pub = rsa.PublicKey(int.from_bytes(n, "big"), int.from_bytes(e, "big"))
    try:
        method = rsa.verify(signed_data, signature, pub)
    except rsa.VerificationError:
        raise WebAuthnError("署名の検証に失敗しました")
    if method != "SHA-256":
        raise WebAuthnError("署名のハッシュ方式が不正です")


# ---------- オプション（PublicKeyCredential*OptionsJSON） ----------
def registration_options(rp_id, rp_name, user_id, user_name, challenge, exclude):
    return {
        "rp": {"name": rp_name, "id": rp_id},
        "user": {"id": b64u(user_id), "name": user_name, "displayName": user_name},
        "challenge": b64u(challenge),
        "pubKeyCredParams": [{"type": "public-key", "alg": a} for a in SUPPORTED_ALGS],
        "timeout": 60000,
        "excludeCredentials": [
            {"type": "public-key", "id": p["id"], "transports": p.get("transports") or []} for p in exclude
        ],
        "authenticatorSelection": {"residentKey": "required", "requireResidentKey": True,
                                   "userVerification": "preferred"},
        "attestation": "none",
    }


def authentication_options(rp_id, challenge):
    return {"challenge": b64u(challenge), "timeout": 60000, "rpId": rp_id, "userVerification": "preferred"}


# ---------- 検証 ----------
def verify_registration(response, expected_challenge, expected_origin, rp_id):
    """登録レスポンス（RegistrationResponseJSON）を検証し、保存する値を返す。"""
    r = response.get("response") or {}
    try:
        client_data_json = b64u_decode(r.get("clientDataJSON", ""))
        att_obj_raw = b64u_decode(r.get("attestationObject", ""))
    except ValueError:
        raise WebAuthnError("レスポンスの形式が不正です")
    _client_data(client_data_json, "webauthn.create", expected_challenge, expected_origin)
    att_obj, _ = cbor_decode(att_obj_raw)
    if not isinstance(att_obj, dict) or not isinstance(att_obj.get("authData"), bytes):
        raise WebAuthnError("attestationObject が不正です")
    auth = AuthData(att_obj["authData"])
    _check_auth_data(auth, rp_id)
    if auth.credential_id is None:
        raise WebAuthnError("認証器のデータに公開鍵がありません")
    cred_id = b64u(auth.credential_id)
    if response.get("id") != cred_id:
        raise WebAuthnError("credential id が一致しません")
    _parse_cose_key(auth.credential_public_key)  # 対応アルゴリズムか確認
    return {
        "id": cred_id,
        "publicKey": b64u(auth.credential_public_key),
        "counter": auth.sign_count,
        "transports": [t for t in (r.get("transports") or []) if isinstance(t, str)],
    }


def verify_authentication(response, expected_challenge, expected_origin, rp_id, credential, user_id):
    """認証レスポンス（AuthenticationResponseJSON）を検証し、新しい署名カウンタを返す。"""
    r = response.get("response") or {}
    try:
        client_data_json = b64u_decode(r.get("clientDataJSON", ""))
        auth_raw = b64u_decode(r.get("authenticatorData", ""))
        signature = b64u_decode(r.get("signature", ""))
        user_handle = b64u_decode(r["userHandle"]) if r.get("userHandle") else None
    except ValueError:
        raise WebAuthnError("レスポンスの形式が不正です")
    if user_handle is not None and user_handle != user_id:
        raise WebAuthnError("userHandle が一致しません")
    _client_data(client_data_json, "webauthn.get", expected_challenge, expected_origin)
    auth = AuthData(auth_raw)
    _check_auth_data(auth, rp_id)
    verify_signature(b64u_decode(credential["publicKey"]), auth_raw + hashlib.sha256(client_data_json).digest(),
                     signature)
    stored = int(credential.get("counter") or 0)
    if (auth.sign_count or stored) and auth.sign_count <= stored:
        raise WebAuthnError("署名カウンタが不正です（認証器の複製の可能性）")
    return auth.sign_count
