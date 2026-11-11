"""AI 解析预览模型。

自然语言记账是"两步式"交互，防止 AI 误判直接写库：

    POST /ai/parse  ->  返回 preview（不会写入账单）
    POST /ai/previews/{id}/confirm  ->  用户确认后才落库

预览有 TTL（默认 30 分钟），过期后不可再确认；确认后状态置为 confirmed，避免重复提交。
"""

from datetime import datetime
from typing import Any, List, Optional

from sqlalchemy import JSON, DateTime, ForeignKey, Index, String, Text
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class ParsePreview(Base, TimestampMixin):
    __tablename__ = "parse_previews"
    __table_args__ = (Index("ix_preview_user_status", "user_id", "status"),)

    # 使用 UUID 字符串作为主键，避免客户端遍历自增 ID 猜测他人预览
    id: Mapped[str] = mapped_column(String(36), primary_key=True)
    user_id: Mapped[int] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), nullable=False, index=True
    )

    raw_text: Mapped[str] = mapped_column(Text, nullable=False, comment="用户原始输入")
    engine: Mapped[str] = mapped_column(
        String(16), default="rule", nullable=False, comment="llm / rule"
    )
    items: Mapped[List[Any]] = mapped_column(JSON, default=list, nullable=False, comment="解析出的候选账单")
    warnings: Mapped[List[Any]] = mapped_column(JSON, default=list, nullable=False, comment="提示信息")

    status: Mapped[str] = mapped_column(
        String(16), default="pending", nullable=False, comment="pending/confirmed/cancelled/expired"
    )
    expires_at: Mapped[datetime] = mapped_column(DateTime, nullable=False, comment="过期时间(UTC)")
    confirmed_at: Mapped[Optional[datetime]] = mapped_column(DateTime)
    transaction_ids: Mapped[Optional[List[Any]]] = mapped_column(
        JSON, comment="确认后生成的账单 ID 列表"
    )

    def __repr__(self) -> str:  # pragma: no cover
        return f"<ParsePreview id={self.id} status={self.status} engine={self.engine}>"
