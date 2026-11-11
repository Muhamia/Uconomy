"""FastAPI 依赖注入（共享依赖）。

- ``get_db``：请求级数据库会话（来自 ``app.core.database``）；
- ``get_current_user``：Bearer Token -> User，所有业务接口的鉴权入口；
- ``parse_period`` / ``parse_anchor``：把查询参数里的字符串安全地转成统计口径。
"""

from __future__ import annotations

from datetime import date, datetime
from typing import Optional

from fastapi import Header
from fastapi import Depends
from sqlalchemy.orm import Session

from app.core.database import get_db
from app.core.exceptions import AppException, ErrorCode
from app.core.security import decode_token, extract_bearer_token, get_subject_id
from app.models.user import User

ALLOWED_PERIODS = ("day", "week", "month", "year")


def get_current_user(
    authorization: Optional[str] = Header(default=None, description="Bearer <accessToken>"),
    db: Session = Depends(get_db),
) -> User:
    """解析 Bearer Token 并返回当前用户；失败抛 401。"""
    token = extract_bearer_token(authorization)
    if not token:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="缺少 Authorization 头")

    payload = decode_token(token, expected_type="access")
    user = db.get(User, get_subject_id(payload))
    if user is None or user.deleted_at is not None or not user.is_active:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="用户不存在或已注销")
    return user


def parse_period(period: Optional[str], default: str = "month") -> str:
    """校验统计周期参数（day/week/month/year），非法值返回 400。"""
    if period is None or period == "":
        return default
    normalized = str(period).strip().lower()
    if normalized not in ALLOWED_PERIODS:
        raise AppException(ErrorCode.INVALID_PERIOD, detail=f"period 仅支持 {', '.join(ALLOWED_PERIODS)}")
    return normalized


def parse_anchor(value: Optional[str]) -> Optional[date]:
    """解析 ``date=2026-11-11`` / ``date=2026-11`` 形式的锚点日期。"""
    if not value:
        return None
    text = value.strip()
    for fmt, filler in (("%Y-%m-%d", None), ("%Y-%m", 1), ("%Y", 1)):
        try:
            if fmt == "%Y-%m-%d":
                return datetime.strptime(text, fmt).date()
            if fmt == "%Y-%m":
                return datetime.strptime(text, fmt).date().replace(day=1)
            return date(int(text), 1, 1)
        except ValueError:
            continue
    raise AppException(ErrorCode.INVALID_PERIOD, detail="date 格式应为 YYYY-MM-DD 或 YYYY-MM")
