"""AI 记账核心接口：自然语言 -> 解析预览 -> 用户确认 -> 落库。

两步式设计的价值：
- **可控**：AI 只产出预览，金额/分类/时间都可在确认前修改；
- **可回溯**：预览落库保存原文与引擎（llm/rule），方便排查误判；
- **防重复**：预览有 TTL（默认 30 分钟），确认后状态变为 confirmed，重复确认返回 409。
"""

from __future__ import annotations

from fastapi import APIRouter, Depends, status
from sqlalchemy.orm import Session

from app.api.deps import get_current_user
from app.core.database import get_db
from app.core.response import ok
from app.models.user import User
from app.schemas.ai import ConfirmPreviewRequest, ParsePreviewOut, ParseTextRequest
from app.schemas.common import ApiResponse
from app.schemas.transaction import TransactionOut
from app.services import preview_service, transaction_service

router = APIRouter(prefix="/previews", tags=["AI 记账"])


@router.post(
    "/parse",
    response_model=ApiResponse[ParsePreviewOut],
    status_code=status.HTTP_201_CREATED,
    summary="自然语言解析（例如：昨天跟老王吃饭268,AA）",
    responses={
        422: {"description": "未能从文本中识别出金额（code=42200）"},
    },
)
def parse_text(
    payload: ParseTextRequest,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    preview = preview_service.create_preview(
        db,
        user,
        text=payload.text,
        default_type=payload.default_type,
        timezone=payload.timezone,
    )
    return ok(preview_service.serialize(preview), message="解析完成，请确认", code=status.HTTP_201_CREATED)


@router.get("/{preview_id}", response_model=ApiResponse[ParsePreviewOut], summary="查看解析结果")
def get_preview(
    preview_id: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    preview = preview_service.get_preview(db, user.id, preview_id)
    return ok(preview_service.serialize(preview))


@router.post(
    "/{preview_id}/confirm",
    response_model=ApiResponse[list[TransactionOut]],
    status_code=status.HTTP_201_CREATED,
    summary="确认并写入账单（可提交修改后的金额/分类/时间）",
    responses={409: {"description": "该预览已确认或已取消（code=40904）"}},
)
def confirm_preview(
    preview_id: str,
    payload: ConfirmPreviewRequest | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    items = payload.items if payload else None
    rows = preview_service.confirm_preview(db, user, preview_id, items)
    return ok(
        transaction_service.serialize_many(db, user.id, rows),
        message=f"已记入 {len(rows)} 笔账单",
        code=status.HTTP_201_CREATED,
    )


@router.post("/{preview_id}/cancel", response_model=ApiResponse[ParsePreviewOut], summary="取消解析结果")
def cancel_preview(
    preview_id: str,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    preview = preview_service.cancel_preview(db, user.id, preview_id)
    return ok(preview_service.serialize(preview), message="已取消")
