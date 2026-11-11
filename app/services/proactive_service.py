"""主动提醒服务（产品三大卖点之二）：

1. **后悔度调查**：消费 N 天后自动生成调查，并据此在"下次买同类东西"时给出预警；
2. **漏记提醒**：根据用户过去 4 周的消费习惯，判断今晚是否有某类消费漏记；
3. **省钱建议**：识别大额消费、高频小额、订阅扣费、高后悔分类、预算超支。

所有提醒都是"可解释的"：每条结论都能追溯到具体账单或统计数据。
"""

from __future__ import annotations

from datetime import date, datetime, timedelta
from typing import Any, Dict, List, Optional

from sqlalchemy import func, select
from sqlalchemy.orm import Session

from app.ai import rules
from app.ai.engine import get_ai_engine
from app.core.config import get_settings
from app.core.exceptions import AppException, ErrorCode
from app.core.timeutil import get_tz, iso_utc, period_bounds, period_label, to_utc
from app.models.base import now_utc
from app.models.regret import RegretSurvey
from app.models.transaction import Transaction
from app.services import analysis_service, budget_service, category_service, transaction_service
from app.services.serializers import survey_out

settings = get_settings()

_SUBSCRIPTION_KEYWORDS = ("会员", "订阅", "续费", "年费", "vip", "自动扣款", "包月")


# ============================================================ 后悔度调查
def generate_regret_surveys(
    db: Session,
    user: Any,
    now: Optional[datetime] = None,
    delay_days: Optional[int] = None,
    min_amount: Optional[float] = None,
) -> List[RegretSurvey]:
    """为"满 N 天且未调查过"的大额消费生成后悔度调查。幂等，可重复调用。"""
    delay_days = settings.REGRET_SURVEY_DELAY_DAYS if delay_days is None else delay_days
    min_amount = settings.REGRET_SURVEY_MIN_AMOUNT if min_amount is None else min_amount
    now_value = now or now_utc()

    cutoff = now_value - timedelta(days=delay_days)
    stmt = (
        select(Transaction)
        .outerjoin(RegretSurvey, RegretSurvey.transaction_id == Transaction.id)
        .where(
            Transaction.user_id == user.id,
            Transaction.is_deleted.is_(False),
            Transaction.type == "expense",
            Transaction.occurred_at <= cutoff,
            Transaction.amount >= min_amount,
            RegretSurvey.id.is_(None),
        )
        .order_by(Transaction.occurred_at.desc())
        .limit(50)
    )
    candidates = list(db.execute(stmt).scalars().all())

    created: List[RegretSurvey] = []
    for tx in candidates:
        survey = RegretSurvey(
            user_id=user.id,
            transaction_id=tx.id,
            due_at=tx.occurred_at + timedelta(days=delay_days),
            asked_at=now_value,
            source="auto",
        )
        db.add(survey)
        created.append(survey)
    if created:
        db.commit()
        for survey in created:
            db.refresh(survey)
    return created


def list_surveys(
    db: Session,
    user: Any,
    *,
    status: str = "pending",
    limit: int = 50,
) -> List[Dict[str, Any]]:
    """后悔度调查列表。status: pending / answered / all。"""
    stmt = select(RegretSurvey).where(RegretSurvey.user_id == user.id)
    if status == "pending":
        stmt = stmt.where(RegretSurvey.answered_at.is_(None))
    elif status == "answered":
        stmt = stmt.where(RegretSurvey.answered_at.isnot(None))
    stmt = stmt.order_by(RegretSurvey.due_at.desc()).limit(min(max(limit, 1), 200))
    surveys = list(db.execute(stmt).scalars().all())
    if not surveys:
        return []

    tx_ids = [s.transaction_id for s in surveys]
    txs = {
        tx.id: tx
        for tx in db.execute(select(Transaction).where(Transaction.id.in_(tx_ids))).scalars().all()
    }
    names = category_service.name_map(db, user.id)
    return [
        survey_out(s, txs.get(s.transaction_id), names.get(txs[s.transaction_id].category_id) if s.transaction_id in txs else None)
        for s in surveys
    ]


def answer_survey(
    db: Session,
    user_id: int,
    survey_id: int,
    level: int,
    note: Optional[str] = None,
) -> Dict[str, Any]:
    """填写后悔度。用于后续的购买前预警与省钱建议。"""
    survey = db.get(RegretSurvey, survey_id)
    if survey is None or survey.user_id != user_id:
        raise AppException(ErrorCode.SURVEY_NOT_FOUND)
    if survey.answered_at is not None:
        raise AppException(ErrorCode.SURVEY_ALREADY_ANSWERED)
    if not 0 <= level <= 4:
        raise AppException(ErrorCode.BAD_REQUEST, detail="level 需在 0~4 之间")

    survey.level = level
    survey.note = note
    survey.answered_at = now_utc()
    if survey.asked_at is None:
        survey.asked_at = survey.answered_at
    db.commit()
    db.refresh(survey)

    tx = db.get(Transaction, survey.transaction_id)
    names = category_service.name_map(db, user_id)
    return survey_out(survey, tx, names.get(tx.category_id) if tx else None)


# ============================================================ 购买前预警
def purchase_hint(
    db: Session,
    user: Any,
    *,
    category_id: Optional[int] = None,
    merchant: Optional[str] = None,
    amount: Optional[float] = None,
    window_days: int = 180,
) -> Dict[str, Any]:
    """根据历史的后悔度，判断本次购买是否值得提醒。"""
    since = now_utc() - timedelta(days=window_days)
    stmt = (
        select(RegretSurvey.level, Transaction.amount, Transaction.category_id, Transaction.merchant)
        .join(Transaction, Transaction.id == RegretSurvey.transaction_id)
        .where(
            RegretSurvey.user_id == user.id,
            RegretSurvey.answered_at.isnot(None),
            RegretSurvey.level.isnot(None),
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= since,
        )
    )
    if category_id is not None:
        stmt = stmt.where(Transaction.category_id == category_id)
    if merchant:
        stmt = stmt.where(Transaction.merchant.like(f"%{merchant.strip()}%"))
    rows = db.execute(stmt).all()

    samples = len(rows)
    if samples < 2:
        return {
            "warn": False,
            "level": "none",
            "message": "同类消费的后悔记录还不多，正常买就行，记得回来记一笔。",
            "samples": samples,
            "avgRegret": None,
            "regretRate": None,
            "categoryId": category_id,
            "merchant": merchant,
        }

    levels = [float(r[0]) for r in rows]
    avg_level = round(sum(levels) / len(levels), 2)
    regret_rate = round(sum(1 for lv in levels if lv >= 3) / len(levels), 2)
    spent = sum(float(r[1]) for r in rows)

    if avg_level >= 3 or regret_rate >= 0.6:
        level_tag = "high"
    elif avg_level >= 2 or regret_rate >= 0.4:
        level_tag = "medium"
    elif avg_level >= 1.2:
        level_tag = "low"
    else:
        level_tag = "none"

    scope = "这类消费" if category_id is not None else "消费"
    message = (
        f"你过去 {samples} 次{scope}平均后悔度 {avg_level:.1f}/4，"
        f"其中 {int(regret_rate * samples)} 次明确后悔（合计 ¥{spent:,.0f}）。"
    )
    if level_tag == "high":
        message += "这次先放一放，24 小时后再决定？"
    elif level_tag == "medium":
        message += "这次确认一下是不是真的需要。"
    else:
        message += "这次看起来问题不大。"

    return {
        "warn": level_tag in ("medium", "high"),
        "level": level_tag,
        "message": message,
        "samples": samples,
        "avgRegret": avg_level,
        "regretRate": regret_rate,
        "categoryId": category_id,
        "merchant": merchant,
        "requestedAmount": round(amount, 2) if amount is not None else None,
    }


# ============================================================ 漏记提醒
def daily_check(db: Session, user: Any, target_date: Optional[date] = None) -> Dict[str, Any]:
    """漏记检查：对比最近 4 周同类消费的日均笔数与今天已记录笔数。"""
    tz = get_tz(user.timezone)
    today = target_date or datetime.now(tz).date()
    start, end = period_bounds("day", today, tz)
    baseline_start = start - timedelta(days=28)

    baseline_rows = db.execute(
        select(Transaction.category_id, func.count(Transaction.id))
        .where(
            Transaction.user_id == user.id,
            Transaction.type == "expense",
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= baseline_start,
            Transaction.occurred_at < start,
        )
        .group_by(Transaction.category_id)
    ).all()
    today_rows = db.execute(
        select(Transaction.category_id, func.count(Transaction.id))
        .where(
            Transaction.user_id == user.id,
            Transaction.type == "expense",
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= start,
            Transaction.occurred_at < end,
        )
        .group_by(Transaction.category_id)
    ).all()

    names = category_service.name_map(db, user.id)
    today_counts = {cid: int(cnt) for cid, cnt in today_rows}
    reminders: List[Dict[str, Any]] = []

    for category_id, cnt in baseline_rows:
        expected = round(int(cnt) / 28.0, 2)
        if expected < settings.MISSED_RECORD_MIN_AVG_COUNT:
            continue
        actual = today_counts.get(category_id, 0)
        # 完全没有记录，或明显少于习惯（<40%）时提醒
        if actual == 0 or (expected >= 1.5 and actual < expected * 0.4):
            reminders.append(
                {
                    "categoryId": category_id,
                    "categoryName": names.get(category_id, "未分类") if category_id else "未分类",
                    "message": rules.missed_record_message(
                        names.get(category_id, "未分类") if category_id else "未分类", expected, actual
                    ),
                    "expectedCount": expected,
                    "actualCount": actual,
                }
            )

    reminders.sort(key=lambda r: -r["expectedCount"])
    reminders = reminders[:4]

    if reminders:
        summary = f"今天有 {len(reminders)} 个分类的记录明显少于你的习惯，可能漏记了。"
    else:
        summary = "今天的记账比较完整，或者本来就没有这类支出。"
    return {
        "date": today.isoformat(),
        "checkedAt": iso_utc(now_utc()),
        "reminders": reminders,
        "summary": summary,
    }


# ============================================================ 省钱建议
def _regret_stats(db: Session, user_id: int, window_days: int = 180) -> List[Dict[str, Any]]:
    """按分类聚合历史后悔度。"""
    since = now_utc() - timedelta(days=window_days)
    rows = db.execute(
        select(
            Transaction.category_id,
            func.avg(RegretSurvey.level),
            func.count(RegretSurvey.id),
        )
        .join(Transaction, Transaction.id == RegretSurvey.transaction_id)
        .where(
            RegretSurvey.user_id == user_id,
            RegretSurvey.answered_at.isnot(None),
            RegretSurvey.level.isnot(None),
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= since,
        )
        .group_by(Transaction.category_id)
    ).all()
    names = category_service.name_map(db, user_id)
    return [
        {
            "categoryId": cid,
            "categoryName": names.get(cid, "未分类") if cid else "未分类",
            "avgLevel": round(float(avg or 0), 2),
            "samples": int(cnt),
        }
        for cid, avg, cnt in rows
    ]


def saving_tips(
    db: Session,
    user: Any,
    period: str = "month",
    anchor: Optional[date] = None,
) -> Dict[str, Any]:
    """生成省钱建议（大模型优先，规则兜底）。"""
    tz = get_tz(user.timezone)
    anchor_date = analysis_service._anchor_date(anchor, tz)
    start, end = period_bounds(period, anchor_date, tz)
    label = period_label(period, start, tz)

    by_category, total = analysis_service.category_detail(db, user.id, start, end, "expense")
    names = category_service.name_map(db, user.id)
    type_names = {c.id: c.name for c in category_service.list_categories(db, user.id)}

    transactions = transaction_service.fetch_transactions(
        db, user.id, start, end, type="expense", limit=300
    )

    # 大额消费：>= max(300, 月支出 8%)，取金额最大的两笔
    large_threshold = max(300.0, total * 0.08)
    large = sorted(
        [tx for tx in transactions if float(tx.amount) >= large_threshold],
        key=lambda tx: float(tx.amount),
        reverse=True,
    )[:2]
    large_payload = [
        {
            "amount": round(float(tx.amount), 2),
            "category_id": tx.category_id,
            "category_name": names.get(tx.category_id, "未分类"),
            "merchant": tx.merchant,
            "note": tx.note,
            "occurred_at": iso_utc(tx.occurred_at),
        }
        for tx in large
    ]

    # 订阅/自动续费识别
    subs: List[Dict[str, Any]] = []
    for tx in transactions:
        text = f"{tx.merchant or ''} {tx.note or ''} {type_names.get(tx.category_id, '')}"
        if any(keyword in text.lower() for keyword in _SUBSCRIPTION_KEYWORDS):
            subs.append(
                {
                    "amount": round(float(tx.amount), 2),
                    "merchant": tx.merchant,
                    "note": tx.note,
                }
            )

    budget = budget_service.get_total_budget(db, user.id, label)
    budget_payload: Dict[str, Any] = {}
    if budget is not None:
        limit = float(budget.amount)
        budget_payload = {
            "amount": round(limit, 2),
            "used": round(total, 2),
            "usageRatio": round(total / limit, 4) if limit > 0 else 0.0,
            "exceeded": total > limit,
        }

    stats = {
        "label": label,
        "total_expense": total,
        "by_category": by_category,
        "large_transactions": large_payload,
        "subscriptions": subs,
        "regrets": _regret_stats(db, user.id),
        "budget": budget_payload,
    }
    tips, engine = get_ai_engine().suggest_tips(stats)

    return {
        "period": period,
        "label": label,
        "totalExpense": round(total, 2),
        "tips": tips,
        "engine": engine,
    }
