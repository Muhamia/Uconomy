"""通知抓取接口（自动记账）：Android 端读取支付通知后上报，晚上由用户统一归类。

流程：
1. 客户端批量上报通知（``POST /notifications/ingest``）；
2. 服务端用正则剥离金额/商户/时间，命中"非消费通知"直接丢弃，命中消费则落到待归类表；
3. 用户晚上打开 App，看到待归类列表，选择分类 -> 生成账单。
"""

from __future__ import annotations

from datetime import datetime
from typing import Optional

from fastapi import APIRouter, Depends, Query, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user, parse_anchor, parse_period
from app.core.database import get_db
from app.core.response import ok
from app.core.timeutil import get_tz, period_bounds, to_utc
from app.models.user import User
from app.schemas.common import ApiResponse
from app.schemas.notification import (
    BulkCategorizeRequest,
    CategorizeRequest,
    IgnoreRequest,
    NotificationIngestRequest,
    PendingNotificationOut,
)
from app.schemas.transaction import TransactionOut
from app.services import notification_service, transaction_service
from app.services.serializers import pending_out

router = APIRouter(prefix="/notifications", tags=["自动记账"])


@router.post(
    "/ingest",
    response_model=ApiResponse[dict],
    status_code=status.HTTP_201_CREATED,
    summary="批量上报通知（幂等：同用户同内容同时间去重）",
)
def ingest(
    payload: NotificationIngestRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    result = notification_service.ingest(db, user, payload.items)
    return ok(result, message="上报完成", code=status.HTTP_201_CREATED)


@router.get(
    "/pending",
    response_model=ApiResponse[list[PendingNotificationOut]],
    summary="待归类列表（默认只看待处理）",
)
def list_pending(
    status_filter: str = Query(default="pending", alias="status", pattern="^(pending|categorized|ignored|all)$"),
    period: Optional[str] = Query(default=None),
    date: Optional[str] = Query(default=None),
    limit: int = Query(default=100, ge=1, le=200),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    start = end = None
    if period:
        tz = get_tz(user.timezone)
        start, end = period_bounds(parse_period(period), parse_anchor(date), tz)

    rows = notification_service.list_pending(db, user.id, status=status_filter, start=start, end=end, limit=limit)
    return ok(notification_service.serialize_many(rows))


@router.post(
    "/{notification_id}/categorize",
    response_model=ApiResponse[TransactionOut],
    status_code=status.HTTP_201_CREATED,
    summary="给待归类通知选择分类 -> 生成账单",
)
def categorize(
    notification_id: int,
    payload: CategorizeRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    tx = notification_service.categorize(
        db,
        user,
        notification_id,
        category_id=payload.category_id,
        type=payload.type,
        amount=payload.amount,
        note=payload.note,
        occurred_at=payload.occurred_at,
    )
    return ok(
        transaction_service.serialize_one(db, user.id, tx),
        message="已归类并记账",
        code=status.HTTP_201_CREATED,
    )


@router.post(
    "/{notification_id}/ignore",
    response_model=ApiResponse[PendingNotificationOut],
    summary="忽略某条通知（非消费/重复）",
)
def ignore(
    notification_id: int,
    payload: IgnoreRequest | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    reason = payload.reason if payload else None
    row = notification_service.ignore(db, user.id, notification_id, reason)
    return ok(pending_out(row), message="已忽略")


@router.post("/bulk", response_model=ApiResponse[dict], summary="批量归类/批量忽略")
def bulk(
    payload: BulkCategorizeRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    result = notification_service.bulk(
        db, user, payload.ids, action=payload.action, category_id=payload.category_id
    )
    return ok(result, message="批量处理完成")
