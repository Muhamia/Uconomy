"""预算模型。"""

from typing import Optional

from pydantic import BaseModel, Field


class BudgetUpsertRequest(BaseModel):
    """设置/更新预算（同一 period + category 幂等覆盖）。"""

    period: str = Field(description="YYYY-MM")
    category_id: Optional[int] = Field(default=None, description="不传表示当月总预算")
    amount: float = Field(gt=0, le=1_000_000_000)


class BudgetOut(BaseModel):
    id: int
    period: str
    categoryId: Optional[int] = None
    categoryName: Optional[str] = None
    amount: float
    used: float = 0.0
    usageRatio: float = 0.0
    exceeded: bool = False
