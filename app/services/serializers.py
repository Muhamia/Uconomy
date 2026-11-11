"""内部 DTO 生成器：把 ORM 对象转换成接口输出 dict。

统一在这里做三件事，避免各接口各写一套：
1. 金额 Decimal -> float（保留两位小数）；
2. 时间 UTC -> ISO8601 带 Z；
3. 字段名 snake_case -> camelCase（贴合 Android/Kotlin 命名习惯）。
"""

from __future__ import annotations

from decimal import Decimal
from typing import Any, Dict, Optional

from app.core.timeutil import iso_utc
from app.models.budget import Budget
from app.models.category import Category
from app.models.notification import PendingNotification
from app.models.preview import ParsePreview
from app.models.regret import RegretSurvey
from app.models.transaction import Transaction
from app.models.user import User


def money(value: Optional[Decimal | float | int]) -> float:
    """金额转 float，保留两位小数（内部 Decimal 保证无精度损失）。"""
    if value is None:
        return 0.0
    return round(float(value), 2)


def user_out(user: User) -> Dict[str, Any]:
    return {
        "id": user.id,
        "email": user.email,
        "username": user.username,
        "nickname": user.nickname,
        "timezone": user.timezone,
        "reminderHour": user.reminder_hour,
        "currency": user.currency,
        "createdAt": iso_utc(user.created_at),
    }


def category_out(category: Category) -> Dict[str, Any]:
    return {
        "id": category.id,
        "name": category.name,
        "kind": category.kind,
        "icon": category.icon,
        "color": category.color,
        "keywords": category.keyword_list(),
        "sortOrder": category.sort_order,
        "isSystem": category.is_system,
    }


def transaction_out(tx: Transaction, category_name: Optional[str] = None) -> Dict[str, Any]:
    return {
        "id": tx.id,
        "type": tx.type,
        "amount": money(tx.amount),
        "originalAmount": money(tx.original_amount) if tx.original_amount is not None else None,
        "currency": tx.currency,
        "categoryId": tx.category_id,
        "categoryName": category_name,
        "merchant": tx.merchant,
        "note": tx.note,
        "occurredAt": iso_utc(tx.occurred_at),
        "source": tx.source,
        "createdAt": iso_utc(tx.created_at),
    }


def _item_time(value: Any) -> Any:
    """预览条目里的时间可能是 datetime，也可能是 JSON 反序列化后的字符串。"""
    if value is None or isinstance(value, str):
        return value
    return iso_utc(value)


def preview_item_out(item: Dict[str, Any]) -> Dict[str, Any]:
    """把引擎产出的 snake_case 条目转成对外契约的 camelCase。

    引擎层内部统一用 snake_case（贴合 Python 习惯），
    对外 JSON 统一 camelCase（贴合 Android/Kotlin 习惯），转换集中在此处。
    """
    return {
        "type": item.get("type") or "expense",
        "amount": money(item.get("amount")) if item.get("amount") is not None else None,
        "originalAmount": money(item.get("original_amount")),
        "currency": item.get("currency") or "CNY",
        "categoryId": item.get("category_id"),
        "categoryName": item.get("category_name"),
        "occurredAt": _item_time(item.get("occurred_at")),
        "merchant": item.get("merchant"),
        "note": item.get("note"),
        "confidence": item.get("confidence"),
        "meta": item.get("meta") or {},
    }


def preview_out(preview: ParsePreview) -> Dict[str, Any]:
    return {
        "previewId": preview.id,
        "engine": preview.engine,
        "rawText": preview.raw_text,
        "status": preview.status,
        "items": [preview_item_out(i) for i in (preview.items or [])],
        "warnings": preview.warnings or [],
        "expiresAt": iso_utc(preview.expires_at),
    }


def pending_out(item: PendingNotification) -> Dict[str, Any]:
    return {
        "id": item.id,
        "packageName": item.package_name,
        "appLabel": item.app_label,
        "title": item.title,
        "content": item.content,
        "amount": money(item.amount),
        "merchant": item.merchant,
        "occurredAt": iso_utc(item.occurred_at),
        "status": item.status,
        "suggestedCategoryId": item.suggested_category_id,
        "confidence": item.confidence,
        "parseReason": item.parse_reason,
    }


def budget_out(
    budget: Budget,
    category_name: Optional[str] = None,
    used: float = 0.0,
) -> Dict[str, Any]:
    amount = money(budget.amount)
    usage_ratio = round(used / amount, 4) if amount > 0 else 0.0
    return {
        "id": budget.id,
        "period": budget.period,
        "categoryId": budget.category_id,
        "categoryName": category_name,
        "amount": amount,
        "used": round(used, 2),
        "usageRatio": usage_ratio,
        "exceeded": used > amount,
    }


def survey_out(
    survey: RegretSurvey,
    tx: Optional[Transaction] = None,
    category_name: Optional[str] = None,
) -> Dict[str, Any]:
    return {
        "id": survey.id,
        "transactionId": survey.transaction_id,
        "amount": money(tx.amount) if tx else 0.0,
        "categoryId": tx.category_id if tx else None,
        "categoryName": category_name,
        "merchant": tx.merchant if tx else None,
        "occurredAt": iso_utc(tx.occurred_at) if tx else None,
        "dueAt": iso_utc(survey.due_at),
        "answered": survey.answered,
        "level": survey.level,
        "note": survey.note,
    }
