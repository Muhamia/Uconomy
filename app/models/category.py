"""分类模型。

分类分为两类：
- **系统内置分类**（``user_id`` 为 NULL）：注册时为用户复制一份，作为初始数据；
- **用户自定义分类**：``user_id`` 指向所属用户。

``keywords`` 是 JSON 数组，供规则引擎做关键词匹配（如餐饮 -> 外卖/奶茶/火锅），
换成大模型后该字段依然可作为提示词里的候选分类说明。
"""

from datetime import datetime
from typing import Any, List, Optional

from sqlalchemy import JSON, Boolean, DateTime, ForeignKey, Integer, String, UniqueConstraint
from sqlalchemy.orm import Mapped, mapped_column

from app.core.database import Base
from app.models.base import TimestampMixin


class Category(Base, TimestampMixin):
    __tablename__ = "categories"
    __table_args__ = (
        UniqueConstraint("user_id", "name", "kind", name="uq_category_user_name_kind"),
    )

    id: Mapped[int] = mapped_column(Integer, primary_key=True, autoincrement=True)
    user_id: Mapped[Optional[int]] = mapped_column(
        ForeignKey("users.id", ondelete="CASCADE"), index=True, comment="NULL 表示系统内置"
    )
    name: Mapped[str] = mapped_column(String(32), nullable=False, comment="分类名")
    kind: Mapped[str] = mapped_column(
        String(16), default="expense", nullable=False, comment="expense 支出 / income 收入"
    )
    icon: Mapped[Optional[str]] = mapped_column(String(32), comment="图标标识(客户端映射)")
    color: Mapped[Optional[str]] = mapped_column(String(16), comment="颜色 #RRGGBB")
    keywords: Mapped[List[str]] = mapped_column(
        JSON, default=list, nullable=False, comment="规则匹配关键词"
    )
    sort_order: Mapped[int] = mapped_column(Integer, default=0, nullable=False, comment="排序")
    is_system: Mapped[bool] = mapped_column(
        Boolean, default=False, nullable=False, comment="是否系统内置"
    )
    deleted_at: Mapped[Optional[datetime]] = mapped_column(DateTime, comment="软删除时间")

    def keyword_list(self) -> List[str]:
        """防御性读取关键词（历史数据可能是 None 或非列表）。"""
        value: Any = self.keywords
        if isinstance(value, list):
            return [str(k) for k in value if str(k).strip()]
        return []

    def __repr__(self) -> str:  # pragma: no cover
        return f"<Category id={self.id} name={self.name} kind={self.kind}>"
