"""认证相关请求/响应模型。"""

from typing import Optional

from pydantic import BaseModel, ConfigDict, EmailStr, Field, field_validator


class RegisterRequest(BaseModel):
    """注册请求。"""

    model_config = ConfigDict(json_schema_extra={
        "example": {
            "email": "demo@uconomy.app",
            "username": "木合",
            "password": "demo1234",
            "timezone": "Asia/Shanghai",
        }
    })

    email: EmailStr = Field(description="登录邮箱，全局唯一")
    username: str = Field(min_length=2, max_length=20, description="用户名")
    password: str = Field(min_length=8, max_length=64, description="密码，至少8位且包含字母和数字")
    nickname: Optional[str] = Field(default=None, max_length=20, description="昵称，默认同用户名")
    timezone: Optional[str] = Field(default=None, max_length=64, description="IANA 时区，默认 Asia/Shanghai")

    @field_validator("password")
    @classmethod
    def _check_password(cls, v: str) -> str:
        """密码强度：至少包含字母与数字，避免弱口令。"""
        has_letter = any(c.isalpha() for c in v)
        has_digit = any(c.isdigit() for c in v)
        if not (has_letter and has_digit):
            raise ValueError("密码需同时包含字母和数字")
        return v


class LoginRequest(BaseModel):
    """登录请求。"""

    email: EmailStr
    password: str = Field(min_length=1, max_length=64)


class RefreshRequest(BaseModel):
    """刷新 Token 请求。"""

    refresh_token: str = Field(description="注册/登录时返回的 refreshToken")


class TokenPair(BaseModel):
    """令牌对。"""

    tokenType: str = Field("Bearer", description="固定 Bearer")
    accessToken: str = Field(description="业务接口鉴权令牌")
    refreshToken: str = Field(description="用于换发 accessToken")
    expiresIn: int = Field(description="accessToken 有效期（秒）")


class AuthResponse(BaseModel):
    """注册/登录/刷新的统一返回结构。"""

    user: dict = Field(description="用户信息，同 GET /users/me")
    tokens: TokenPair
