"""密码哈希与 JWT 签发/校验。

密码哈希
--------
使用标准库 ``hashlib.scrypt``（内存硬算法，抗 GPU 暴力破解），
不依赖 bcrypt 之类的二进制包，避免不同平台安装失败。
存储格式：``scrypt$N$r$p$base64(salt)$base64(hash)``，自带参数便于未来升级。

JWT
---
- Access Token：短期（默认 1 天），用于业务接口鉴权；
- Refresh Token：长期（默认 30 天），只能用于换发 Access Token；
- payload 中带 ``type`` 字段区分两者，防止刷新令牌被直接用于业务接口。
"""

import base64
import hashlib
import hmac
import os
import secrets
from datetime import datetime, timedelta, timezone
from typing import Any, Dict, Optional

import jwt

from app.core.config import get_settings
from app.core.exceptions import AppException, ErrorCode

settings = get_settings()

# scrypt 参数：N=16384 约 16MB 内存，单次哈希 < 100ms，兼顾安全与体验
_SCRYPT_N = 16384
_SCRYPT_R = 8
_SCRYPT_P = 1
_SCRYPT_DKLEN = 32
_SALT_BYTES = 16

TOKEN_TYPE_ACCESS = "access"
TOKEN_TYPE_REFRESH = "refresh"


# ============================================================ 密码
def hash_password(password: str) -> str:
    """生成密码哈希（每次调用使用随机盐）。"""
    if not password:
        raise ValueError("密码不能为空")
    salt = os.urandom(_SALT_BYTES)
    dk = hashlib.scrypt(
        password.encode("utf-8"),
        salt=salt,
        n=_SCRYPT_N,
        r=_SCRYPT_R,
        p=_SCRYPT_P,
        dklen=_SCRYPT_DKLEN,
    )
    return "$".join(
        [
            "scrypt",
            str(_SCRYPT_N),
            str(_SCRYPT_R),
            str(_SCRYPT_P),
            base64.b64encode(salt).decode("ascii"),
            base64.b64encode(dk).decode("ascii"),
        ]
    )


def verify_password(password: str, stored: str) -> bool:
    """校验密码。使用 ``hmac.compare_digest`` 做恒定时间比较，防时序攻击。"""
    if not password or not stored:
        return False
    try:
        scheme, n, r, p, salt_b64, hash_b64 = stored.split("$")
        if scheme != "scrypt":
            return False
        salt = base64.b64decode(salt_b64)
        expected = base64.b64decode(hash_b64)
        dk = hashlib.scrypt(
            password.encode("utf-8"),
            salt=salt,
            n=int(n),
            r=int(r),
            p=int(p),
            dklen=len(expected),
        )
        return hmac.compare_digest(dk, expected)
    except Exception:  # noqa: BLE001 - 任何解析异常都视为校验失败
        return False


# ============================================================ JWT
def _create_token(subject: str, token_type: str, expires_delta: timedelta) -> str:
    """签发一个 JWT。"""
    now = datetime.now(timezone.utc)
    payload: Dict[str, Any] = {
        "sub": str(subject),
        "type": token_type,
        "iat": int(now.timestamp()),
        "nbf": int(now.timestamp()),
        "exp": int((now + expires_delta).timestamp()),
        "jti": secrets.token_hex(8),
        "iss": settings.APP_NAME,
    }
    return jwt.encode(payload, settings.JWT_SECRET, algorithm=settings.JWT_ALGORITHM)


def create_access_token(user_id: int) -> str:
    return _create_token(
        subject=str(user_id),
        token_type=TOKEN_TYPE_ACCESS,
        expires_delta=timedelta(minutes=settings.ACCESS_TOKEN_EXPIRE_MINUTES),
    )


def create_refresh_token(user_id: int) -> str:
    return _create_token(
        subject=str(user_id),
        token_type=TOKEN_TYPE_REFRESH,
        expires_delta=timedelta(days=settings.REFRESH_TOKEN_EXPIRE_DAYS),
    )


def decode_token(token: str, expected_type: str = TOKEN_TYPE_ACCESS) -> Dict[str, Any]:
    """解析并校验 JWT。

    失败时抛出业务异常（401），错误信息对客户端友好但不泄露内部细节。
    """
    try:
        payload = jwt.decode(
            token,
            settings.JWT_SECRET,
            algorithms=[settings.JWT_ALGORITHM],
            options={"require": ["exp", "sub"]},
        )
    except jwt.ExpiredSignatureError as exc:
        raise AppException(ErrorCode.TOKEN_EXPIRED) from exc
    except jwt.PyJWTError as exc:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="Token 无效") from exc

    if payload.get("type") != expected_type:
        raise AppException(ErrorCode.INVALID_TOKEN_TYPE)

    sub = payload.get("sub")
    if sub is None:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="Token 缺少用户标识")
    return payload


def get_subject_id(payload: Dict[str, Any]) -> int:
    """从 payload 中取出用户 ID。"""
    try:
        return int(payload["sub"])
    except (KeyError, TypeError, ValueError) as exc:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="Token 用户标识非法") from exc


def build_token_pair(user_id: int) -> Dict[str, Any]:
    """一次性返回 access/refresh 及过期时间，客户端存本地即可。"""
    return {
        "tokenType": "Bearer",
        "accessToken": create_access_token(user_id),
        "refreshToken": create_refresh_token(user_id),
        "expiresIn": settings.ACCESS_TOKEN_EXPIRE_MINUTES * 60,
    }


def extract_bearer_token(authorization: Optional[str]) -> str:
    """从 ``Authorization: Bearer xxx`` 头中提取 token。"""
    if not authorization:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="缺少 Authorization 请求头")
    parts = authorization.split()
    if len(parts) != 2 or parts[0].lower() != "bearer":
        raise AppException(ErrorCode.UNAUTHORIZED, detail="Authorization 格式应为 Bearer <token>")
    return parts[1]
