"""用户接口：个人资料、改密、注销、推送 Token 预留位。"""

from __future__ import annotations

from typing import Optional

from fastapi import APIRouter, Depends, status
from pydantic import BaseModel, Field
from sqlalchemy.orm import Session

from app.api.deps import get_current_user
from app.core.database import get_db
from app.core.response import ok
from app.models.user import User
from app.schemas.common import ApiResponse
from app.schemas.user import ChangePasswordRequest, UpdateProfileRequest, UserOut
from app.services import auth_service
from app.services.serializers import user_out

router = APIRouter(prefix="/users", tags=["用户"])


class DeviceTokenRequest(BaseModel):
    """Android 端注册推送 Token（为后续 FCM/厂商通道预留）。"""

    token: str = Field(min_length=8, max_length=512)
    platform: Optional[str] = Field(default="android", max_length=32)


@router.get("/me", response_model=ApiResponse[UserOut], summary="获取当前用户资料")
def get_me(user: User = Depends(get_current_user)) -> dict:
    return ok(user_out(user))


@router.patch("/me", response_model=ApiResponse[UserOut], summary="更新资料（昵称/时区/提醒时间/币种）")
def update_me(
    payload: UpdateProfileRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    updated = auth_service.update_profile(db, user, payload)
    return ok(user_out(updated), message="资料已更新")


@router.post("/me/password", response_model=ApiResponse[None], summary="修改密码")
def change_password(
    payload: ChangePasswordRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    auth_service.change_password(db, user, payload.old_password, payload.new_password)
    return ok(None, message="密码已修改，请重新登录")


@router.post("/me/device-token", response_model=ApiResponse[None], summary="登记推送 Token（预留）")
def upsert_device_token(
    payload: DeviceTokenRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    user.device_token = payload.token
    db.commit()
    return ok(None, message="已登记推送 Token")


@router.delete(
    "/me",
    response_model=ApiResponse[None],
    status_code=status.HTTP_200_OK,
    summary="注销账号（软删除，数据保留 30 天）",
)
def delete_me(user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> dict:
    auth_service.soft_delete(db, user)
    return ok(None, message="账号已注销")
