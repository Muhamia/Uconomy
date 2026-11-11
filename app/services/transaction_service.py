"""账单服务：创建、查询、更新、删除。

关键设计：
- **金额一律用 Decimal** 量化到两位小数，禁止浮点直接落库；
- **所有查询都带 user_id 条件**，防止水平越权；
- 删除是软删除（``is_deleted``），便于"最近删除/恢复"功能扩展，也让统计口径稳定。
"""

from __future__ import annotations

from datetime import datetime
from decimal import Decimal
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

from sqlalchemy import func, or_, select
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.exceptions import AppException, ErrorCode
from app.core.timeutil import get_tz, to_utc
from app.models.transaction import Transaction
from app.services import category_service
from app.services.serializers import transaction_out

settings = get_settings()

_SORT_FIELDS = {
    "occurred_at": Transaction.occurred_at,
    "amount": Transaction.amount,
    "created_at": Transaction.created_at,
}


# ============================================================ 创建
def create_transaction(
    db: Session,
    user: Any,
    *,
    type: str = "expense",
    amount: float | Decimal | str,
    category_id: Optional[int] = None,
    occurred_at: Optional[datetime] = None,
    merchant: Optional[str] = None,
    note: Optional[str] = None,
    currency: Optional[str] = None,
    original_amount: Optional[float] = None,
    source: str = "manual",
    raw_text: Optional[str] = None,
    external_id: Optional[str] = None,
    meta: Optional[Dict[str, Any]] = None,
    commit: bool = True,
) -> Transaction:
    """创建一条账单（供手动录入 / AI 确认 / 通知归类共用）。"""
    from app.ai.rules import q2

    if type not in ("expense", "income"):
        raise AppException(ErrorCode.BAD_REQUEST, detail="type 只能是 expense 或 income")

    money = q2(amount)
    if money <= 0:
        raise AppException(ErrorCode.INVALID_AMOUNT)

    tz = get_tz(user.timezone)
    occurred_utc = to_utc(occurred_at, tz) if occurred_at else to_utc(datetime.now(tz), tz)
    resolved_category_id = category_service.resolve_category_id(db, user.id, category_id, type)

    tx = Transaction(
        user_id=user.id,
        category_id=resolved_category_id,
        type=type,
        amount=money,
        original_amount=q2(original_amount) if original_amount is not None else None,
        currency=currency or user.currency or "CNY",
        merchant=(merchant or None) and str(merchant)[:64],
        note=(note or None) and str(note)[:255],
        occurred_at=occurred_utc,
        source=source,
        raw_text=raw_text,
        external_id=external_id,
        meta=meta or {},
    )
    db.add(tx)
    if commit:
        db.commit()
        db.refresh(tx)
    else:
        db.flush()
    return tx


# ============================================================ 查询
def _base_query(user_id: int):
    """所有查询的统一入口（必须带用户隔离与软删除过滤）。"""
    return select(Transaction).where(
        Transaction.user_id == user_id,
        Transaction.is_deleted.is_(False),
    )


def get_transaction(db: Session, user_id: int, transaction_id: int) -> Transaction:
    tx = db.get(Transaction, transaction_id)
    if tx is None or tx.is_deleted or tx.user_id != user_id:
        raise AppException(ErrorCode.TRANSACTION_NOT_FOUND)
    return tx


def list_transactions(
    db: Session,
    user_id: int,
    *,
    start: Optional[datetime] = None,
    end: Optional[datetime] = None,
    type: Optional[str] = None,
    category_id: Optional[int] = None,
    keyword: Optional[str] = None,
    source: Optional[str] = None,
    min_amount: Optional[float] = None,
    max_amount: Optional[float] = None,
    sort: str = "-occurred_at",
    page: int = 1,
    size: int = 20,
) -> Tuple[List[Transaction], int]:
    """条件查询账单，返回 ``(当前页数据, 总数)``。

    排序参数示例：``-occurred_at``（默认，时间倒序）、``amount``（金额升序）。
    """
    stmt = _base_query(user_id)
    count_stmt = select(func.count(Transaction.id)).where(
        Transaction.user_id == user_id, Transaction.is_deleted.is_(False)
    )

    conditions = []
    if start is not None:
        conditions.append(Transaction.occurred_at >= start)
    if end is not None:
        conditions.append(Transaction.occurred_at < end)
    if type:
        conditions.append(Transaction.type == type)
    if category_id is not None:
        conditions.append(Transaction.category_id == category_id)
    if source:
        conditions.append(Transaction.source == source)
    if min_amount is not None:
        conditions.append(Transaction.amount >= Decimal(str(min_amount)))
    if max_amount is not None:
        conditions.append(Transaction.amount <= Decimal(str(max_amount)))
    if keyword:
        like = f"%{keyword.strip()}%"
        conditions.append(or_(Transaction.note.like(like), Transaction.merchant.like(like)))

    for cond in conditions:
        stmt = stmt.where(cond)
        count_stmt = count_stmt.where(cond)

    # 排序：默认时间倒序
    desc = sort.startswith("-")
    field_name = sort.lstrip("-")
    column = _SORT_FIELDS.get(field_name, Transaction.occurred_at)
    stmt = stmt.order_by(column.desc() if desc else column.asc(), Transaction.id.desc())

    page = max(1, page)
    size = min(max(1, size), 100)
    total = db.execute(count_stmt).scalar_one()
    rows = db.execute(stmt.offset((page - 1) * size).limit(size)).scalars().all()
    return list(rows), int(total)


def serialize_many(db: Session, user_id: int, rows: Sequence[Transaction]) -> List[Dict[str, Any]]:
    """批量序列化，一次查询拿到分类名，避免 N+1。"""
    names = category_service.name_map(db, user_id)
    return [transaction_out(tx, names.get(tx.category_id)) for tx in rows]


def serialize_one(db: Session, user_id: int, tx: Transaction) -> Dict[str, Any]:
    names = category_service.name_map(db, user_id)
    return transaction_out(tx, names.get(tx.category_id))


# ============================================================ 更新/删除
def update_transaction(db: Session, user_id: int, transaction_id: int, payload: Any) -> Transaction:
    """部分更新账单。"""
    from app.ai.rules import q2

    tx = get_transaction(db, user_id, transaction_id)
    data = payload.model_dump(exclude_unset=True)

    if "amount" in data and data["amount"] is not None:
        amount = q2(data["amount"])
        if amount <= 0:
            raise AppException(ErrorCode.INVALID_AMOUNT)
        tx.amount = amount
    if "type" in data and data["type"]:
        tx.type = data["type"]
    if "category_id" in data and data["category_id"] is not None:
        category = category_service.get_category(db, user_id, data["category_id"])
        if category.kind != (data.get("type") or tx.type):
            raise AppException(ErrorCode.INVALID_CATEGORY, detail="分类类型与账单类型不一致")
        tx.category_id = category.id
    if "occurred_at" in data and data["occurred_at"] is not None:
        tx.occurred_at = to_utc(data["occurred_at"], get_tz_for_user(db, user_id))
    if "merchant" in data:
        tx.merchant = (data["merchant"] or None) and str(data["merchant"])[:64]
    if "note" in data:
        tx.note = (data["note"] or None) and str(data["note"])[:255]

    db.commit()
    db.refresh(tx)
    return tx


def delete_transaction(db: Session, user_id: int, transaction_id: int) -> None:
    """软删除账单。"""
    from app.models.base import now_utc

    tx = get_transaction(db, user_id, transaction_id)
    tx.is_deleted = True
    tx.deleted_at = now_utc()
    db.commit()


def get_tz_for_user(db: Session, user_id: int):
    """按用户配置取时区（避免调用方重复查询）。"""
    from app.models.user import User

    user = db.get(User, user_id)
    return get_tz(user.timezone if user else None)


# ============================================================ 聚合（供分析复用）
def sum_amount(
    db: Session,
    user_id: int,
    start: datetime,
    end: datetime,
    type: str = "expense",
) -> Decimal:
    """区间内某类型金额合计。"""
    value = db.execute(
        select(func.coalesce(func.sum(Transaction.amount), 0)).where(
            Transaction.user_id == user_id,
            Transaction.type == type,
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= start,
            Transaction.occurred_at < end,
        )
    ).scalar_one()
    return Decimal(str(value or 0))


def group_by_category(
    db: Session,
    user_id: int,
    start: datetime,
    end: datetime,
    type: str = "expense",
) -> List[Tuple[Optional[int], Decimal, int]]:
    """按分类聚合，返回 ``[(category_id, 金额合计, 笔数), ...]``，金额降序。"""
    rows = db.execute(
        select(
            Transaction.category_id,
            func.coalesce(func.sum(Transaction.amount), 0).label("total"),
            func.count(Transaction.id).label("cnt"),
        )
        .where(
            Transaction.user_id == user_id,
            Transaction.type == type,
            Transaction.is_deleted.is_(False),
            Transaction.occurred_at >= start,
            Transaction.occurred_at < end,
        )
        .group_by(Transaction.category_id)
        .order_by(func.coalesce(func.sum(Transaction.amount), 0).desc())
    ).all()
    return [(r[0], Decimal(str(r[1] or 0)), int(r[2])) for r in rows]


def count_transactions(db: Session, user_id: int, start: datetime, end: datetime, type: Optional[str] = None) -> int:
    stmt = select(func.count(Transaction.id)).where(
        Transaction.user_id == user_id,
        Transaction.is_deleted.is_(False),
        Transaction.occurred_at >= start,
        Transaction.occurred_at < end,
    )
    if type:
        stmt = stmt.where(Transaction.type == type)
    return int(db.execute(stmt).scalar_one())


def fetch_transactions(
    db: Session,
    user_id: int,
    start: datetime,
    end: datetime,
    *,
    type: str = "expense",
    limit: int = 100,
    order_desc: bool = True,
) -> List[Transaction]:
    """区间内账单明细（用于大额消费分析、订阅识别等）。"""
    column = Transaction.occurred_at
    stmt = _base_query(user_id).where(
        Transaction.type == type,
        Transaction.occurred_at >= start,
        Transaction.occurred_at < end,
    )
    stmt = stmt.order_by(column.desc() if order_desc else column.asc()).limit(limit)
    return list(db.execute(stmt).scalars().all())
