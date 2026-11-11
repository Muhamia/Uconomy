"""AI 解析（自然语言记账）相关模型。"""

from datetime import datetime
from typing import List, Optional

from pydantic import BaseModel, ConfigDict, Field


class ParseTextRequest(BaseModel):
    """自然语言记账解析请求。"""

    model_config = ConfigDict(json_schema_extra={
        "example": {"text": "昨天跟老王吃饭268,AA"}
    })

    text: str = Field(min_length=1, max_length=500, description="自然语言描述，如：昨天跟老王吃饭268,AA")
    default_type: str = Field(
        default="expense", pattern="^(expense|income)$", description="未识别到收入意图时的默认类型"
    )
    timezone: Optional[str] = Field(default=None, description="解析相对日期(昨天/上周)所用的时区")


class PreviewItemInput(BaseModel):
    """用户在确认页可修改的单条候选账单。"""

    category_id: Optional[int] = Field(default=None, description="用户改选的分类；不传则用 AI 结果")
    type: str = Field(default="expense", pattern="^(expense|income)$")
    amount: float = Field(gt=0, le=1_000_000_000)
    original_amount: Optional[float] = Field(default=None, ge=0)
    occurred_at: Optional[datetime] = None
    merchant: Optional[str] = Field(default=None, max_length=64)
    note: Optional[str] = Field(default=None, max_length=255)


class ConfirmPreviewRequest(BaseModel):
    """确认预览。``items`` 为空表示完全按 AI 结果落库。"""

    items: Optional[List[PreviewItemInput]] = Field(
        default=None, description="用户修改后的条目；不传/为空则使用预览中的原始结果"
    )


class ParsePreviewOut(BaseModel):
    """解析预览输出。"""

    previewId: str
    engine: str = Field(description="llm 大模型 / rule 规则引擎")
    rawText: str
    status: str
    items: List[dict]
    warnings: List[str] = Field(default_factory=list)
    expiresAt: str
