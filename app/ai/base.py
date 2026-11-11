"""AI 层公共数据结构。

用轻量的 dataclass 在规则引擎/大模型编排/服务层之间传递数据，
避免直接把 ORM 对象传进纯函数（便于单元测试和替换实现）。
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, List


@dataclass(frozen=True)
class CategoryOption:
    """分类候选（规则匹配与大模型提示词共用）。"""

    id: int | None
    name: str
    kind: str = "expense"
    keywords: tuple[str, ...] = ()


@dataclass
class ParseOutcome:
    """一次文本解析的结果。

    items 中每一项都是一个"候选账单"字典，字段：
        type / amount / original_amount / category_id / category_name /
        occurred_at(ISO 字符串) / merchant / note / confidence / meta
    """

    items: List[dict[str, Any]] = field(default_factory=list)
    warnings: List[str] = field(default_factory=list)
    engine: str = "rule"

    @property
    def ok(self) -> bool:
        return bool(self.items)
