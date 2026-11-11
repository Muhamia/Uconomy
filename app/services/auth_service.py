"""认证与账号服务。"""

from __future__ import annotations

from typing import Any, Dict, Tuple

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.exceptions import AppException, ErrorCode
from app.core.security import (
    build_token_pair,
    decode_token,
    get_subject_id,
    hash_password,
    verify_password,
    TOKEN_TYPE_REFRESH,
)
from app.models.base import now_utc
from app.models.user import User
from app.services import category_service


def _get_by_email(db: Session, email: str) -> User | None:
    """按邮箱查用户（大小写不敏感）。"""
    return db.execute(
        select(User).where(User.email == email.lower().strip(), User.deleted_at.is_(None))
    ).scalars().first()


def register(db: Session, payload: Any) -> Tuple[User, Dict[str, Any]]:
    """注册：创建用户 + 初始化默认分类 + 签发令牌。"""
    email = str(payload.email).lower().strip()
    if _get_by_email(db, email) is not None:
        raise AppException(ErrorCode.EMAIL_EXISTS)

    user = User(
        email=email,
        username=payload.username.strip(),
        nickname=(payload.nickname or payload.username).strip(),
        password_hash=hash_password(payload.password),
        timezone=payload.timezone or "Asia/Shanghai",
        reminder_hour=21,
        currency="CNY",
        is_active=True,
    )
    db.add(user)
    db.flush()  # 先拿到 user.id，再初始化分类

    category_service.seed_default_categories(db, user.id)
    db.commit()
    db.refresh(user)
    return user, build_token_pair(user.id)


def authenticate(db: Session, email: str, password: str) -> User:
    """登录校验。

    注意：邮箱不存在与密码错误返回同一错误码，避免账号枚举。
    """
    user = _get_by_email(db, email)
    if user is None or not verify_password(password, user.password_hash):
        raise AppException(ErrorCode.INVALID_CREDENTIALS)
    if not user.is_active:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="账号已被禁用")
    return user


def refresh(db: Session, refresh_token: str) -> Dict[str, Any]:
    """用 refresh token 换发新的令牌对（不轮换 refresh，保持客户端实现简单）。"""
    payload = decode_token(refresh_token, expected_type=TOKEN_TYPE_REFRESH)
    user_id = get_subject_id(payload)
    user = db.get(User, user_id)
    if user is None or not user.is_active or user.deleted_at is not None:
        raise AppException(ErrorCode.UNAUTHORIZED, detail="用户不存在或已禁用")
    return build_token_pair(user.id)


def update_profile(db: Session, user: User, payload: Any) -> User:
    """更新个人资料。"""
    data = payload.model_dump(exclude_unset=True)
    for key in ("nickname", "timezone", "reminder_hour", "currency"):
        if key in data and data[key] is not None:
            setattr(user, key, data[key])
    db.commit()
    db.refresh(user)
    return user


def change_password(db: Session, user: User, old_password: str, new_password: str) -> None:
    """修改密码（校验旧密码 + 新密码强度由 schema 保证）。"""
    if not verify_password(old_password, user.password_hash):
        raise AppException(ErrorCode.PASSWORD_MISMATCH)
    user.password_hash = hash_password(new_password)
    db.commit()


def soft_delete(db: Session, user: User) -> None:
    """注销账号（软删除，保留数据用于恢复与合规审计）。"""
    user.deleted_at = now_utc()
    user.is_active = False
    db.commit()
