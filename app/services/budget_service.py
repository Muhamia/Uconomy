"""预算服务。

预算维度：``period（YYYY-MM） + category_id``，``category_id`` 为 NULL 表示总预算。
查询预算时会实时计算已用金额与使用率，客户端可直接渲染进度条。
"""

from __future__ import annotations

from decimal import Decimal
from typing import Any, Dict, List, Optional

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.core.exceptions import AppException, ErrorCode
from app.core.timeutil import get_tz, local_now, parse_period_value, period_bounds
from app.models.budget import Budget
from app.models.category import Category
from app.services import category_service, transaction_service
from app.services.serializers import budget_out


def _period_bounds_by_key(period: str, tz_name: Optional[str]):
    """把 ``YYYY-MM`` 转成 UTC 区间。"""
    year, month = int(period[:4]), int(period[5:7])
    from datetime import date

    return period_bounds("month", date(year, month, 1), get_tz(tz_name))


def used_amount(db: Session, user_id: int, period: str, category_id: Optional[int], tz_name: Optional[str]) -> float:
    """计算该预算周期内已使用金额。"""
    start, end = _period_bounds_by_key(period, tz_name)
    if category_id is None:
        total = transaction_service.sum_amount(db, user_id, start, end, "expense")
        return float(total)
    rows = transaction_service.group_by_category(db, user_id, start, end, "expense")
    for cid, amount, _count in rows:
        if cid == category_id:
            return float(amount)
    return 0.0


def list_budgets(db: Session, user: Any, period: Optional[str]) -> List[Dict[str, Any]]:
    """列出某月全部预算（含使用率）。``period`` 为空时取用户本地时间的当前月。"""
    period = parse_period_value(period) or parse_period_value(
        local_now(get_tz(user.timezone)).strftime("%Y-%m")
    )
    rows = db.execute(
        select(Budget).where(Budget.user_id == user.id, Budget.period == period).order_by(Budget.id)
    ).scalars().all()

    names = category_service.name_map(db, user.id)
    result: List[Dict[str, Any]] = []
    for budget in rows:
        used = used_amount(db, user.id, period, budget.category_id, user.timezone)
        result.append(budget_out(budget, names.get(budget.category_id), used))
    return result


def upsert_budget(db: Session, user: Any, period: str, category_id: Optional[int], amount: float) -> Dict[str, Any]:
    """设置/更新预算：同维度幂等覆盖，避免重复设置产生多条记录。"""
    period = parse_period_value(period)
    if category_id is not None:
        category_service.get_category(db, user.id, category_id)  # 归属校验

    stmt = select(Budget).where(
        Budget.user_id == user.id,
        Budget.period == period,
        Budget.category_id.is_(None) if category_id is None else Budget.category_id == category_id,
    )
    budget = db.execute(stmt).scalars().first()

    from app.ai.rules import q2

    if budget is None:
        budget = Budget(user_id=user.id, period=period, category_id=category_id, amount=q2(amount))
        db.add(budget)
    else:
        budget.amount = q2(amount)
    db.commit()
    db.refresh(budget)

    names = category_service.name_map(db, user.id)
    used = used_amount(db, user.id, period, budget.category_id, user.timezone)
    return budget_out(budget, names.get(budget.category_id), used)


def get_total_budget(db: Session, user_id: int, period: str) -> Optional[Budget]:
    return db.execute(
        select(Budget).where(
            Budget.user_id == user_id,
            Budget.period == period,
            Budget.category_id.is_(None),
        )
    ).scalars().first()


def total_budget_status(db: Session, user: Any, period: str, used: float) -> Dict[str, Any]:
    """总预算状态（供分析接口内嵌返回）。"""
    budget = get_total_budget(db, user.id, period)
    if budget is None:
        return {"totalBudget": None, "used": round(used, 2), "usageRatio": 0.0, "exceeded": False, "remaining": None}
    limit = float(budget.amount)
    ratio = round(used / limit, 4) if limit > 0 else 0.0
    return {
        "totalBudget": round(limit, 2),
        "used": round(used, 2),
        "usageRatio": ratio,
        "exceeded": used > limit,
        "remaining": round(max(limit - used, 0.0), 2),
    }


def delete_budget(db: Session, user_id: int, budget_id: int) -> None:
    budget = db.get(Budget, budget_id)
    if budget is None or budget.user_id != user_id:
        raise AppException(ErrorCode.BUDGET_NOT_FOUND)
    db.delete(budget)
    db.commit()
