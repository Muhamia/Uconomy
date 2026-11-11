"""主动提醒模块模型（后悔度调查 / 漏记提醒 / 省钱建议）。"""

from typing import List, Optional

from pydantic import BaseModel, Field


class AnswerSurveyRequest(BaseModel):
    """回答后悔度调查。"""

    level: int = Field(ge=0, le=4, description="0=不后悔 1=轻微 2=一般 3=后悔 4=非常后悔")
    note: Optional[str] = Field(default=None, max_length=200, description="后悔/不后悔的原因")


class RegretSurveyOut(BaseModel):
    id: int
    transactionId: int
    amount: float
    categoryId: Optional[int] = None
    categoryName: Optional[str] = None
    merchant: Optional[str] = None
    occurredAt: str
    dueAt: str
    answered: bool
    level: Optional[int] = None
    note: Optional[str] = None


class PurchaseHint(BaseModel):
    """购买前的"后悔预警"。"""

    warn: bool = Field(description="是否建议提醒用户")
    level: str = Field(description="none / low / medium / high")
    message: str
    samples: int = Field(description="参考的历史样本数")
    avgRegret: Optional[float] = None
    regretRate: Optional[float] = Field(default=None, description="后悔比例(level>=3 的占比)")
    categoryId: Optional[int] = None
    merchant: Optional[str] = None


class SavingTip(BaseModel):
    """一条省钱建议。"""

    type: str = Field(description="large_amount / high_frequency / subscription / regret / budget")
    title: str
    detail: str
    severity: str = Field(default="info", description="info / warning / critical")
    savingEstimate: Optional[float] = Field(default=None, description="预计可节省的月金额")
    categoryId: Optional[int] = None


class DailyReminder(BaseModel):
    """一条漏记提醒。"""

    categoryId: Optional[int] = None
    categoryName: str
    message: str
    expectedCount: float = Field(description="历史同类消费日均笔数")
    actualCount: int = Field(description="今天已记录笔数")


class DailyCheckResult(BaseModel):
    date: str
    checkedAt: str
    reminders: List[DailyReminder] = Field(default_factory=list)
    summary: str
