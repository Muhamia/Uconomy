"""待归类通知模型（自动录入）。

Android 端通过 NotificationListenerService 读取支付类通知，批量上报到这里。
后端做三件事：
1. 从通知文本中提取金额、商户、时间；
2. **去重**（同一用户 + 内容哈希唯一），防止通知重复上报产生重复账；
3. 给出"建议分类"，等用户晚上确认归类后再生成正式账单。

状态机：pending（待归类） -> categorized（已归类，生成账单）/ ignored（已忽略）
"""

from datetime import datetime
from decimal import Decimal
from typing import Optional

from sqlalchemy import DateTime, ForeignKey, Index, Numeric, String, Text, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class PendingNotification(Base, TimestampMixin):
    __tablename__ = "pending_notifications"
    __table_args__ = (
        UniqueConstraint("user_id", "raw_hash", name="uq_pending_user_hash"),
        Index("ix_pending_user_status_time", "user_id", "status", "occurred_at"),
    )

    id: Mapped[int] = mapped_column(primary_key=True, autoincrement=True)
    user_id: Mapped[int] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )

    package_name: Mapped[Optional[str]] = mapped_column(
        String(128), comment="来源应用包名(如 com.tencent.mm)"
    )
    app_label: Mapped[Optional[str]] = mapped_column(String(64), comment="来源应用名称")
    title: Mapped[Optional[str]] = mapped_column(String(255), comment="通知标题")
    content: Mapped[Optional[str]] = mapped_column(Text, nullable=False, comment="通知正文")

    amount: Mapped[Decimal] = mapped_column(Numeric(12, 2), nullable=False, comment="识别到的金额")
    merchant: Mapped[Optional[str]] = mapped_column(String(64), comment="识别到的商户")
    occurred_at: Mapped[datetime] = mapped_column(
        DateTime, nullable=False, comment="通知时间(UTC)，默认取上报时间"
    )

    status: Mapped[str] = mapped_column(
        String(16), default="pending", nullable=False, comment="pending/categorized/ignored"
    )
    suggested_category_id: Mapped[Optional[int]] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), comment="建议分类"
    )
    category_id: Mapped[Optional[int]] = mapped_column(
        ForeignKey("categories.id", ondelete="SET NULL"), comment="用户确认后的分类"
    )
    transaction_id: Mapped[Optional[int]] = mapped_column(
        ForeignKey("transactions.id", ondelete="SET NULL"), comment="生成的账单 ID"
    )
    confidence: Mapped[Optional[float]] = mapped_column(comment="解析置信度 0~1")
    parse_reason: Mapped[Optional[str]] = mapped_column(String(128), comment="解析依据说明")

    raw_hash: Mapped[str] = mapped_column(
        String(64), nullable=False, comment="内容哈希，用于去重"
    )

    def __repr__(self) -> str:  # pragma: no cover
        return f"<PendingNotification id={self.id} amount={self.amount} status={self.status}>"
