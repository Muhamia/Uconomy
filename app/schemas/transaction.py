"""账单相关模型。"""

from datetime import datetime
from typing import Any, Dict, Optional

from pydantic import BaseModel, ConfigDict, Field


class TransactionCreate(BaseModel):
    """手动录入一条账单。"""

    model_config = ConfigDict(json_schema_extra={
        "example": {
            "type": "expense",
            "amount": 134.0,
            "category_id": 1,
            "occurred_at": "2026-11-10T12:30:00+08:00",
            "merchant": "老王烧烤",
            "note": "聚餐AA",
        }
    })

    type: str = Field(default="expense", pattern="^(expense|income)$", description="expense/income")
    amount: float = Field(gt=0, le=1_000_000_000, description="金额(元)，最多两位小数")
    category_id: Optional[int] = Field(default=None, description="分类 ID，不传则归入'其他'")
    occurred_at: Optional[datetime] = Field(
        default=None, description="消费时间(ISO8601，带时区最佳)；不传则取当前时间"
    )
    merchant: Optional[str] = Field(default=None, max_length=64)
    note: Optional[str] = Field(default=None, max_length=255)
    currency: Optional[str] = Field(default=None, max_length=8)
    original_amount: Optional[float] = Field(default=None, ge=0, description="拆分前原始金额")
    meta: Optional[Dict[str, Any]] = Field(default=None, description="扩展信息")


class TransactionUpdate(BaseModel):
    """部分更新账单，只更新传入字段。"""

    type: Optional[str] = Field(default=None, pattern="^(expense|income)$")
    amount: Optional[float] = Field(default=None, gt=0, le=1_000_000_000)
    category_id: Optional[int] = None
    occurred_at: Optional[datetime] = None
    merchant: Optional[str] = Field(default=None, max_length=64)
    note: Optional[str] = Field(default=None, max_length=255)


class TransactionOut(BaseModel):
    """账单输出结构。"""

    id: int
    type: str
    amount: float
    originalAmount: Optional[float] = None
    currency: str
    categoryId: Optional[int] = None
    categoryName: Optional[str] = None
    merchant: Optional[str] = None
    note: Optional[str] = None
    occurredAt: str
    source: str
    createdAt: str
