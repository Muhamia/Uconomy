"""预算模型。

预算按"月 + 分类"维度设置：
- ``category_id`` 为 NULL 表示当月总预算；
- ``period`` 使用 ``YYYY-MM`` 字符串，方便按月查询与聚合。

超支分析（归因、省钱建议）都会读取本表数据。
"""

from decimal import Decimal
from typing import Optional

from sqlalchemy import Index, Numeric, String
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class Budget(Base, TimestampMixin):
    __tablename__ = "budgets"
    __table_args__ = (Index("ix_budget_user_period", "user_id", "period"),)

    id: Mapped[int] = mapped_column(primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(nullable=False, index=True)
    category_id: Mapped[Optional[int]] = mapped_column(comment="NULL 表示总预算")
    period: Mapped[str] = mapped_column(String(7), nullable=False, comment="YYYY-MM")
    amount: Mapped[Decimal] = mapped_column(Numeric(12, 2), nullable=False, comment="预算金额(元)")

    def __repr__(self) -> str:  # pragma: no cover
        return f"<Budget id={self.id} period={self.period} amount={self.amount}>"
