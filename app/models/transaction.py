"""账单（交易）模型。"""

from datetime import datetime
from decimal import Decimal
from typing import Any, Optional

from sqlalchemy import (
    JSON,
    Boolean,
    DateTime,
    ForeignKey,
    Index,
    Integer,
    Numeric,
    String,
    Text,
    UniqueConstraint,
)
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class Transaction(Base, TimestampMixin):
    """一条账单。

    金额使用 ``Numeric(12, 2)`` 存储，避免浮点误差（钱不能有精度问题）。

    来源 ``source``：
        - ``manual``  手动录入
        - ``ai``      自然语言 AI 解析后确认
        - ``auto``    通知自动录入

    ``original_amount`` 记录拆分前的原始金额（AA 场景：268 元两人 AA -> amount=134, original=268）。
    """

    __tablename__ = "transactions"
    __table_args__ = (
        Index("ix_tx_user_occurred", "user_id", "occurred_at"),
        Index("ix_tx_user_category", "user_id", "category_id"),
        UniqueConstraint("user_id", "external_id", name="uq_tx_user_external"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )
    category_id: Mapped[Optional[int]] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), index=True
    )

    type: Mapped[str] = mapped_column(
        String(16), default="expense", nullable=False, comment="expense 支出 / income 收入"
    )
    amount: Mapped[Decimal] = mapped_column(
        Numeric(12, 2), nullable=False, comment="金额(元)，AA 后为用户实际承担额"
    )
    original_amount: Mapped[Optional[Decimal]] = mapped_column(
        Numeric(12, 2), comment="拆分前原始金额"
    )
    currency: Mapped[str] = mapped_column(String(8), default="CNY", nullable=False)

    merchant: Mapped[Optional[str]] = mapped_column(String(64), comment="商户/对方")
    note: Mapped[Optional[str]] = mapped_column(String(255), comment="备注")
    occurred_at: Mapped[datetime] = mapped_column(
        DateTime, nullable=False, index=True, comment="消费发生时间(UTC)"
    )

    source: Mapped[str] = mapped_column(
        String(24), default="manual", nullable=False, comment="manual/ai/auto"
    )
    raw_text: Mapped[Optional[str]] = mapped_column(Text, comment="原始自然语言或通知内容")
    external_id: Mapped[Optional[str]] = mapped_column(
        String(64), comment="外部唯一标识(通知去重用)"
    )
    meta: Mapped[Optional[dict[str, Any]]] = mapped_column(JSON, comment="扩展信息(AA人数/置信度等)")

    is_deleted: Mapped[bool] = mapped_column(
        Boolean, default=False, nullable=False, comment="软删除标记"
    )
    deleted_at: Mapped[Optional[datetime]] = mapped_column(DateTime)

    def __repr__(self) -> str:  # pragma: no cover
        return f"<Transaction id={self.id} amount={self.amount} type={self.type}>"
