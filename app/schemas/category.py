"""分类相关模型。"""

from typing import List, Optional

from pydantic import BaseModel, Field


class CategoryOut(BaseModel):
    id: int
    name: str
    kind: str = Field(description="expense 支出 / income 收入")
    icon: Optional[str] = None
    color: Optional[str] = None
    keywords: List[str] = Field(default_factory=list)
    sortOrder: int = 0
    isSystem: bool = False


class CategoryCreate(BaseModel):
    name: str = Field(min_length=1, max_length=16)
    kind: str = Field(default="expense", pattern="^(expense|income)$")
    icon: Optional[str] = Field(default=None, max_length=32)
    color: Optional[str] = Field(default=None, max_length=16)
    keywords: List[str] = Field(default_factory=list, description="用于 AI 匹配的关键词")
    sort_order: int = Field(default=100)


class CategoryUpdate(BaseModel):
    name: Optional[str] = Field(default=None, min_length=1, max_length=16)
    icon: Optional[str] = Field(default=None, max_length=32)
    color: Optional[str] = Field(default=None, max_length=16)
    keywords: Optional[List[str]] = None
    sort_order: Optional[int] = None
