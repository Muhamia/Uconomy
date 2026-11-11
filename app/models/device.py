"""设备推送标识（预留）。

当前版本没有接入 FCM / 厂商推送，仅提供接口把设备标识存下来。
后续接推送时，直接读取本表发送提醒，不需要改动客户端协议。
"""

from typing import Optional

from sqlalchemy import String, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class DeviceToken(Base, TimestampMixin):
    __tablename__ = "device_tokens"
    __table_args__ = (UniqueConstraint("token", name="uq_device_token"),)

    id: Mapped[int] = mapped_column(primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(nullable=False, index=True)
    token: Mapped[str] = mapped_column(String(255), nullable=False, comment="推送/设备标识")
    platform: Mapped[str] = mapped_column(String(16), default="android", nullable=False)
    app_version: Mapped[Optional[str]] = mapped_column(String(32))
