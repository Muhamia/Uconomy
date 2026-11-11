"""分析服务：周期总结、环比、结构分析、归因、趋势。

计算口径（重要）：
- 时间边界按**用户时区**计算（"本月"是用户本地时间的本月）；
- 统计只算未删除的账单；
- 金额 Decimal -> float 输出，保留两位小数；
- 归因不是"猜"：先做精确的差值计算，再让大模型把结论翻译成人话。
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from typing import Any, Dict, List, Optional

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.ai.engine import get_ai_engine
from app.core.timeutil import (
    days_in_period,
    get_tz,
    iso_utc,
    period_bounds,
    period_label,
    previous_period_bounds,
)
from app.models.transaction import Transaction
from app.services import budget_service, category_service, transaction_service

# ============================================================ 工具
def _shift_anchor(period: str, anchor: date, delta: int) -> date:
    """按周期平移日期（delta 为周期数，可为负）。"""
    if period == "day":
        return anchor + timedelta(days=delta)
    if period == "week":
        return anchor + timedelta(weeks=delta)
    if period == "month":
        total = anchor.year * 12 + (anchor.month - 1) + delta
        return date(total // 12, total % 12 + 1, 1)
    return date(anchor.year + delta, 1, 1)


def category_detail(
    db: Session,
    user_id: int,
    start: datetime,
    end: datetime,
    kind: str = "expense",
) -> tuple[List[Dict[str, Any]], float]:
    """分类维度统计，返回 ``(明细列表, 合计金额)``。"""
    rows = transaction_service.group_by_category(db, user_id, start, end, kind)
    names = category_service.name_map(db, user_id)
    total = float(sum((amount for _cid, amount, _cnt in rows), start=0))
    detail: List[Dict[str, Any]] = []
    for category_id, amount, count in rows:
        value = float(amount)
        detail.append(
            {
                "categoryId": category_id,
                "categoryName": names.get(category_id, "未分类") if category_id else "未分类",
                "amount": round(value, 2),
                "count": int(count),
                "ratio": round(value / total, 4) if total > 0 else 0.0,
                "avgAmount": round(value / count, 2) if count else 0.0,
            }
        )
    return detail, round(total, 2)


def _anchor_date(anchor: Optional[date | datetime], tz) -> date:
    if isinstance(anchor, datetime):
        return anchor.date()
    if isinstance(anchor, date):
        return anchor
    return datetime.now(tz).date()


# ============================================================ 周期总结
def summary(db: Session, user: Any, period: str = "month", anchor: Optional[date] = None) -> Dict[str, Any]:
    """周期总结：总支出/收入、结构、环比、预算状态 + AI 话术。"""
    tz = get_tz(user.timezone)
    anchor_date = _anchor_date(anchor, tz)
    start, end = period_bounds(period, anchor_date, tz)
    prev_start, prev_end = previous_period_bounds(period, anchor_date, tz)
    label = period_label(period, start, tz)

    by_category, total_expense = category_detail(db, user.id, start, end, "expense")
    total_income = float(transaction_service.sum_amount(db, user.id, start, end, "income"))
    prev_expense = float(transaction_service.sum_amount(db, user.id, prev_start, prev_end, "expense"))
    tx_count = transaction_service.count_transactions(db, user.id, start, end)
    days = days_in_period(start, end)

    max_expense = db.execute(
        select(func.max(Transaction.amount)).where(
            Transaction.user_id == user.id,
            Transaction.type == "expense",
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= start,
            Transaction.occurred_at < end,
        )
    ).scalar()
    max_expense = round(float(max_expense), 2) if max_expense is not None else None

    change = round(total_expense - prev_expense, 2)
    ratio = round(change / prev_expense, 4) if prev_expense > 0 else 0.0
    avg_daily = round(total_expense / days, 2)

    budget_status = (
        budget_service.total_budget_status(db, user, label, total_expense)
        if period == "month"
        else {"totalBudget": None, "used": round(total_expense, 2), "usageRatio": 0.0, "exceeded": False, "remaining": None}
    )

    stats = {
        "label": label,
        "total_expense": total_expense,
        "prev_expense": prev_expense,
        "change": change,
        "change_ratio": ratio,
        "avg_daily_expense": avg_daily,
        "by_category": by_category,
    }
    narrative, engine = get_ai_engine().narrate_summary(stats)

    return {
        "period": period,
        "label": label,
        "start": iso_utc(start),
        "end": iso_utc(end),
        "totalExpense": total_expense,
        "totalIncome": round(total_income, 2),
        "net": round(total_income - total_expense, 2),
        "transactionCount": tx_count,
        "avgDailyExpense": avg_daily,
        "maxExpense": max_expense,
        "byCategory": by_category,
        "comparison": {
            "period": period,
            "label": label,
            "expense": total_expense,
            "income": round(total_income, 2),
            "net": round(total_income - total_expense, 2),
            "prevExpense": prev_expense,
            "expenseChange": change,
            "expenseChangeRatio": ratio,
        },
        "budget": budget_status,
        "narrative": narrative,
        "engine": engine,
    }


# ============================================================ 归因分析
def attribution(db: Session, user: Any, period: str = "month", anchor: Optional[date] = None) -> Dict[str, Any]:
    """回答"为什么超支"：分类变化 + 频次变化 + 大额消费。"""
    tz = get_tz(user.timezone)
    anchor_date = _anchor_date(anchor, tz)
    start, end = period_bounds(period, anchor_date, tz)
    prev_start, prev_end = previous_period_bounds(period, anchor_date, tz)
    label = period_label(period, start, tz)
    names = category_service.name_map(db, user.id)

    cur_rows = {cid: (float(amount), cnt) for cid, amount, cnt in
                transaction_service.group_by_category(db, user.id, start, end, "expense")}
    prev_rows = {cid: (float(amount), cnt) for cid, amount, cnt in
                 transaction_service.group_by_category(db, user.id, prev_start, prev_end, "expense")}

    total = round(sum(v[0] for v in cur_rows.values()), 2)
    prev_total = round(sum(v[0] for v in prev_rows.values()), 2)
    change = round(total - prev_total, 2)
    change_ratio = round(change / prev_total, 4) if prev_total > 0 else 0.0

    deltas: List[Dict[str, Any]] = []
    for cid in set(cur_rows) | set(prev_rows):
        cur_amount, cur_count = cur_rows.get(cid, (0.0, 0))
        prev_amount, prev_count = prev_rows.get(cid, (0.0, 0))
        deltas.append(
            {
                "categoryId": cid,
                "name": names.get(cid, "未分类") if cid else "未分类",
                "amount": round(cur_amount, 2),
                "prevAmount": round(prev_amount, 2),
                "delta": round(cur_amount - prev_amount, 2),
                "count": cur_count,
                "prevCount": prev_count,
                "deltaCount": cur_count - prev_count,
            }
        )

    drivers: List[Dict[str, Any]] = []
    if change >= 0:
        candidates = sorted([d for d in deltas if d["delta"] > 0], key=lambda d: -d["delta"])
    else:
        candidates = sorted([d for d in deltas if d["delta"] < 0], key=lambda d: d["delta"])

    used_categories: set[int | None] = set()
    for item in candidates[:3]:
        pct = (item["delta"] / item["prevAmount"]) if item["prevAmount"] > 0 else None
        if pct is None:
            desc = f"新增支出 ¥{abs(item['delta']):,.2f}"
        else:
            desc = f"较上期{'增加' if item['delta'] > 0 else '减少'} ¥{abs(item['delta']):,.2f}（{pct*100:+.0f}%）"
        if item["deltaCount"] != 0 and item["count"] >= 3:
            desc += f"，笔数从 {item['prevCount']} 增加到 {item['count']}（{item['deltaCount']:+d} 笔）"
        drivers.append(
            {
                "type": "category",
                "title": item["name"],
                "detail": desc,
                "impactAmount": item["delta"],
            }
        )
        used_categories.add(item["categoryId"])

    # 频次显著上升但金额变化不突出的分类（如大量小额奶茶）
    freq_candidates = sorted(
        [
            d
            for d in deltas
            if d["deltaCount"] >= 3 and d["count"] >= 5 and d["categoryId"] not in used_categories
        ],
        key=lambda d: -d["deltaCount"],
    )
    for item in freq_candidates[:1]:
        avg = item["amount"] / item["count"] if item["count"] else 0.0
        drivers.append(
            {
                "type": "frequency",
                "title": item["name"],
                "detail": f"笔数从 {item['prevCount']} 增加到 {item['count']}（{item['deltaCount']:+d} 笔），笔均 ¥{avg:,.2f}",
                "impactAmount": round(avg * item["deltaCount"], 2),
            }
        )

    # 大额消费
    large_threshold = max(300.0, total * 0.08)
    top_txs = db.execute(
        select(Transaction)
        .where(
            Transaction.user_id == user.id,
            Transaction.type == "expense",
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= start,
            Transaction.occurred_at < end,
            Transaction.amount >= large_threshold,
        )
        .order_by(Transaction.amount.desc())
        .limit(2)
    ).scalars().all()
    for tx in top_txs:
        tx_names = names
        drivers.append(
            {
                "type": "large",
                "title": tx_names.get(tx.category_id, "未分类"),
                "detail": f"{iso_utc(tx.occurred_at)[:10]} 在「{tx.merchant or tx_names.get(tx.category_id, '未分类')}」单笔 ¥{float(tx.amount):,.2f}",
                "impactAmount": round(float(tx.amount), 2),
            }
        )

    result = {
        "period": period,
        "label": label,
        "total_expense": total,
        "prev_expense": prev_total,
        "change_amount": change,
        "change_ratio": change_ratio,
        "drivers": drivers,
        "top_categories": sorted(
            [{"name": d["name"], "amount": d["amount"], "delta": d["delta"]} for d in deltas],
            key=lambda d: -d["amount"],
        )[:5],
    }
    narrative, engine = get_ai_engine().narrate_attribution(result)

    return {
        "period": period,
        "label": label,
        "totalExpense": total,
        "prevExpense": prev_total,
        "changeAmount": change,
        "changeRatio": change_ratio,
        "drivers": [
            {
                "type": d["type"],
                "title": d["title"],
                "detail": d["detail"],
                "impactAmount": round(float(d["impactAmount"]), 2),
            }
            for d in drivers[:5]
        ],
        "narrative": narrative,
        "engine": engine,
    }


# ============================================================ 趋势
def trends(
    db: Session,
    user: Any,
    period: str = "month",
    limit: int = 6,
    anchor: Optional[date] = None,
) -> List[Dict[str, Any]]:
    """最近 N 个周期的支出/收入趋势（用于折线图）。"""
    tz = get_tz(user.timezone)
    anchor_date = _anchor_date(anchor, tz)
    limit = min(max(limit, 1), 24)

    points: List[Dict[str, Any]] = []
    for offset in range(limit - 1, -1, -1):
        target = _shift_anchor(period, anchor_date, -offset)
        start, end = period_bounds(period, target, tz)
        expense = float(transaction_service.sum_amount(db, user.id, start, end, "expense"))
        income = float(transaction_service.sum_amount(db, user.id, start, end, "income"))
        points.append(
            {
                "label": period_label(period, start, tz),
                "period": period,
                "expense": round(expense, 2),
                "income": round(income, 2),
            }
        )
    return points
