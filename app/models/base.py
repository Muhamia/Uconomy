"""模型基类与通用字段。"""

from datetime import datetime, timezone

from sqlalchemy import DateTime
from sqlalchemy.orm import Mapped, mapped_column


def now_utc() -> datetime:
    """当前 UTC 时间（naive），全库统一使用该函数生成时间戳。"""
    return datetime.now(timezone.utc).replace(tzinfo=None)


class TimestampMixin:
    """审计字段：创建时间 / 更新时间。

    所有表都必须带这两个字段，方便排查数据问题与做增量同步。
    """

    created_at: Mapped[datetime] = mapped_column(
        DateTime, default=now_utc, nullable=False, comment="创建时间(UTC)"
    )
    updated_at: Mapped[datetime] = mapped_column(
        DateTime, default=now_utc, onupdate=now_utc, nullable=False, comment="更新时间(UTC)"
    )
