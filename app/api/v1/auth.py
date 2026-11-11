"""认证接口：注册、登录、刷新 Token。"""

from __future__ import annotations

from fastapi import APIRouter, Depends, status
from sqlalchemy.orm import Session

from app.core.database import get_db
from app.core.response import ok
from app.core.security import build_token_pair
from app.schemas.auth import AuthResponse, LoginRequest, RefreshRequest, RegisterRequest, TokenPair
from app.schemas.common import ApiResponse
from app.services import auth_service
from app.services.serializers import user_out

router = APIRouter(prefix="/auth", tags=["认证"])


@router.post(
    "/register",
    response_model=ApiResponse[AuthResponse],
    status_code=status.HTTP_201_CREATED,
    summary="注册（成功后直接返回 Token，并自动创建默认分类）",
)
def register(payload: RegisterRequest, db: Session = Depends(get_db)) -> dict:
    user, tokens = auth_service.register(db, payload)
    return ok(
        AuthResponse(user=user_out(user), tokens=TokenPair(**tokens)),
        message="注册成功",
        code=status.HTTP_201_CREATED,
    )


@router.post(
    "/login",
    response_model=ApiResponse[AuthResponse],
    summary="登录",
    responses={401: {"description": "邮箱或密码错误"}},
)
def login(payload: LoginRequest, db: Session = Depends(get_db)) -> dict:
    user = auth_service.authenticate(db, payload.email, payload.password)
    tokens = build_token_pair(user.id)
    return ok(AuthResponse(user=user_out(user), tokens=TokenPair(**tokens)), message="登录成功")


@router.post(
    "/refresh",
    response_model=ApiResponse[TokenPair],
    summary="用 refreshToken 换取新的 accessToken",
    responses={401: {"description": "refreshToken 无效或已过期"}},
)
def refresh(payload: RefreshRequest, db: Session = Depends(get_db)) -> dict:
    tokens = auth_service.refresh(db, payload.refresh_token)
    return ok(TokenPair(**tokens), message="刷新成功")


@router.post("/logout", response_model=ApiResponse[None], summary="登出（客户端丢弃本地 Token 即可）")
def logout() -> dict:
    return ok(None, message="已登出")
