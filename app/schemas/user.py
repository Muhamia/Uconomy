"""用户资料相关模型。"""

from typing import Optional

from pydantic import BaseModel, Field, field_validator


class UserOut(BaseModel):
    """用户公开信息（不含任何敏感字段）。"""

    id: int
    email: str
    username: str
    nickname: Optional[str] = None
    timezone: str
    reminderHour: int
    currency: str
    createdAt: str


class UpdateProfileRequest(BaseModel):
    """更新资料。所有字段可选，只更新传入项。"""

    nickname: Optional[str] = Field(default=None, max_length=20)
    timezone: Optional[str] = Field(default=None, max_length=64, description="IANA 时区，如 Asia/Shanghai")
    reminder_hour: Optional[int] = Field(default=None, ge=0, le=23, description="漏记提醒小时(0-23)")
    currency: Optional[str] = Field(default=None, max_length=8)

    @field_validator("timezone")
    @classmethod
    def _check_timezone(cls, v: Optional[str]) -> Optional[str]:
        """提前校验时区名，避免脏数据进入分析逻辑。"""
        if v is None:
            return v
        from zoneinfo import ZoneInfo

        try:
            ZoneInfo(v)
        except Exception as exc:  # noqa: BLE001
            raise ValueError("时区不存在，请传入 IANA 时区名，如 Asia/Shanghai") from exc
        return v


class ChangePasswordRequest(BaseModel):
    """修改密码。"""

    old_password: str = Field(min_length=1, max_length=64)
    new_password: str = Field(min_length=8, max_length=64)

    @field_validator("new_password")
    @classmethod
    def _check_new_password(cls, v: str) -> str:
        if not (any(c.isalpha() for c in v) and any(c.isdigit() for c in v)):
            raise ValueError("新密码需同时包含字母和数字")
        return v
