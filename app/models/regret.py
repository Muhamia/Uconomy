"""后悔度调查模型。

产品逻辑：消费发生 N 天（默认 7 天）后，问用户"这笔钱花得后悔吗"，0~4 分。
调查结果会反向用于：
- 下次购买同类商品时给出提醒（``/proactive/purchase-hint``）；
- 月报 / 省钱建议中标注"高后悔分类"。

一条账单只生成一次调查（``transaction_id`` 唯一）。
"""

from datetime import datetime
from typing import Optional

from sqlalchemy import DateTime, ForeignKey, Index, Integer, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class RegretSurvey(Base, TimestampMixin):
    __tablename__ = "regret_surveys"
    __table_args__ = (
        UniqueConstraint("transaction_id", name="uq_survey_transaction"),
        Index("ix_survey_user_answered", "user_id", "answered_at"),
    )

    id: Mapped[int] = mapped_column(primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    transaction_id: Mapped[int] = mapped_column(
        ForeignKey("transactions.id", ondelete="CASCADE"), nullable=False
    )

    due_at: Mapped[datetime] = mapped_column(DateTime, nullable=False, comment="应调查时间(UTC)")
    asked_at: Mapped[Optional[datetime]] = mapped_column(DateTime, comment="首次推送时间")
    answered_at: Mapped[Optional[datetime]] = mapped_column(DateTime, comment="回答时间")
    level: Mapped[Optional[int]] = mapped_column(
        Integer, comment="后悔程度 0=不后悔 1=轻微 2=一般 3=后悔 4=非常后悔"
    )
    note: Mapped[Optional[str]] = mapped_column(Text, comment="用户补充说明")
    source: Mapped[str] = mapped_column(
        String(16), default="auto", nullable=False, comment="auto 定时生成 / manual 手动生成"
    )

    @property
    def answered(self) -> bool:
        return self.level is not None

    def __repr__(self) -> str:  # pragma: no cover
        return f"<RegretSurvey id={self.id} tx={self.transaction_id} level={self.level}>"
