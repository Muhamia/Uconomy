"""账单接口：手动记账的 CRUD，支持多条件筛选与分页。"""

from __future__ import annotations

from datetime import datetime
from typing import Optional

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, parse_anchor, parse_period
from app.core.database import get_db
from app.core.response import ok, paginated
from app.core.timeutil import get_tz, period_bounds, to_utc
from app.models.user import User
from app.schemas.common import ApiResponse, PageResponse
from app.schemas.transaction import TransactionCreate, TransactionOut, TransactionUpdate
from app.services import transaction_service
from app.services.serializers import transaction_out

router = APIRouter(prefix="/transactions", tags=["账单"])


def _resolve_range(
    user: User,
    period: Optional[str],
    date_value: Optional[str],
    start: Optional[datetime],
    end: Optional[datetime],
) -> tuple[Optional[datetime], Optional[datetime]]:
    """支持两种查询方式：

    1. ``period=month&date=2026-11-11``（推荐，按用户时区换算）；
    2. ``start=2026-11-01T00:00:00Z&end=2026-12-01T00:00:00Z``（精确控制）。
    """
    if period:
        tz = get_tz(user.timezone)
        return period_bounds(parse_period(period), parse_anchor(date_value), tz)

    tz = get_tz(user.timezone)
    start_utc = to_utc(start, tz) if start else None
    end_utc = to_utc(end, tz) if end else None
    return start_utc, end_utc


@router.get(
    "",
    response_model=PageResponse[TransactionOut],
    summary="账单列表（筛选 + 分页）",
)
def list_transactions(
    period: Optional[str] = Query(default=None, description="day/week/month/year，与 date 搭配使用"),
    date: Optional[str] = Query(default=None, description="锚点日期 YYYY-MM-DD 或 YYYY-MM"),
    start: Optional[datetime] = Query(default=None, description="ISO 8601 开始时间（含）"),
    end: Optional[datetime] = Query(default=None, description="ISO 8601 结束时间（不含）"),
    type: Optional[str] = Query(default=None, pattern="^(expense|income)$"),
    category_id: Optional[int] = Query(default=None, alias="categoryId"),
    keyword: Optional[str] = Query(default=None, max_length=64, description="在商户/备注中模糊搜索"),
    source: Optional[str] = Query(default=None, max_length=16, description="manual/ai/notification"),
    min_amount: Optional[float] = Query(default=None, ge=0, alias="minAmount"),
    max_amount: Optional[float] = Query(default=None, ge=0, alias="maxAmount"),
    sort: str = Query(default="-occurred_at", description="排序字段，前缀 - 表示倒序"),
    page: int = Query(default=1, ge=1),
    size: int = Query(default=20, ge=1, le=100),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    start_utc, end_utc = _resolve_range(user, period, date, start, end)
    rows, total = transaction_service.list_transactions(
        db,
        user.id,
        start=start_utc,
        end=end_utc,
        type=type,
        category_id=category_id,
        keyword=keyword,
        source=source,
        min_amount=min_amount,
        max_amount=max_amount,
        sort=sort,
        page=page,
        size=size,
    )
    items = transaction_service.serialize_many(db, user.id, rows)
    return paginated(items, total, page, size)


@router.post(
    "",
    response_model=ApiResponse[TransactionOut],
    status_code=status.HTTP_201_CREATED,
    summary="新增账单（手动录入，不经过 AI）",
)
def create_transaction(
    payload: TransactionCreate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    tx = transaction_service.create_transaction(
        db,
        user,
        type=payload.type,
        amount=payload.amount,
        category_id=payload.category_id,
        occurred_at=payload.occurred_at,
        merchant=payload.merchant,
        note=payload.note,
        currency=payload.currency,
        original_amount=payload.original_amount,
        source="manual",
        meta=payload.meta,
    )
    return ok(
        transaction_service.serialize_one(db, user.id, tx),
        message="记账成功",
        code=status.HTTP_201_CREATED,
    )


@router.get("/{transaction_id}", response_model=ApiResponse[TransactionOut], summary="账单详情")
def get_transaction(
    transaction_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    tx = transaction_service.get_transaction(db, user.id, transaction_id)
    return ok(transaction_service.serialize_one(db, user.id, tx))


@router.patch("/{transaction_id}", response_model=ApiResponse[TransactionOut], summary="修改账单")
def update_transaction(
    transaction_id: int,
    payload: TransactionUpdate,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    tx = transaction_service.update_transaction(db, user.id, transaction_id, payload)
    return ok(transaction_service.serialize_one(db, user.id, tx), message="修改成功")


@router.delete("/{transaction_id}", response_model=ApiResponse[None], summary="删除账单（软删除）")
def delete_transaction(
    transaction_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    transaction_service.delete_transaction(db, user.id, transaction_id)
    return ok(None, message="已删除")
