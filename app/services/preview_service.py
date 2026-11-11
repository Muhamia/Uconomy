"""AI 记账预览服务（两步式：解析 -> 用户确认 -> 落库）。

为什么要两步：
- 自然语言解析一定有误判风险，直接落库会让用户"账目被污染"；
- 预览有 TTL，确认后状态机流转，天然防重复提交。
"""

from __future__ import annotations

import uuid
from datetime import datetime, timedelta, timezone
from typing import Any, Dict, List, Optional

from sqlalchemy.orm import Session

from app.ai.engine import get_ai_engine
from app.core.config import get_settings
from app.core.exceptions import AppException, ErrorCode
from app.core.timeutil import get_tz, to_utc
from app.models.base import now_utc
from app.models.preview import ParsePreview
from app.models.transaction import Transaction
from app.services import category_service, transaction_service
from app.services.serializers import preview_out

settings = get_settings()


def _options(db: Session, user_id: int):
    return category_service.to_options(category_service.list_categories(db, user_id))


def create_preview(
    db: Session,
    user: Any,
    *,
    text: str,
    default_type: str = "expense",
    timezone: Optional[str] = None,
    now_local: Optional[datetime] = None,
) -> ParsePreview:
    """解析自然语言并生成预览（不写账单表）。"""
    tz_name = timezone or user.timezone
    outcome = get_ai_engine().parse_expense_text(
        text=text,
        options=_options(db, user.id),
        tz_name=tz_name,
        default_type=default_type,
        now_local=now_local,
    )
    if not outcome.ok:
        raise AppException(
            ErrorCode.AI_PARSE_FAILED,
            detail="；".join(outcome.warnings) or None,
        )

    preview = ParsePreview(
        id=str(uuid.uuid4()),
        user_id=user.id,
        raw_text=text,
        engine=outcome.engine,
        items=outcome.items,
        warnings=outcome.warnings,
        status="pending",
        expires_at=now_utc() + timedelta(minutes=settings.PREVIEW_TTL_MINUTES),
    )
    db.add(preview)
    db.commit()
    db.refresh(preview)
    return preview


def get_preview(db: Session, user_id: int, preview_id: str) -> ParsePreview:
    """读取预览，并处理过期状态。"""
    preview = db.get(ParsePreview, preview_id)
    if preview is None or preview.user_id != user_id:
        raise AppException(ErrorCode.PREVIEW_NOT_FOUND)

    if preview.status == "pending" and preview.expires_at < now_utc():
        preview.status = "expired"
        db.commit()
        db.refresh(preview)
    return preview


def serialize(preview: ParsePreview) -> Dict[str, Any]:
    return preview_out(preview)


def cancel_preview(db: Session, user_id: int, preview_id: str) -> ParsePreview:
    """取消预览。"""
    preview = get_preview(db, user_id, preview_id)
    if preview.status != "pending":
        raise AppException(ErrorCode.PREVIEW_ALREADY_USED)
    preview.status = "cancelled"
    db.commit()
    db.refresh(preview)
    return preview


_ITEM_KEY_ALIASES = {
    "categoryId": "category_id",
    "categoryName": "category_name",
    "originalAmount": "original_amount",
    "occurredAt": "occurred_at",
}


def _normalize_item(item: Dict[str, Any]) -> Dict[str, Any]:
    """兼容客户端回传的 camelCase 字段（Android 端直接回填预览 JSON 的场景）。"""
    normalized: Dict[str, Any] = {}
    for key, value in item.items():
        normalized[_ITEM_KEY_ALIASES.get(key, key)] = value
    return normalized


def _incoming_dict(item: Any) -> Dict[str, Any]:
    """把客户端回传的单条账单统一成 dict。

    - 纯 dict（直接回传 JSON）→ 原样使用；
    - Pydantic 模型 → 取 **用户显式传过** 的字段（``exclude_unset``），
      避免默认值 ``None`` 把已解析出的分类/时间覆盖掉。
    """
    if isinstance(item, dict):
        return dict(item)
    dump = getattr(item, "model_dump", None)
    if callable(dump):
        try:
            return dump(exclude_unset=True)
        except TypeError:  # pragma: no cover - 兼容非 pydantic v2 对象
            return dump()
    return dict(item)  # pragma: no cover - 兜底


def confirm_preview(
    db: Session,
    user: Any,
    preview_id: str,
    items: Optional[List[Any]] = None,
) -> List[Transaction]:
    """确认预览并落库。

    ``items`` 为用户在确认页修改后的条目（可选）；为空则使用 AI 原始结果。
    """
    preview = get_preview(db, user.id, preview_id)
    if preview.status == "expired":
        raise AppException(ErrorCode.PREVIEW_NOT_FOUND, detail="解析结果已过期，请重新输入")
    if preview.status != "pending":
        raise AppException(ErrorCode.PREVIEW_ALREADY_USED)

    source_items: List[Dict[str, Any]] = []
    if items:
        # 用户在确认页通常只改个别字段（如金额/商户），其余应沿用解析结果：
        # 因此按**索引**与解析条目合并，用户显式传的字段覆盖，未传字段保留。
        parsed_items = [_normalize_item(i) for i in (preview.items or [])]
        for idx, item in enumerate(items):
            incoming = _normalize_item(_incoming_dict(item))
            base = parsed_items[idx] if idx < len(parsed_items) else {}
            merged = dict(base)
            for key, value in incoming.items():
                if value is not None:
                    merged[key] = value
            source_items.append(merged)
    else:
        source_items = [_normalize_item(i) for i in (preview.items or [])]

    if not source_items:
        raise AppException(ErrorCode.AI_PARSE_FAILED, detail="没有可确认的账单条目")
    if len(source_items) > 20:
        raise AppException(ErrorCode.BAD_REQUEST, detail="单次最多确认 20 条")

    tz = get_tz(preview.user_id and user.timezone)
    created: List[Transaction] = []
    try:
        for item in source_items:
            occurred_at = _parse_occurred_at(item.get("occurred_at"), tz)
            category_id = item.get("category_id")
            tx = transaction_service.create_transaction(
                db,
                user,
                type=item.get("type") or "expense",
                amount=item.get("amount"),
                category_id=int(category_id) if category_id is not None else None,
                occurred_at=occurred_at,
                merchant=item.get("merchant"),
                note=item.get("note"),
                original_amount=item.get("original_amount"),
                source="ai",
                raw_text=preview.raw_text,
                meta=item.get("meta") or {},
                commit=False,
            )
            created.append(tx)

        preview.status = "confirmed"
        preview.confirmed_at = now_utc()
        preview.transaction_ids = [tx.id for tx in created]
        db.commit()
    except Exception:
        db.rollback()
        raise

    for tx in created:
        db.refresh(tx)
    return created


def _parse_occurred_at(value: Any, tz) -> Optional[datetime]:
    """把条目里的时间解析成**带 UTC 时区**的 datetime。

    预览表里存放的 ``occurred_at`` 已经是 UTC（无时区），因此这里统一补上 UTC 时区标记，
    避免下游（``create_transaction``）把无时区时间再次按本地时区换算，导致时间整体偏移。
    """
    if isinstance(value, datetime):
        if value.tzinfo is None:
            return value.replace(tzinfo=timezone.utc)
        return to_utc(value, tz).replace(tzinfo=timezone.utc)
    if isinstance(value, str) and value:
        try:
            parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except ValueError:
            return None
        if parsed.tzinfo is None:
            return parsed.replace(tzinfo=timezone.utc)
        return to_utc(parsed, tz).replace(tzinfo=timezone.utc)
    return None
