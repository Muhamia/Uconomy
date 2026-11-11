"""通知自动录入服务。

流程：
1. Android 端 NotificationListenerService 采集支付/入账类通知，批量上报；
2. 服务端用规则引擎提取金额、商户、建议分类，落 ``pending_notifications``；
3. 用户当天晚上（或任何时候）在待归类列表里确认分类，才生成正式账单。

去重：``raw_hash = sha256(package|content|时间)`` + 唯一索引，重复上报不会重复记账。
"""

from __future__ import annotations

import hashlib
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional, Sequence

from sqlalchemy import select
from sqlalchemy.orm import Session

from app.ai import rules
from app.core.exceptions import AppException, ErrorCode
from app.core.timeutil import get_tz, to_utc
from app.models.notification import PendingNotification
from app.models.transaction import Transaction
from app.services import category_service, transaction_service
from app.services.serializers import pending_out


def _hash(package_name: str, content: str, occurred_at: datetime) -> str:
    raw = f"{package_name}|{content}|{occurred_at.isoformat()}"
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()


def ingest(db: Session, user: Any, items: Sequence[Any]) -> Dict[str, Any]:
    """批量摄入通知。

    返回统计：``accepted`` 新增待归类 / ``duplicated`` 重复 / ``skipped`` 无金额或非支付类。
    """
    tz = get_tz(user.timezone)
    options = category_service.to_options(category_service.list_categories(db, user.id))
    accepted: List[Dict[str, Any]] = []
    duplicated = 0
    skipped = 0

    for item in items:
        content = (item.content or "").strip()
        if not content:
            skipped += 1
            continue

        posted_at = to_utc(item.posted_at, tz) if item.posted_at else to_utc(datetime.now(tz), tz)
        parsed = rules.parse_notification(content, item.title, options, user.timezone)
        if parsed is None:
            skipped += 1
            continue

        raw_hash = _hash(item.package_name, content, posted_at)
        exists = db.execute(
            select(PendingNotification.id).where(
                PendingNotification.user_id == user.id,
                PendingNotification.raw_hash == raw_hash,
            )
        ).scalar_one_or_none()
        if exists is not None:
            duplicated += 1
            continue

        record = PendingNotification(
            user_id=user.id,
            package_name=item.package_name,
            app_label=item.app_label,
            title=item.title,
            content=content,
            amount=parsed["amount"],
            merchant=parsed["merchant"],
            occurred_at=posted_at,
            status="pending",
            suggested_category_id=parsed["category_id"],
            confidence=parsed["confidence"],
            parse_reason=parsed["reason"],
            raw_hash=raw_hash,
        )
        db.add(record)
        db.flush()
        accepted.append(
            {
                "id": record.id,
                "amount": float(record.amount),
                "merchant": record.merchant,
                "suggestedCategoryId": record.suggested_category_id,
                "confidence": record.confidence,
            }
        )

    db.commit()
    return {
        "accepted": len(accepted),
        "duplicated": duplicated,
        "skipped": skipped,
        "items": accepted,
    }


def list_pending(
    db: Session,
    user_id: int,
    *,
    status: str = "pending",
    start: Optional[datetime] = None,
    end: Optional[datetime] = None,
    limit: int = 100,
) -> List[PendingNotification]:
    """查询待归类通知（默认只看 pending）。"""
    stmt = select(PendingNotification).where(PendingNotification.user_id == user_id)
    if status != "all":
        stmt = stmt.where(PendingNotification.status == status)
    if start is not None:
        stmt = stmt.where(PendingNotification.occurred_at >= start)
    if end is not None:
        stmt = stmt.where(PendingNotification.occurred_at < end)
    stmt = stmt.order_by(PendingNotification.occurred_at.desc(), PendingNotification.id.desc())
    return list(db.execute(stmt.limit(min(max(limit, 1), 200))).scalars().all())


def serialize_many(rows: Sequence[PendingNotification]) -> List[Dict[str, Any]]:
    return [pending_out(r) for r in rows]


def _get(db: Session, user_id: int, notification_id: int) -> PendingNotification:
    record = db.get(PendingNotification, notification_id)
    if record is None or record.user_id != user_id:
        raise AppException(ErrorCode.NOTIFICATION_NOT_FOUND)
    return record


def categorize(
    db: Session,
    user: Any,
    notification_id: int,
    *,
    category_id: int,
    type: str = "expense",
    amount: Optional[float] = None,
    note: Optional[str] = None,
    occurred_at: Optional[datetime] = None,
) -> Transaction:
    """把待归类通知落成账单。"""
    record = _get(db, user.id, notification_id)
    if record.status != "pending":
        raise AppException(ErrorCode.BAD_REQUEST, detail="该通知已处理")

    tx = transaction_service.create_transaction(
        db,
        user,
        type=type,
        amount=amount if amount is not None else float(record.amount),
        category_id=category_id,
        occurred_at=occurred_at or record.occurred_at.replace(tzinfo=timezone.utc),
        merchant=record.merchant,
        note=note or (record.title or record.content)[:100],
        source="auto",
        raw_text=record.content,
        external_id=f"notification:{record.id}",
        meta={"package": record.package_name, "confidence": record.confidence},
    )

    record.status = "categorized"
    record.category_id = category_id
    record.transaction_id = tx.id
    db.commit()
    return tx


def ignore(db: Session, user_id: int, notification_id: int, reason: Optional[str] = None) -> PendingNotification:
    """忽略待归类通知（如退款、非本人消费）。"""
    record = _get(db, user_id, notification_id)
    if record.status == "categorized":
        raise AppException(ErrorCode.BAD_REQUEST, detail="已生成账单，无法忽略")
    record.status = "ignored"
    if reason:
        record.parse_reason = (record.parse_reason or "") + f" | 忽略原因:{reason}"
    db.commit()
    db.refresh(record)
    return record


def bulk(
    db: Session,
    user: Any,
    ids: Sequence[int],
    *,
    action: str = "categorize",
    category_id: Optional[int] = None,
) -> Dict[str, Any]:
    """批量归类 / 批量忽略。"""
    if action == "categorize" and category_id is None:
        raise AppException(ErrorCode.BAD_REQUEST, detail="批量归类必须传 category_id")

    success = 0
    failed: List[Dict[str, Any]] = []
    for notification_id in ids:
        try:
            if action == "ignore":
                ignore(db, user.id, notification_id)
            else:
                categorize(db, user, notification_id, category_id=int(category_id))
            success += 1
        except AppException as exc:
            db.rollback()
            failed.append({"id": notification_id, "reason": exc.detail or exc.error.message})
    return {"success": success, "failed": failed}
