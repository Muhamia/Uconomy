"""用户模型。"""

from datetime import datetime
from typing import Optional

from sqlalchemy import Boolean, DateTime, Integer, String
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class User(Base, TimestampMixin):
    """用户表。

    - ``password_hash`` 只存 scrypt 哈希，绝不存明文；
    - ``timezone`` 决定"本月/本周"的边界计算口径；
    - ``reminder_hour`` 是漏记提醒的触发小时（本地时区）。
    """

    __tablename__ = "users"

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    email: Mapped[str] = mapped_column(
        String(255), unique=True, index=True, nullable=False, comment="登录邮箱"
    )
    username: Mapped[str] = mapped_column(String(50), nullable=False, comment="用户名")
    nickname: Mapped[Optional[str]] = mapped_column(String(50), comment="昵称")
    password_hash: Mapped[str] = mapped_column(String(255), nullable=False, comment="密码哈希")
    timezone: Mapped[str] = mapped_column(
        String(64), default="Asia/Shanghai", nullable=False, comment="用户时区"
    )
    reminder_hour: Mapped[int] = mapped_column(
        Integer, default=21, nullable=False, comment="漏记提醒小时(0-23)"
    )
    currency: Mapped[str] = mapped_column(
        String(8), default="CNY", nullable=False, comment="默认币种"
    )
    is_active: Mapped[bool] = mapped_column(
        Boolean, default=True, nullable=False, comment="是否启用"
    )
    pushed_at: Mapped[Optional[datetime]] = mapped_column(
        DateTime, comment="预留：最近一次推送时间"
    )
    device_token: Mapped[Optional[str]] = mapped_column(
        String(255), comment="预留：Android 推送设备标识"
    )
    deleted_at: Mapped[Optional[datetime]] = mapped_column(DateTime, comment="软删除时间")

    def __repr__(self) -> str:  # pragma: no cover
        return f"<User id={self.id} email={self.email}>"
