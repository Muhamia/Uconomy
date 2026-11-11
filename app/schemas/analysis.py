"""分析模块输出结构。

这些模型主要用于 OpenAPI 文档说明返回结构（服务层直接返回 dict，
FastAPI 会做 JSON 序列化），字段命名保持 camelCase 方便 Android 直接反序列化。
"""

from typing import List, Optional

from pydantic import BaseModel, Field


class CategoryStat(BaseModel):
    categoryId: Optional[int] = None
    categoryName: str
    amount: float = Field(description="该分类支出合计")
    count: int = Field(description="笔数")
    ratio: float = Field(description="占总支出的比例 0~1")
    avgAmount: float = Field(description="笔均金额")


class PeriodComparison(BaseModel):
    period: str
    label: str
    expense: float
    income: float
    net: float
    prevExpense: float
    expenseChange: float = Field(description="支出变化额（正数表示增加）")
    expenseChangeRatio: float = Field(description="支出变化比例，0.12 表示 +12%")


class BudgetStatus(BaseModel):
    totalBudget: Optional[float] = None
    used: float = 0.0
    usageRatio: float = 0.0
    exceeded: bool = False
    remaining: Optional[float] = None


class AnalysisSummary(BaseModel):
    period: str
    label: str
    start: str
    end: str
    totalExpense: float
    totalIncome: float
    net: float
    transactionCount: int
    avgDailyExpense: float
    maxExpense: Optional[float] = None
    byCategory: List[CategoryStat] = Field(default_factory=list)
    comparison: PeriodComparison
    budget: BudgetStatus
    narrative: str = Field(description="AI 生成的自然语言总结（规则引擎也会生成模板话术）")
    engine: str = Field(description="llm / rule")


class AttributionDriver(BaseModel):
    type: str = Field(description="category 分类变化 / frequency 频次变化 / large 大额消费")
    title: str
    detail: str
    impactAmount: float = Field(default=0.0, description="对超支的贡献金额")


class AttributionResult(BaseModel):
    period: str
    label: str
    totalExpense: float
    prevExpense: float
    changeAmount: float
    changeRatio: float
    drivers: List[AttributionDriver] = Field(default_factory=list)
    narrative: str
    engine: str


class TrendPoint(BaseModel):
    label: str
    period: str
    expense: float
    income: float
